package br.org.redisus.heal.gateway.intake;

import br.org.redisus.heal.gateway.fhir.FhirProblem;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;

/**
 * Java port of the intake profile from {@code src/analysis_intake/fhir.py}: accepts {@code Media},
 * {@code Bundle(collection)} or {@code Task} with contained images, for a single patient and
 * encounter. Patient and Encounter must already exist in the clinical store; inline copies are used
 * only to resolve references and are never written.
 */
public final class IntakeParser {

  static final String MEDIA_TYPE_SYSTEM = "http://terminology.hl7.org/CodeSystem/media-type";
  private static final Pattern ID = Pattern.compile("^[A-Za-z0-9\\-.]{1,64}$");
  private static final Pattern CAPTURE_TIME =
      Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?(Z|[+-]\\d{2}:\\d{2})$");

  private final int maxImages;

  public IntakeParser(int maxImages) {
    this.maxImages = maxImages;
  }

  public IntakeBatch parse(Resource payload) {
    rejectModifiers(payload);
    List<Entry> entries = new ArrayList<>();
    Task task = null;
    if (payload instanceof Media media) {
      entries.add(new Entry(null, media));
    } else if (payload instanceof Bundle bundle && bundle.getType() == Bundle.BundleType.COLLECTION) {
      for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
        entries.add(new Entry(entry.getFullUrl(), entry.getResource()));
      }
    } else if (payload instanceof Task submitted) {
      task = submitted;
      for (Resource contained : submitted.getContained()) {
        entries.add(new Entry("#" + contained.getIdElement().getIdPart(), contained));
      }
    } else {
      throw unprocessable("Envie Media, Bundle do tipo collection ou Task com imagens contidas.");
    }
    if (entries.isEmpty() || entries.size() > maxImages + 3) {
      throw unprocessable("Lote vazio ou acima do limite de recursos.");
    }

    Map<String, String> aliases = new HashMap<>();
    List<Media> media = new ArrayList<>();
    List<Patient> patients = new ArrayList<>();
    List<Encounter> encounters = new ArrayList<>();
    Set<String> identities = new LinkedHashSet<>();
    for (Entry entry : entries) {
      Resource resource = entry.resource();
      if (resource == null) {
        throw unprocessable("Cada entrada deve conter um recurso FHIR.");
      }
      rejectModifiers(resource);
      if (resource instanceof DomainResource domain && domain.hasContained()) {
        throw unprocessable("Recurso ou modificador fora do perfil de recepção.");
      }
      String id = resource.getIdElement().getIdPart();
      if (id == null) {
        id = java.util.UUID.randomUUID().toString();
        resource.setId(id);
      }
      if (!ID.matcher(id).matches()) {
        throw unprocessable("Identificador FHIR inválido.");
      }
      String identity = resource.fhirType() + "/" + id;
      if (!identities.add(identity)) {
        throw unprocessable("Recursos duplicados no lote.");
      }
      if (entry.alias() != null) {
        if (aliases.putIfAbsent(entry.alias(), identity) != null) {
          throw unprocessable("Referências duplicadas no lote.");
        }
      }
      aliases.put(identity, identity);
      if (resource instanceof Media item) {
        media.add(item);
      } else if (resource instanceof Patient patient) {
        patients.add(patient);
      } else if (resource instanceof Encounter encounter) {
        encounters.add(encounter);
      } else if (resource instanceof Task bundled && task == null && payload instanceof Bundle) {
        task = bundled;
      } else {
        throw unprocessable("Recurso ou modificador fora do perfil de recepção.");
      }
    }
    if (media.isEmpty() || media.size() > maxImages || patients.size() > 1 || encounters.size() > 1) {
      throw unprocessable("Envie de 1 a " + maxImages + " imagens de um único paciente e atendimento.");
    }
    if (!encounters.isEmpty()) {
      throw unprocessable("Registre o atendimento antes (POST Encounter) e referencie-o nas imagens.");
    }

