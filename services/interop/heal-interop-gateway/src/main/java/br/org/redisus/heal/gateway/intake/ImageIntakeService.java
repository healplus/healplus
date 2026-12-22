package br.org.redisus.heal.gateway.intake;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import br.org.redisus.heal.gateway.validation.FhirValidationService;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import br.org.redisus.heal.platform.storage.StoredObject;
import ca.uhn.fhir.context.FhirContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * C-06: stores the image bytes in private object storage and creates, in one FHIR transaction, the
 * Media resources (reference, size and hashes only) and the analysis Task consumed by the ML
 * platform. If the transaction fails the stored objects are removed.
 */
@Service
public class ImageIntakeService {

  public static final String IDEMPOTENCY_SYSTEM = HealFhir.CANONICAL_BASE + "/NamingSystem/intake-idempotency";
  public static final String REQUEST_HASH_SYSTEM = HealFhir.CANONICAL_BASE + "/NamingSystem/intake-request-hash";

  public record Accepted(String taskId, boolean replayed) {}

  private final InternalFhirClient store;
  private final ObjectStorage storage;
  private final FhirValidationService validation;
  private final FhirContext context;
  private final GatewayProperties.Intake limits;

  public ImageIntakeService(
      InternalFhirClient store,
      ObjectStorage storage,
      FhirValidationService validation,
      FhirContext context,
      GatewayProperties properties) {
    this.store = store;
    this.storage = storage;
    this.validation = validation;
    this.context = context;
    this.limits = properties.intake();
  }

