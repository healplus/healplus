package br.org.redisus.heal.ml.worker;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.ml.analysis.WoundAnalyzer;
import br.org.redisus.heal.platform.storage.StoredObject;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;

/**
 * Transaction that writes the preliminary outputs and completes the Task atomically: one mask
 * Media and one Observation per image, the DiagnosticReport, a Provenance naming the model, and
 * the Task update guarded by its ETag. Same contract as {@code fhir_store_worker.build_result_bundle}.
 */
final class ResultBundleBuilder {

  static final String MODEL_SYSTEM = HealFhir.CANONICAL_BASE + "/NamingSystem/ml-model";
  static final String UCUM = "http://unitsofmeasure.org";
  static final String PRELIMINARY_NOTICE =
      "Resultado preliminar gerado por algoritmo de apoio à decisão. Não constitui diagnóstico e "
          + "requer revisão por profissional habilitado antes de qualquer uso clínico.";

  /** One analysed image with its optional stored mask. */
  record ImageResult(SourceImage image, WoundAnalyzer.Result analysis, StoredObject mask) {}

  private ResultBundleBuilder() {}

  static Bundle build(Task task, String taskEtag, List<ImageResult> results, String modelVersion, String storeBase) {
    Reference patient = new Reference(task.getFor().getReference());
    Reference encounter = task.hasEncounter() ? new Reference(task.getEncounter().getReference()) : null;
    Date now = new Date();
    Bundle bundle = new Bundle().setType(Bundle.BundleType.TRANSACTION);
    List<Task.TaskOutputComponent> outputs = new ArrayList<>();
    List<Reference> targets = new ArrayList<>();
    List<String> observationUrls = new ArrayList<>();
    List<DiagnosticReport.DiagnosticReportMediaComponent> maskLinks = new ArrayList<>();

    for (ImageResult result : results) {
      SourceImage image = result.image();
      if (result.mask() != null) {
        String maskUrl = urn();
        add(bundle, maskUrl, maskMedia(result, image, patient, encounter), "Media");
        outputs.add(output(HealFhir.TASK_OUTPUT_MASK, maskUrl));
        maskLinks.add(new DiagnosticReport.DiagnosticReportMediaComponent(new Reference(maskUrl))
            .setComment("Mapa de segmentação"));
        targets.add(new Reference(maskUrl));
      }
      String observationUrl = urn();
      add(bundle, observationUrl, observation(result.analysis(), image, patient, encounter, now), "Observation");
      observationUrls.add(observationUrl);
      targets.add(new Reference(observationUrl));
    }

    String reportUrl = urn();
    DiagnosticReport report = new DiagnosticReport();
    report.setMeta(mlMeta());
    report.setStatus(DiagnosticReport.DiagnosticReportStatus.PRELIMINARY);
    report.setCode(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_OUTPUT_REPORT, null))
        .setText("Análise automatizada de imagem de ferida"));
    report.setSubject(patient.copy());
    report.setEffective(results.getFirst().image().created().copy());
    report.setIssued(now);
    observationUrls.forEach(url -> report.addResult(new Reference(url)));
    results.forEach(r -> report.addMedia().setLink(new Reference("Media/" + r.image().mediaId())));
    maskLinks.forEach(report::addMedia);
    report.setConclusion(PRELIMINARY_NOTICE);
    if (encounter != null) {
      report.setEncounter(encounter.copy());
    }
    add(bundle, reportUrl, report, "DiagnosticReport");
    targets.add(new Reference(reportUrl));
    outputs.addFirst(output(HealFhir.TASK_OUTPUT_REPORT, reportUrl));

    Provenance provenance = new Provenance();
    provenance.setTarget(targets);
    provenance.setRecorded(now);
    provenance.setActivity(new CodeableConcept(
        new Coding("http://terminology.hl7.org/CodeSystem/v3-DataOperation", "CREATE", null)));
    provenance.addAgent()
        .setType(new CodeableConcept(new Coding(
            "http://terminology.hl7.org/CodeSystem/provenance-participant-type", "performer", null)))
        .setWho(new Reference().setIdentifier(new Identifier().setSystem(MODEL_SYSTEM).setValue(modelVersion))
            .setDisplay("Heal+ ML"));
    results.forEach(r -> provenance.addEntity()
        .setRole(Provenance.ProvenanceEntityRole.SOURCE)
        .setWhat(new Reference("Media/" + r.image().mediaId())));
    provenance.addEntity()
        .setRole(Provenance.ProvenanceEntityRole.SOURCE)
        .setWhat(new Reference("Task/" + task.getIdElement().getIdPart()));
    add(bundle, urn(), provenance, "Provenance");
    bundle.getEntry().forEach(entry -> AnalysisScope.propagate(task, entry.getResource()));

    String taskId = task.getIdElement().getIdPart();
    Task completed = TaskStates.withStatus(task, Task.TaskStatus.COMPLETED, null, null);
    completed.setOutput(outputs);
    completed.setId(taskId);
    bundle.addEntry()
        .setFullUrl(storeBase.replaceAll("/+$", "") + "/Task/" + taskId)
        .setResource(completed)
        .getRequest()
        .setMethod(Bundle.HTTPVerb.PUT)
        .setUrl("Task/" + taskId)
        .setIfMatch(taskEtag);
    return bundle;
  }

  private static Media maskMedia(ImageResult result, SourceImage image, Reference patient, Reference encounter) {
    StoredObject mask = result.mask();
    byte[] png = result.analysis().maskPng();
    Media media = new Media();
    Meta meta = mlMeta();
    meta.addProfile(HealFhir.PROFILE_STORED_IMAGE);
    media.setMeta(meta);
    media.addExtension(HealFhir.SHA256_EXTENSION, new StringType(mask.sha256()));
    media.setStatus(Media.MediaStatus.COMPLETED);
    media.addPartOf(new Reference("Media/" + image.mediaId()));
    media.setSubject(patient.copy());
    media.setCreated(image.created().copy());
    media.setContent(new Attachment()
        .setContentType("image/png")
        .setUrl(mask.ref().toUrn())
        .setSize(png.length)
        .setHash(sha1(png))
        .setTitle("Mapa de segmentação (preliminar)"));
    if (encounter != null) {
      media.setEncounter(encounter.copy());
    }
    return media;
  }

  private static Observation observation(
      WoundAnalyzer.Result analysis, SourceImage image, Reference patient, Reference encounter, Date now) {
    Observation observation = new Observation();
    observation.setMeta(mlMeta());
    observation.setStatus(Observation.ObservationStatus.PRELIMINARY);
    observation.setCode(new CodeableConcept().setText("Composição tecidual da ferida estimada por algoritmo"));
    observation.setSubject(patient.copy());
    observation.setEffective(image.created().copy());
    observation.setIssued(now);
    observation.addDerivedFrom(new Reference("Media/" + image.mediaId()));
    for (WoundAnalyzer.TissueShare tissue : analysis.tissues()) {
      observation.addComponent()
          .setCode(new CodeableConcept().setText("Tecido: " + tissue.name()))
          .setValue(new Quantity()
              // Exact binary value, like Python's round(x, 2): valueOf would round 2.675 up to 2.68.
              .setValue(new BigDecimal(tissue.percentage()).setScale(2, RoundingMode.HALF_EVEN))
              .setUnit("%")
              .setSystem(UCUM)
              .setCode("%"));
    }
    observation.addComponent()
        .setCode(new CodeableConcept().setText("Área segmentada em pixels (sem escala física)"))
        .setValue(new IntegerType(Math.toIntExact(analysis.woundAreaPixels())));
    observation.addNote().setText(PRELIMINARY_NOTICE);
    if (encounter != null) {
      observation.setEncounter(encounter.copy());
    }
    return observation;
  }

  private static Meta mlMeta() {
    Meta meta = new Meta();
    meta.addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML, null);
    meta.addTag(HealFhir.REVIEW_STATUS_SYSTEM, HealFhir.REVIEW_PENDING, null);
    return meta;
  }

  private static Task.TaskOutputComponent output(String code, String url) {
    return new Task.TaskOutputComponent(
        new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, code, null)), new Reference(url));
  }

  private static void add(Bundle bundle, String fullUrl, Resource resource, String type) {
    bundle.addEntry().setFullUrl(fullUrl).setResource(resource).getRequest()
        .setMethod(Bundle.HTTPVerb.POST)
        .setUrl(type);
  }

  private static String urn() {
    return "urn:uuid:" + UUID.randomUUID();
  }

  private static byte[] sha1(byte[] content) {
    try {
      // FHIR R4 Attachment.hash is SHA-1; custody integrity uses the SHA-256 extension.
      return MessageDigest.getInstance("SHA-1").digest(content);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-1 unavailable", e);
    }
  }
}