    Optional<String> defaultPatient = patients.stream().findFirst().map(p -> p.getIdElement().getIdPart());
    Optional<String> defaultEncounter = Optional.empty();
    if (task != null) {
      if (task.getStatus() != Task.TaskStatus.REQUESTED || task.getIntent() != Task.TaskIntent.ORDER) {
        throw unprocessable("Envie uma Task requested com intent order.");
      }
      Set<String> mediaRefs = new LinkedHashSet<>();
      media.forEach(item -> mediaRefs.add("Media/" + item.getIdElement().getIdPart()));
      for (Task.ParameterComponent input : task.getInput()) {
        if (!(input.getValue() instanceof Reference reference)
            || !mediaRefs.contains(resolve(reference, "Media", aliases))) {
          throw unprocessable("Task.input deve referenciar uma imagem do lote.");
        }
      }
      if (task.hasFor()) {
        String forPatient = id(resolve(task.getFor(), "Patient", aliases));
        if (defaultPatient.isPresent() && !defaultPatient.get().equals(forPatient)) {
          throw unprocessable("Paciente da tarefa diverge do lote.");
        }
        defaultPatient = Optional.of(forPatient);
      }
      if (task.hasEncounter()) {
        defaultEncounter = Optional.of(id(resolve(task.getEncounter(), "Encounter", aliases)));
      }
    }

    Set<String> subjects = new LinkedHashSet<>();
    Set<String> visits = new LinkedHashSet<>();
    List<IntakeBatch.IncomingImage> images = new ArrayList<>();
    for (Media item : media) {
      String subject =
          item.hasSubject()
              ? id(resolve(item.getSubject(), "Patient", aliases))
              : defaultPatient.orElseThrow(() -> unprocessable("Use referências locais válidas para paciente e atendimento."));
      subjects.add(subject);
      Optional<String> encounter =
          item.hasEncounter() ? Optional.of(id(resolve(item.getEncounter(), "Encounter", aliases))) : defaultEncounter;
      encounter.ifPresent(visits::add);
      if (item.getStatus() != Media.MediaStatus.COMPLETED
          || !item.hasCreatedDateTimeType()
          || !CAPTURE_TIME.matcher(item.getCreatedDateTimeType().getValueAsString()).matches()) {
        throw unprocessable("Media exige status completed e createdDateTime da captura com fuso horário.");
      }
      var content = item.getContent();
      if (!"image/jpeg".equals(content.getContentType()) || !content.hasData() || content.hasUrl()) {
        throw new FhirProblem(415, org.hl7.fhir.r4.model.OperationOutcome.IssueType.NOTSUPPORTED, "media_not_jpeg",
            "Envie JPEG inline em Media.content.data, sem URL.");
      }
      if (item.hasType() && !isImage(item.getType())) {
        throw unprocessable("Media.type deve identificar uma imagem.");
      }
      images.add(new IntakeBatch.IncomingImage(item, content.getData()));
    }
    if (subjects.size() != 1 || visits.size() > 1) {
      throw unprocessable("Não misture pacientes ou atendimentos no lote.");
    }
    String patientId = subjects.iterator().next();
    if (defaultPatient.isPresent() && !defaultPatient.get().equals(patientId)) {
      throw unprocessable("Paciente informado diverge das imagens.");
    }
    if (defaultEncounter.isPresent() && !visits.equals(Set.of(defaultEncounter.get()))) {
      throw unprocessable("Atendimento informado diverge das imagens.");
    }
    return new IntakeBatch(patientId, visits.stream().findFirst(), List.copyOf(images));
  }

  private static String resolve(Reference reference, String expectedType, Map<String, String> aliases) {
    String raw = reference == null ? null : reference.getReference();
    String canonical = raw == null ? null : aliases.getOrDefault(raw, raw);
    if (canonical == null
        || !canonical.startsWith(expectedType + "/")
        || !ID.matcher(canonical.substring(expectedType.length() + 1)).matches()) {
      throw unprocessable("Use referências locais válidas para paciente e atendimento.");
    }
    return canonical;
  }

  private static String id(String reference) {
    return reference.substring(reference.indexOf('/') + 1);
  }

  private static boolean isImage(CodeableConcept type) {
    if (!type.hasCoding()) {
      return true;
    }
    for (Coding coding : type.getCoding()) {
      if (MEDIA_TYPE_SYSTEM.equals(coding.getSystem()) && "image".equals(coding.getCode())) {
        return true;
      }
    }
    return false;
  }

  private static void rejectModifiers(Resource resource) {
    if (resource instanceof DomainResource domain && domain.hasModifierExtension()) {
      throw unprocessable("Modificadores não suportados pelo perfil de recepção.");
    }
  }

  private static FhirProblem unprocessable(String message) {
    return FhirProblem.unprocessable("intake_profile", message);
  }

  private record Entry(String alias, Resource resource) {}
}