  /** Returns the existing task when the same caller repeats the same request with the same key. */
  public Optional<Accepted> replay(String idempotencyValue, String requestHash, String correlationId) {
    MultiValueMap<String, String> query = new LinkedMultiValueMap<>();
    query.add("identifier", IDEMPOTENCY_SYSTEM + "|" + idempotencyValue);
    InternalFhirClient.Response response = store.get("Task", query, correlationId);
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
    Bundle bundle = context.newJsonParser().parseResource(Bundle.class, new String(response.body(), StandardCharsets.UTF_8));
    for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
      if (entry.getResource() instanceof Task task) {
        boolean same = task.getIdentifier().stream()
            .anyMatch(id -> REQUEST_HASH_SYSTEM.equals(id.getSystem()) && requestHash.equals(id.getValue()));
        if (!same) {
          throw new FhirProblem(409, IssueType.CONFLICT, "idempotency_conflict",
              "A chave de idempotência já foi usada com outro conteúdo. Gere uma nova chave.");
        }
        return Optional.of(new Accepted(task.getIdElement().getIdPart(), true));
      }
    }
    return Optional.empty();
  }

  public Accepted submit(
      IntakeBatch batch, String origin, String idempotencyValue, String requestHash, String correlationId,
      Optional<Partner> partner) {
    List<StoredObject> stored = new ArrayList<>();
    try {
      Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
      Task task = newTask(batch, idempotencyValue, requestHash, partner);
      for (IntakeBatch.IncomingImage image : batch.images()) {
        JpegInspector.Dimensions dimensions =
            JpegInspector.inspect(image.content(), limits.maxImageBytes(), limits.maxImagePixels());
        StoredObject object = storage.put("images", image.content(), "image/jpeg");
        stored.add(object);
        Media media = storedMedia(image.metadata(), batch, object, image.content(), dimensions, origin);
        AnalysisScope.propagate(task, media);
        validation.requireValid(media);
        String fullUrl = "urn:uuid:" + UUID.randomUUID();
        transaction.addEntry().setFullUrl(fullUrl).setResource(media)
            .getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Media");
        task.addInput()
            .setType(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_INPUT_WOUND_IMAGE, null)))
            .setValue(new Reference(fullUrl));
      }
      validation.requireValid(task);
      transaction.addEntry().setFullUrl("urn:uuid:" + UUID.randomUUID()).setResource(task)
          .getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Task")
          .setIfNoneExist("identifier=" + IDEMPOTENCY_SYSTEM + "|" + idempotencyValue);

      InternalFhirClient.Response response =
          store.send(HttpMethod.POST, "", context.newJsonParser().encodeResourceToString(transaction)
              .getBytes(StandardCharsets.UTF_8), Map.of(), correlationId);
      if (!response.ok()) {
        throw response.status() == 400 || response.status() == 422
            ? FhirProblem.unprocessable("store_validation_failed",
                "O servidor clínico recusou o lote pelas regras de validação.")
            : FhirProblem.upstream();
      }
      Bundle result = context.newJsonParser().parseResource(Bundle.class, new String(response.body(), StandardCharsets.UTF_8));
      String location = result.getEntry().get(result.getEntry().size() - 1).getResponse().getLocation();
      String[] parts = location.split("/");
      int taskIndex = java.util.Arrays.asList(parts).indexOf("Task");
      if (taskIndex < 0 || taskIndex + 1 >= parts.length) {
        throw FhirProblem.upstream();
      }
      return new Accepted(parts[taskIndex + 1], false);
    } catch (RuntimeException failure) {
      for (StoredObject object : stored) {
        try {
          storage.delete(object.ref());
        } catch (RuntimeException ignored) {
          // Orphaned objects carry no FHIR reference and are removed by the storage lifecycle policy.
        }
      }
      throw failure;
    }
  }

  static Task newTask(IntakeBatch batch, String idempotencyValue, String requestHash, Optional<Partner> partner) {
    Task task = new Task();
    task.getMeta().addProfile(HealFhir.PROFILE_IMAGE_ANALYSIS_TASK);
    task.addIdentifier(new Identifier().setSystem(IDEMPOTENCY_SYSTEM).setValue(idempotencyValue));
    task.addIdentifier(new Identifier().setSystem(REQUEST_HASH_SYSTEM).setValue(requestHash));
    task.setStatus(Task.TaskStatus.READY);
    task.setIntent(Task.TaskIntent.ORDER);
    task.setCode(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_CODE_IMAGE_ANALYSIS, null)));
    task.setFor(new Reference("Patient/" + batch.patientId()));
    // Never reuse Task.requester/owner or security labels supplied in an incoming bundle.
    partner.ifPresent(identity -> {
      task.setRequester(new Reference("Organization/" + identity.requester()));
      task.setOwner(new Reference("Organization/" + identity.owner()));
      AnalysisScope.tag(task, identity.requester(), identity.owner());
    });
    batch.encounterId().ifPresent(id -> task.setEncounter(new Reference("Encounter/" + id)));
    Date now = new Date();
    task.setAuthoredOn(now);
    task.setLastModified(now);
    task.setBusinessStatus(new CodeableConcept().setText("QUEUED"));
    return task;
  }

  private static Media storedMedia(
      Media incoming, IntakeBatch batch, StoredObject object, byte[] content, JpegInspector.Dimensions dimensions,
      String origin) {
    Media media = new Media();
    media.getMeta().addProfile(HealFhir.PROFILE_STORED_IMAGE);
    media.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, origin, null);
    media.addExtension(HealFhir.SHA256_EXTENSION, new StringType(object.sha256()));
    media.setStatus(Media.MediaStatus.COMPLETED);
    media.setType(new CodeableConcept(new Coding(IntakeParser.MEDIA_TYPE_SYSTEM, "image", "Image")));
    if (incoming.hasModality()) {
      media.setModality(incoming.getModality());
    }
    if (incoming.hasView()) {
      media.setView(incoming.getView());
    }
    if (incoming.hasBodySite()) {
      media.setBodySite(incoming.getBodySite());
    }
    media.setNote(incoming.getNote());
    media.setSubject(new Reference("Patient/" + batch.patientId()));
    batch.encounterId().ifPresent(id -> media.setEncounter(new Reference("Encounter/" + id)));
    media.setCreated(incoming.getCreatedDateTimeType().copy());
    media.setWidth(dimensions.width());
    media.setHeight(dimensions.height());
    media.getContent()
        .setContentType("image/jpeg")
        .setUrl(object.ref().toUrn())
        .setSize(content.length)
        // R4 Attachment.hash is SHA-1/base64; custody integrity uses the SHA-256 extension.
        .setHash(sha1(content));
    return media;
  }

  public static String sha256Hex(String value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] sha1(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-1").digest(content);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String base64(byte[] value) {
    return Base64.getEncoder().encodeToString(value);
  }
}
