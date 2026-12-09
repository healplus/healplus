package br.org.redisus.heal.clinical;

import br.org.redisus.heal.fhir.core.HealFhir;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Annotation;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CarePlan;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.PractitionerRole;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;

/**
 * Maps one wound evaluation of the clinical core to a FHIR R4 Bundle of the Heal+ IG.
 *
 * <p>Port of {@code src/interoperability/fhir_r4/mappers/redisus_to_fhir.py}. Deliberate
 * differences from the Python mapper (contract {@value ClinicalFhir#CONTRACT_VERSION}) are listed
 * in {@code docs/architecture/fhir-r4-interoperability.md}; the main ones are that absent data is
 * omitted instead of defaulted and that reviewed automated output carries the tags and the
 * identified reviewer that {@link br.org.redisus.heal.fhir.core.ResultStatusPolicy} requires.
 */
public final class WoundCaseMapper {

  private static final DateTimeFormatter INSTANT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
  private static final Pattern BIRTH_DATE = Pattern.compile("\\d{4}(-\\d{2}(-\\d{2})?)?");

  private static final Map<String, String> GENDER = Map.of(
      "m", "male", "male", "male", "masculino", "male",
      "f", "female", "female", "female", "feminino", "female",
      "other", "other", "outro", "other",
      "unknown", "unknown", "desconhecido", "unknown");

  private static final Map<String, String> TISSUE_ALIASES = Map.ofEntries(
      Map.entry("granulation", "granulation"), Map.entry("granulacao", "granulation"),
      Map.entry("tecido_de_granulacao", "granulation"),
      Map.entry("epithelialization", "epithelialization"), Map.entry("epithelial", "epithelialization"),
      Map.entry("epitelizacao", "epithelialization"), Map.entry("epitelial", "epithelialization"),
      Map.entry("slough", "slough"), Map.entry("esfacelo", "slough"), Map.entry("fibrina", "slough"),
      Map.entry("slough_fibrin", "slough"),
      Map.entry("necrosis", "necrosis"), Map.entry("necrose", "necrosis"),
      Map.entry("coagulation_necrosis_eschar", "necrosis"));

  private static final List<String> TISSUE_ORDER = List.of("granulation", "epithelialization", "slough", "necrosis");

  private static final Map<String, String> ETIOLOGY_ALIASES = Map.of(
      "venous_ulcer", "venous_ulcer", "ulcera_venosa", "venous_ulcer",
      "arterial_ulcer", "arterial_ulcer", "ulcera_arterial", "arterial_ulcer",
      "diabetic_foot", "diabetic_foot", "pe_diabetico", "diabetic_foot",
      "pressure_injury", "pressure_injury", "lesao_pressao", "pressure_injury",
      "surgical_wound", "surgical_wound");

  private static final Map<String, Encounter.EncounterStatus> ENCOUNTER_STATUS = Map.of(
      "completed", Encounter.EncounterStatus.FINISHED, "complete", Encounter.EncounterStatus.FINISHED,
      "finished", Encounter.EncounterStatus.FINISHED, "in_progress", Encounter.EncounterStatus.INPROGRESS,
      "inprogress", Encounter.EncounterStatus.INPROGRESS, "planned", Encounter.EncounterStatus.PLANNED,
      "cancelled", Encounter.EncounterStatus.CANCELLED, "canceled", Encounter.EncounterStatus.CANCELLED,
      "arrived", Encounter.EncounterStatus.ARRIVED, "triaged", Encounter.EncounterStatus.TRIAGED);

  private static final Map<String, String[]> ENCOUNTER_CLASS = Map.of(
      "AMB", new String[] {"AMB", "ambulatory"}, "AMBULATORY", new String[] {"AMB", "ambulatory"},
      "OUTPATIENT", new String[] {"AMB", "ambulatory"}, "EMER", new String[] {"EMER", "emergency"},
      "EMERGENCY", new String[] {"EMER", "emergency"}, "IMP", new String[] {"IMP", "inpatient encounter"},
      "INPATIENT", new String[] {"IMP", "inpatient encounter"}, "VR", new String[] {"VR", "virtual"},
      "VIRTUAL", new String[] {"VR", "virtual"});

  private final Clock clock;

  public WoundCaseMapper(Clock clock) {
    this.clock = clock;
  }

  /** @throws MappingException when the case cannot be represented without inventing data */
  public Bundle map(ClinicalCaseInput input, Bundle.BundleType type) {
    if (type != Bundle.BundleType.COLLECTION && type != Bundle.BundleType.TRANSACTION) {
      throw new MappingException("unsupported_bundle_type", "Use bundleType collection ou transaction.");
    }
    Payload evaluation = input.evaluation();
    Payload result = input.inferenceResult();
    AnalysisView analysis = new AnalysisView(result);

    Patient patient = patient(input.patient());
    Scope scope = Scope.resolve(input.practitioner(), input.encounter(), evaluation);
    Organization unit = scope.unitId == null ? null
        : organization(scope.unitId, scope.unitName, "health-unit", null);
    Organization team = scope.teamId == null ? null
        : organization(scope.teamId, scope.teamName, "care-team", unit == null ? null : unit.getIdPart());
    Organization primary = team != null ? team : unit;
    Organization provider = unit != null ? unit : team;

    Practitioner practitioner = hasPractitionerContext(input.practitioner(), evaluation)
        ? practitioner(input.practitioner(), evaluation) : null;
    PractitionerRole role = practitioner == null ? null
        : practitionerRole(practitioner, input.practitioner(), evaluation, primary);

    Practitioner reviewer = reviewer(analysis.review, practitioner);
    Reference reviewerRef = analysis.review.reviewed() ? ref(reviewer == null ? practitioner : reviewer) : null;

    String encounterId = hasEncounterContext(input.encounter(), evaluation)
        ? encounterId(input.encounter(), evaluation) : null;
    Condition condition = condition(patient, evaluation, result, analysis, practitioner, reviewerRef, encounterId);
    Encounter encounter = encounterId == null ? null
        : encounter(encounterId, patient, input.encounter(), evaluation, result, practitioner, condition, provider);

    List<Media> media = new ArrayList<>();
    List<Object> images = images(evaluation, result, input.images());
    for (int index = 0; index < images.size(); index++) {
      Media item = media(patient, images.get(index), evaluation, practitioner, encounterId, index);
      if (item != null) {
        media.add(item);
      }
    }

    Observation observation =
        observation(patient, evaluation, result, analysis, practitioner, reviewerRef, encounterId);
    DiagnosticReport report = diagnosticReport(
        patient, observation, condition, evaluation, result, analysis, media, practitioner, reviewerRef, encounterId);
    CarePlan carePlan = input.carePlan().isEmpty() ? null
        : carePlan(patient, input.carePlan(), condition, practitioner, encounterId);

    List<Resource> resources = new ArrayList<>();
    resources.add(patient);
    addIfPresent(resources, unit, team, practitioner, role, reviewer, condition, encounter);
    resources.addAll(media);
    resources.add(observation);
    resources.add(report);
    addIfPresent(resources, carePlan);

    List<Resource> targets = new ArrayList<>();
    addIfPresent(targets, condition, encounter);
    targets.addAll(media);
    targets.add(observation);
    targets.add(report);
    addIfPresent(targets, carePlan);
    resources.add(provenance(targets, evaluation, result, analysis, practitioner, role, reviewerRef, provider, media));
    return bundle(resources, type);
  }

  // ---------------------------------------------------------------- participants

  Patient patient(Payload data) {
    String localId = Values.firstText(data.get("id"), data.get("patient_id"));
    if (localId == null) {
      throw new MappingException("patient_id_missing", "O caso precisa do identificador local do paciente.");
    }
    Patient patient = new Patient();
    patient.setId(Values.fhirId("patient", localId));
    patient.getMeta().addProfile(ClinicalFhir.PROFILE_PATIENT);
    patient.addIdentifier(identifier("patient-id", localId));
    String cpf = data.text("cpf");
    if (cpf != null) {
      patient.addIdentifier(new Identifier().setSystem(ClinicalFhir.CPF).setValue(cpf)
          .setUse(Identifier.IdentifierUse.OFFICIAL));
    }
    String cns = Values.firstText(data.get("cns"), data.get("cns_number"));
    if (cns != null) {
      patient.addIdentifier(new Identifier().setSystem(ClinicalFhir.CNS).setValue(cns)
          .setUse(Identifier.IdentifierUse.OFFICIAL));
    }
    patient.setActive(true);
    String name = Values.firstText(data.get("name"), data.get("full_name"));
    if (name != null) {
      patient.addName(humanName(name));
    }
    String gender = data.text("gender");
    if (gender != null) {
      patient.setGender(AdministrativeGender.fromCode(GENDER.getOrDefault(Values.slugify(gender), "unknown")));
    }
    String birthDate = Values.firstText(data.get("birth_date"), data.get("birthDate"));
    if (birthDate != null) {
      if (!BIRTH_DATE.matcher(birthDate).matches()) {
        throw new MappingException("invalid_birth_date", "A data de nascimento deve usar AAAA-MM-DD.");
      }
      patient.getBirthDateElement().setValueAsString(birthDate);
    }
    String phone = Values.firstText(data.get("phone"), data.get("telefone"));
    if (phone != null) {
      patient.addTelecom(new ContactPoint().setSystem(ContactPoint.ContactPointSystem.PHONE).setValue(phone)
          .setUse(ContactPoint.ContactPointUse.MOBILE));
    }
    String email = data.text("email");
    if (email != null) {
      patient.addTelecom(new ContactPoint().setSystem(ContactPoint.ContactPointSystem.EMAIL).setValue(email)
          .setUse(ContactPoint.ContactPointUse.HOME));
    }
    Payload address = data.child("address");
    if (!address.isEmpty()) {
      Address value = new Address().setUse(Address.AddressUse.HOME).setType(Address.AddressType.PHYSICAL);
      if (address.text("line") != null) {
        value.addLine(address.text("line"));
      }
      value.setCity(address.text("city")).setState(address.text("state")).setPostalCode(address.text("postalCode"));
      value.setCountry(Values.firstText(address.get("country"), "BR"));
      patient.addAddress(value);
    }
    return patient;
  }

  Practitioner practitioner(Payload data, Payload evaluation) {
    Payload meta = data.metadata();
    Payload evaluationMeta = evaluation.metadata();
    String localId = Values.firstText(
        data.get("id"), data.get("practitioner_id"), data.get("professional_id"), data.get("uid"),
        data.get("user_id"), meta.get("practitioner_id"), meta.get("professional_id"),
        evaluation.get("practitioner_id"), evaluation.get("professional_id"),
        evaluationMeta.get("practitioner_id"), evaluationMeta.get("professional_id"));
    String name = Values.firstText(
        data.get("name"), data.get("full_name"), data.get("professional_name"), data.get("display_name"),
        meta.get("professional_name"), evaluation.get("professional_name"), evaluationMeta.get("professional_name"));
    if (localId == null && name == null) {
      throw new MappingException("practitioner_missing", "O profissional precisa de identificador ou nome.");
    }
    Practitioner practitioner = new Practitioner();
    practitioner.setId(Values.stableId("practitioner", localId, name));
    practitioner.getMeta().addProfile(ClinicalFhir.PROFILE_PRACTITIONER);
    practitioner.addIdentifier(identifier("practitioner-id", localId != null ? localId : practitioner.getIdPart()));
    String registration = Values.firstText(
        data.get("registration_number"), data.get("professional_registration"), data.get("license_number"),
        meta.get("registration_number"), meta.get("professional_registration"));
    if (registration != null) {
      practitioner.addIdentifier(identifier("professional-registration", registration));
    }
    practitioner.setActive(true);
    if (name != null) {
      practitioner.addName(humanName(name));
    }
    String phone = Values.firstText(data.get("phone"), data.get("telefone"), meta.get("phone"), meta.get("telefone"));
    if (phone != null) {
      practitioner.addTelecom(new ContactPoint().setSystem(ContactPoint.ContactPointSystem.PHONE).setValue(phone)
          .setUse(ContactPoint.ContactPointUse.WORK));
    }
    String email = Values.firstText(data.get("email"), meta.get("email"));
    if (email != null) {
      practitioner.addTelecom(new ContactPoint().setSystem(ContactPoint.ContactPointSystem.EMAIL).setValue(email)
          .setUse(ContactPoint.ContactPointUse.WORK));
    }
    return practitioner;
  }

  /**
   * The professional who reviewed the automated output. A reviewed result must name a
   * practitioner (ResultStatusPolicy rejects it otherwise), so a review without a reviewer id is
   * an input error rather than something to fill with a placeholder.
   */
  private static Practitioner reviewer(AnalysisView.Review review, Practitioner practitioner) {
    if (!review.reviewed()) {
      return null;
    }
    String reviewerId = review.reviewerId();
    if (reviewerId == null) {
      throw new MappingException("reviewer_missing", "A revisão profissional precisa identificar quem revisou.");
    }
    String resourceId = Values.stableId("practitioner", reviewerId);
    if (practitioner != null
        && (resourceId.equals(practitioner.getIdPart())
            || practitioner.getIdentifier().stream().anyMatch(id -> reviewerId.equals(id.getValue())))) {
      return null;
    }
    Practitioner reviewer = new Practitioner();
    reviewer.setId(resourceId);
    reviewer.getMeta().addProfile(ClinicalFhir.PROFILE_PRACTITIONER);
    reviewer.addIdentifier(identifier("practitioner-id", reviewerId));
    reviewer.setActive(true);
    if (review.reviewerName() != null) {
      reviewer.addName(humanName(review.reviewerName()));
    }
    return reviewer;
  }

  Organization organization(String localId, String name, String kind, String parentId) {
    Organization organization = new Organization();
    organization.setId(Values.stableId("organization-" + kind, localId, name));
    organization.getMeta().addProfile(ClinicalFhir.PROFILE_ORGANIZATION);
    organization.addIdentifier(identifier("organization-id", localId));
    organization.setActive(true);
    organization.addType(WoundTerminology.organizationType(kind));
    String display = name == null ? localId : name;
    organization.setName(display);
    if (!localId.equals(display)) {
      organization.addAlias(localId);
    }
    if (parentId != null) {
      organization.setPartOf(new Reference("Organization/" + parentId));
    }
    organization.addExtension(ClinicalFhir.EXTENSION_ORGANIZATION_SCOPE, WoundTerminology.organizationType(kind));
    return organization;
  }

  PractitionerRole practitionerRole(
      Practitioner practitioner, Payload data, Payload evaluation, Organization organization) {
    Payload meta = data.metadata();
    Payload evaluationMeta = evaluation.metadata();
    String role = Values.firstText(
        data.get("role"), data.get("professional_role"), meta.get("professional_role"),
        evaluation.get("professional_role"), evaluationMeta.get("professional_role"), "clinician");
    String organizationId = organization == null ? null : organization.getIdPart();
    PractitionerRole resource = new PractitionerRole();
    resource.setId(Values.stableId("practitioner-role",
        data.get("role_id"), evaluation.get("role_id"), data.get("id"), data.get("practitioner_id"),
        evaluation.get("professional_id"), organizationId, role));
    resource.getMeta().addProfile(ClinicalFhir.PROFILE_PRACTITIONER_ROLE);
    resource.addIdentifier(identifier("practitioner-role-id", Values.firstText(
        data.get("role_id"), data.get("id"), evaluation.get("professional_id"),
        practitioner.getIdPart() + ":" + (organizationId == null ? "unscoped" : organizationId) + ":"
            + Values.resourceSlug(role))));
    resource.setActive(true);
    String start = Values.dateTime(
        Values.firstNonEmpty(evaluation.get("evaluation_date"), evaluation.get("created_at")), "evaluation_date");
    if (start != null) {
      resource.setPeriod(new Period().setStartElement(new DateTimeType(start)));
    }
    resource.setPractitioner(ref(practitioner));
    if (organization != null) {
      resource.setOrganization(ref(organization));
    }
    resource.addCode(WoundTerminology.practitionerRole(role));
    resource.addSpecialty(WoundTerminology.local("practice-setting", "wound-care", "Wound care"));
    return resource;
  }

  // ---------------------------------------------------------------- clinical resources

  Encounter encounter(
      String encounterId, Patient patient, Payload data, Payload evaluation, Payload result,
      Practitioner practitioner, Condition condition, Organization provider) {
    Payload meta = data.metadata();
    Payload evaluationMeta = evaluation.metadata();
    Encounter encounter = new Encounter();
    encounter.setId(encounterId);
    encounter.getMeta().addProfile(ClinicalFhir.PROFILE_ENCOUNTER);
    String caseId = Values.firstText(data.get("case_id"), evaluation.get("case_id"));
    String evaluationId = Values.firstText(data.get("evaluation_id"), evaluation.get("id"));
    if (caseId != null) {
      encounter.addIdentifier(identifier("case-id", caseId));
    }
    if (evaluationId != null) {
      encounter.addIdentifier(identifier("evaluation-id", evaluationId));
    }
    String status = Values.firstText(data.get("status"), data.get("encounter_status"), meta.get("encounter_status"),
        evaluation.get("encounter_status"), evaluationMeta.get("encounter_status"), "finished");
    encounter.setStatus(ENCOUNTER_STATUS.getOrDefault(Values.slugify(status), Encounter.EncounterStatus.FINISHED));
    String rawClass = Values.firstText(data.get("class_code"), data.get("encounter_class"),
        meta.get("encounter_class"), evaluation.get("encounter_class"), evaluationMeta.get("encounter_class"), "AMB");
    String[] encounterClass = ENCOUNTER_CLASS.getOrDefault(
        Values.resourceSlug(rawClass).toUpperCase(Locale.ROOT).replace('-', '_'), ENCOUNTER_CLASS.get("AMB"));
    encounter.setClass_(new Coding(ClinicalFhir.ACT_CODE, encounterClass[0], encounterClass[1]));
    encounter.addType(WoundTerminology.encounterType(Values.resourceSlug(
        Values.firstText(data.get("encounter_type_code"), data.get("type_code"), "wound-evaluation"))));
    encounter.setServiceType(WoundTerminology.serviceType(Values.resourceSlug(
        Values.firstText(data.get("service_type_code"), data.get("service_type"), "wound-care-follow-up"))));
    encounter.setSubject(ref(patient));
    if (practitioner != null) {
      encounter.addParticipant().addType(new CodeableConcept().setText("Performer")).setIndividual(ref(practitioner));
    }
    if (provider != null) {
      encounter.setServiceProvider(ref(provider));
    }
    String start = Values.dateTime(Values.firstNonEmpty(
        data.get("period_start"), evaluation.get("evaluation_date"), evaluation.get("created_at")), "period_start");
    String end = Values.dateTime(Values.firstNonEmpty(
        data.get("period_end"), result.get("generated_at"), evaluation.get("updated_at"),
        evaluation.get("created_at"), evaluation.get("evaluation_date")), "period_end");
    if (start != null || end != null) {
      Period period = new Period();
      if (start != null) {
        period.setStartElement(new DateTimeType(start));
      }
      if (end != null) {
        period.setEndElement(new DateTimeType(end));
      }
      encounter.setPeriod(period);
    }
    String woundType = Values.firstText(data.get("wound_type"), evaluation.get("wound_type"));
    String reason = Values.firstText(data.get("reason_text"), data.get("clinical_description"),
        evaluation.get("clinical_description"), woundType, "Clinical wound follow-up");
    encounter.addReasonCode(WoundTerminology.encounterReason(
        Values.resourceSlug(woundType == null ? "wound-assessment" : woundType), reason));
    encounter.addDiagnosis().setCondition(ref(condition)).setRank(1);
    return encounter;
  }

  Condition condition(
      Patient patient, Payload evaluation, Payload result, AnalysisView analysis, Practitioner practitioner,
      Reference reviewer, String encounterId) {
    Condition condition = new Condition();
    condition.setId(Values.fhirId("condition", evaluation.get("case_id"), result.get("case_id")));
    condition.getMeta().addProfile(ClinicalFhir.PROFILE_CONDITION);
    tagResult(condition, analysis);
    condition.setClinicalStatus(new CodeableConcept(new Coding(
        "http://terminology.hl7.org/CodeSystem/condition-clinical", "active", "Active")));
    String verification = analysis.review.accepted() ? "confirmed" : analysis.review.rejected() ? "refuted" : "provisional";
    condition.setVerificationStatus(new CodeableConcept(new Coding(
        "http://terminology.hl7.org/CodeSystem/condition-ver-status", verification, Values.titleCase(verification))));
    condition.addCategory(new CodeableConcept(new Coding(
        "http://terminology.hl7.org/CodeSystem/condition-category", "encounter-diagnosis", "Encounter Diagnosis")));
    String risk = analysis.riskLevel(result);
    if (risk != null) {
      condition.setSeverity(WoundTerminology.riskLevel(risk));
    }
    condition.setCode(WoundTerminology.woundClassification(etiology(Values.firstText(
        analysis.inference.get("etiology"), evaluation.get("wound_type"), result.get("etiology")))));
    condition.setSubject(ref(patient));
    if (encounterId != null) {
      condition.setEncounter(new Reference("Encounter/" + encounterId));
    }
    if (practitioner != null) {
      condition.setRecorder(ref(practitioner));
    }
    if (reviewer != null) {
      condition.setAsserter(reviewer.copy());
    }
    String bodySite = Values.firstText(evaluation.get("wound_location"), evaluation.get("body_site"));
    if (bodySite != null) {
      condition.addBodySite(new CodeableConcept().setText(bodySite));
    }
    String recorded = Values.dateTime(
        Values.firstNonEmpty(result.get("generated_at"), evaluation.get("evaluation_date")), "generated_at");
    if (recorded != null) {
      condition.setRecordedDateElement(new DateTimeType(recorded));
    }
    note(condition.getNote(), analysis.summary(result));
    Double confidence = Values.number(analysis.inference.get("confidence"));
    if (confidence != null) {
      condition.addExtension(ClinicalFhir.EXTENSION_AI_CONFIDENCE, new DecimalType(Values.decimal(confidence, 4)));
    }
    return condition;
  }

  Media media(
      Patient patient, Object image, Payload evaluation, Practitioner practitioner, String encounterId, int index) {
    Payload data = image instanceof Map<?, ?> ? Payload.of(image) : Payload.of(Map.of("url", image));
    Attachment attachment = attachment(data, evaluation);
    if (attachment == null) {
      return null;
    }
    String fallback = Values.firstText(evaluation.get("id"), evaluation.get("case_id"), "evaluation") + "-" + (index + 1);
    String localId = Values.firstText(data.get("id"), data.get("image_id"), data.get("storage_key"), data.get("url"),
        fallback);
    Media media = new Media();
    media.setId(Values.stableId("media", data.get("id"), data.get("image_id"), data.get("storage_key"),
        data.get("url"), fallback));
    media.getMeta().addProfile(ClinicalFhir.PROFILE_MEDIA);
    media.addIdentifier(identifier("media-id", localId));
    media.setStatus(Media.MediaStatus.COMPLETED);
    String category = attachment.getContentType().split("/")[0].toLowerCase(Locale.ROOT);
    String mediaType = switch (category) {
      case "video" -> "video";
      case "audio" -> "audio";
      default -> "image";
    };
    media.setType(new CodeableConcept(new Coding(
        "http://terminology.hl7.org/CodeSystem/media-type", mediaType, Values.titleCase(mediaType))));
    media.setModality(WoundTerminology.local("media-modality", "clinical-wound-image", "Clinical wound image"));
    media.setSubject(ref(patient));
    if (encounterId != null) {
      media.setEncounter(new Reference("Encounter/" + encounterId));
    }
    if (attachment.hasCreation()) {
      media.setCreated(new DateTimeType(attachment.getCreationElement().getValueAsString()));
    }
    if (practitioner != null) {
      media.setOperator(ref(practitioner));
    }
    String woundType = Values.firstText(evaluation.get("wound_type"), "wound-assessment");
    CodeableConcept reason = WoundTerminology.local("media-reason", Values.resourceSlug(woundType),
        Values.titleCase(woundType));
    reason.setText(Values.firstText(data.get("reason_text"), evaluation.get("clinical_description"),
        "Clinical wound assessment image capture"));
    media.addReasonCode(reason);
    String bodySite = Values.firstText(evaluation.get("wound_location"), evaluation.get("body_site"));
    if (bodySite != null) {
      media.setBodySite(new CodeableConcept().setText(bodySite));
    }
    media.setContent(attachment);
    return media;
  }

  Observation observation(
      Patient patient, Payload evaluation, Payload result, AnalysisView analysis, Practitioner practitioner,
      Reference reviewer, String encounterId) {
    Payload inference = analysis.inference;
    Observation observation = new Observation();
    observation.setId(Values.fhirId("observation", evaluation.get("id"), result.get("evaluation_id")));
    observation.getMeta().addProfile(ClinicalFhir.PROFILE_OBSERVATION);
    tagResult(observation, analysis);
    observation.setStatus(analysis.review.accepted() ? Observation.ObservationStatus.FINAL
        : analysis.review.rejected() ? Observation.ObservationStatus.ENTEREDINERROR
        : Observation.ObservationStatus.PRELIMINARY);
    observation.addCategory(new CodeableConcept(new Coding(
        "http://terminology.hl7.org/CodeSystem/observation-category", "exam", "Exam")));
    observation.setCode(new CodeableConcept(
        new Coding(ClinicalFhir.LOINC, ClinicalFhir.LOINC_WOUND_PANEL, "Wound assessment panel"))
        .setText("Heal+ wound assessment"));
    observation.setSubject(ref(patient));
    if (encounterId != null) {
      observation.setEncounter(new Reference("Encounter/" + encounterId));
    }
    String effective = Values.dateTime(
        Values.firstNonEmpty(evaluation.get("evaluation_date"), result.get("generated_at")), "evaluation_date");
    if (effective != null) {
      observation.setEffective(new DateTimeType(effective));
    }
    String issued = Values.dateTime(
        Values.firstNonEmpty(result.get("generated_at"), evaluation.get("evaluation_date")), "generated_at");
    if (Values.isInstant(issued)) {
      observation.setIssuedElement(new InstantType(issued));
    }
    if (practitioner != null) {
      observation.addPerformer(ref(practitioner));
    }
    if (reviewer != null && observation.getPerformer().stream()
        .noneMatch(existing -> existing.getReference() != null && existing.getReference().equals(reviewer.getReference()))) {
      observation.addPerformer(reviewer.copy());
    }
    String bodySite = Values.firstText(evaluation.get("wound_location"), evaluation.get("body_site"));
    if (bodySite != null) {
      observation.setBodySite(new CodeableConcept().setText(bodySite));
    }
    observation.setMethod(WoundTerminology.local(
        "analysis-method", "computer-vision-wound-analysis", "Computer vision wound analysis"));

    Map<String, Double> tissue = tissuePercentages(evaluation, result, inference);
    for (String key : TISSUE_ORDER) {
      Double value = tissue.get(key);
      if (value != null) {
        observation.addComponent().setCode(WoundTerminology.clinicalScore(key)).setValue(ucum(value, "%"));
      }
    }
    Double area = Values.firstNumber(inference.get("wound_area_cm2"), evaluation.get("wound_area_cm2"),
        result.get("wound_area_cm2"), result.get("area_cm2"));
    if (area != null) {
      observation.addComponent().setCode(WoundTerminology.clinicalScore("wound-area")).setValue(ucum(area, "cm2"));
    }
    Double depth = Values.number(evaluation.get("depth_mm"));
    if (depth != null) {
      observation.addComponent()
          .setCode(new CodeableConcept(new Coding(ClinicalFhir.LOINC, ClinicalFhir.LOINC_WOUND_DEPTH, "Depth of wound"))
              .setText("Depth of wound"))
          .setValue(ucum(depth, "mm"));
    }
    score(observation, "pain-score", Values.number(evaluation.get("pain_score")));
    score(observation, "push-score", Values.number(evaluation.get("push_score")));
    score(observation, "bwat-score", Values.number(evaluation.get("bwat_score")));
    score(observation, "wound-health-score", Values.firstNumber(
        evaluation.get("health_score"), inference.get("health_score"), result.get("health_score")));
    Double confidence = Values.number(inference.get("confidence"));
    score(observation, "ai-confidence", confidence == null ? null : confidence * 100.0);
    String risk = analysis.riskLevel(result);
    if (risk != null) {
      observation.addComponent().setCode(WoundTerminology.clinicalScore("risk-level"))
          .setValue(WoundTerminology.riskLevel(risk));
      observation.addInterpretation(WoundTerminology.riskLevel(risk));
    }
    note(observation.getNote(), analysis.summary(result));
    // DiagnosticReport has no note in R4 (the Python mapper emitted one); recommendations stay
    // with the assessment they derive from.
    for (Object recommendation : analysis.recommendations()) {
      note(observation.getNote(), Values.text(recommendation));
    }
    return observation;
  }

  DiagnosticReport diagnosticReport(
      Patient patient, Observation observation, Condition condition, Payload evaluation, Payload result,
      AnalysisView analysis, List<Media> media, Practitioner practitioner, Reference reviewer, String encounterId) {
    DiagnosticReport report = new DiagnosticReport();
    report.setId(Values.fhirId("report", result.get("evaluation_id"), evaluation.get("id")));
    report.getMeta().addProfile(ClinicalFhir.PROFILE_DIAGNOSTIC_REPORT);
    tagResult(report, analysis);
    report.setStatus(analysis.review.accepted() ? DiagnosticReport.DiagnosticReportStatus.FINAL
        : analysis.review.rejected() ? DiagnosticReport.DiagnosticReportStatus.ENTEREDINERROR
        : DiagnosticReport.DiagnosticReportStatus.PRELIMINARY);
    report.addCategory(new CodeableConcept(new Coding(
        "http://terminology.hl7.org/CodeSystem/v2-0074", "IMG", "Diagnostic Imaging")));
    report.setCode(WoundTerminology.local("diagnostic-report", "wound-assessment-report", "Wound assessment report")
        .setText("Heal+ wound diagnostic report"));
    report.setSubject(ref(patient));
    if (encounterId != null) {
      report.setEncounter(new Reference("Encounter/" + encounterId));
    }
    if (observation.hasEffective()) {
      report.setEffective(observation.getEffective().copy());
    }
    if (observation.hasIssued()) {
      report.setIssuedElement(observation.getIssuedElement().copy());
    }
    if (practitioner != null) {
      report.addPerformer(ref(practitioner));
    }
    if (reviewer != null) {
      report.addResultsInterpreter(reviewer.copy());
    }
    report.addResult(ref(observation));
    String summary = analysis.summary(result);
    if (summary != null) {
      report.setConclusion(summary);
    }
    report.addConclusionCode(condition.getCode().copy());
    for (Media item : media) {
      report.addMedia()
          .setComment(Values.firstText(item.getContent().getTitle(), "Clinical wound media"))
          .setLink(ref(item));
    }
    return report;
  }

  CarePlan carePlan(Patient patient, Payload data, Condition condition, Practitioner practitioner, String encounterId) {
    CarePlan plan = new CarePlan();
    plan.setId(Values.fhirId("careplan", data.get("id")));
    plan.getMeta().addProfile(ClinicalFhir.PROFILE_CARE_PLAN);
    String status = Values.firstText(data.get("status"), "active");
    try {
      plan.setStatus(CarePlan.CarePlanStatus.fromCode(status.toLowerCase(Locale.ROOT)));
    } catch (Exception e) {
      throw new MappingException("care_plan_status_unknown", "Status do plano de cuidado não reconhecido.");
    }
    plan.setIntent(CarePlan.CarePlanIntent.PLAN);
    plan.setTitle(Values.firstText(data.get("title"), "Heal+ wound care plan"));
    plan.setDescription(Values.firstText(data.metadata().get("summary"), data.get("description"),
        "Care plan generated from Heal+ wound assessment"));
    plan.setSubject(ref(patient));
    if (encounterId != null) {
      plan.setEncounter(new Reference("Encounter/" + encounterId));
    }
    if (practitioner != null) {
      plan.setAuthor(ref(practitioner));
    }
    String created = Values.dateTime(data.get("created_at"), "care_plan.created_at");
    String due = Values.dateTime(data.get("review_due_date"), "care_plan.review_due_date");
    if (created != null) {
      plan.setCreatedElement(new DateTimeType(created));
    }
    if (created != null || due != null) {
      Period period = new Period();
      if (created != null) {
        period.setStartElement(new DateTimeType(created));
      }
      if (due != null) {
        period.setEndElement(new DateTimeType(due));
      }
      plan.setPeriod(period);
    }
    plan.addAddresses(ref(condition));
    List<?> tasks = data.get("tasks") instanceof List<?> list ? list : data.list("activities");
    for (Object task : tasks) {
      plan.addActivity().setDetail(activity(task));
    }
    for (Object goal : data.list("goals")) {
      note(plan.getNote(), Values.text(goal));
    }
    for (Object alert : data.list("alerts")) {
      Payload value = Payload.of(alert);
      note(plan.getNote(), Values.firstText(value.get("reason"), value.get("type")));
    }
    return plan;
  }

  Provenance provenance(
      List<Resource> targets, Payload evaluation, Payload result, AnalysisView analysis, Practitioner practitioner,
      PractitionerRole role, Reference reviewer, Organization organization, List<Media> media) {
    Provenance provenance = new Provenance();
    StringBuilder signature = new StringBuilder();
    for (Resource target : targets) {
      provenance.addTarget(ref(target));
      signature.append(target.fhirType()).append(':').append(target.getIdElement().getIdPart()).append(',');
    }
    provenance.setId(Values.stableId("provenance", evaluation.get("id"), result.get("evaluation_id"),
        result.get("case_id"), result.get("generated_at"), signature));
    provenance.getMeta().addProfile(ClinicalFhir.PROFILE_PROVENANCE);
    String recorded = null;
    for (Object candidate : new Object[] {
        result.get("generated_at"), evaluation.get("updated_at"), evaluation.get("evaluation_date")}) {
      String value = Values.dateTime(candidate, "recorded");
      if (Values.isInstant(value)) {
        recorded = value;
        break;
      }
    }
    // Provenance.recorded is when this record was made; the export time is the honest fallback.
    provenance.setRecordedElement(new InstantType(recorded != null ? recorded : now()));
    provenance.addReason(WoundTerminology.local(
        "provenance-reason", "clinical-interoperability-export", "Clinical interoperability export"));
    provenance.setActivity(WoundTerminology.local(
        "provenance-activity", "derive-fhir-wound-case", "Derive wound case bundle"));

    if (practitioner != null) {
      Provenance.ProvenanceAgentComponent author = provenance.addAgent()
          .setType(WoundTerminology.provenanceAgentType("author"))
          .setWho(ref(practitioner));
      author.addRole(WoundTerminology.practitionerRole(
          Values.firstText(evaluation.get("professional_role"), "clinician")));
      if (organization != null) {
        author.setOnBehalfOf(ref(organization));
      }
    }
    if (analysis.present) {
      String model = Values.firstText(result.get("model_version"), result.get("contract_version"),
          analysis.inference.get("model_version"), "heal-fhir-pipeline");
      Provenance.ProvenanceAgentComponent assembler = provenance.addAgent()
          .setType(WoundTerminology.provenanceAgentType("assembler"))
          .setWho(new Reference().setIdentifier(identifier("ai-pipeline", model))
              .setDisplay(Values.firstText(result.get("analysis_type"), "Heal+ AI wound assessment pipeline")));
      assembler.addRole(WoundTerminology.local("automation-role", "clinical-ai-pipeline", "Clinical AI pipeline"));
      if (role != null) {
        assembler.setOnBehalfOf(ref(role));
      }
    }
    if (reviewer != null) {
      Provenance.ProvenanceAgentComponent verifier = provenance.addAgent()
          .setType(WoundTerminology.provenanceAgentType("verifier"))
          .setWho(reviewer.copy());
      verifier.addRole(WoundTerminology.practitionerRole(
          Values.firstText(analysis.review.reviewerRole(), "clinician")));
      if (organization != null) {
        verifier.setOnBehalfOf(ref(organization));
      }
    }
    if (!provenance.hasAgent()) {
      provenance.addAgent()
          .setType(WoundTerminology.provenanceAgentType("author"))
          .setWho(new Reference().setIdentifier(identifier("system-actor", "heal-system")).setDisplay("Heal+ system"));
    }
    for (Media item : media) {
      provenance.addEntity().setRole(Provenance.ProvenanceEntityRole.SOURCE).setWhat(ref(item));
    }
    String evaluationId = evaluation.text("id");
    if (evaluationId != null) {
      provenance.addEntity().setRole(Provenance.ProvenanceEntityRole.SOURCE).setWhat(new Reference()
          .setIdentifier(identifier("evaluation-id", evaluationId)).setDisplay("Heal+ wound evaluation"));
    }
    return provenance;
  }

  Bundle bundle(List<Resource> resources, Bundle.BundleType type) {
    Bundle bundle = new Bundle();
    bundle.getMeta().addProfile(ClinicalFhir.PROFILE_CASE_BUNDLE);
    bundle.getMeta().addTag(ClinicalFhir.codeSystem("contract-version"), ClinicalFhir.CONTRACT_VERSION,
        "Heal+ wound case contract");
    bundle.setType(type);
    bundle.setTimestampElement(new InstantType(now()));
    for (Resource resource : resources) {
      String identity = resource.fhirType() + "/" + resource.getIdElement().getIdPart();
      Bundle.BundleEntryComponent entry = bundle.addEntry()
          .setFullUrl(ClinicalFhir.BASE + "/" + identity)
          .setResource(resource);
      if (type == Bundle.BundleType.TRANSACTION) {
        entry.getRequest().setMethod(Bundle.HTTPVerb.PUT).setUrl(identity);
      }
    }
    return bundle;
  }

  // ---------------------------------------------------------------- helpers

  /**
   * Marks automated output as such, with its review state, so the FHIR store can enforce the
   * preliminary-until-reviewed rule. Output without an analysis is the professional's own record.
   */
  private static void tagResult(DomainResource resource, AnalysisView analysis) {
    if (analysis.present) {
      resource.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML, "Automated analysis");
      resource.getMeta().addTag(HealFhir.REVIEW_STATUS_SYSTEM, analysis.review.status(),
          Values.titleCase(analysis.review.status()));
    } else {
      resource.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_CLINICIAN, "Clinician record");
    }
  }

  private static Map<String, Double> tissuePercentages(Payload... sources) {
    Map<String, Double> tissue = new LinkedHashMap<>();
    for (Payload source : sources) {
      for (Object candidate : new Object[] {
          source.get("tissue_percentages"), source.get("tissue_composition"),
          source.child("segmentation").get("tissue_percentages"), source.child("inference").get("tissue_percentages")}) {
        Payload values = Payload.of(candidate);
        for (Map.Entry<String, Object> entry : values.asMap().entrySet()) {
          String key = TISSUE_ALIASES.get(Values.slugify(entry.getKey()));
          Double value = Values.number(entry.getValue());
          if (key != null && value != null) {
            if (value < 0 || value > 100) {
              throw new MappingException("tissue_percentage_out_of_range", "Percentual de tecido fora de 0 a 100.");
            }
            tissue.put(key, value);
          }
        }
      }
    }
    return tissue;
  }

  private static List<Object> images(Payload evaluation, Payload result, List<?> explicit) {
    List<Object> candidates = new ArrayList<>(explicit);
    candidates.addAll(evaluation.list("images"));
    candidates.addAll(result.list("images"));
    Set<String> seen = new LinkedHashSet<>();
    List<Object> unique = new ArrayList<>();
    for (Object image : candidates) {
      Payload data = Payload.of(image);
      String identity = image instanceof Map<?, ?>
          ? Values.firstText(data.get("id"), data.get("image_id"), data.get("storage_key"), data.get("url"),
              data.get("image_url"), data.get("data"))
          : Values.text(image);
      if (identity != null && seen.add(identity)) {
        unique.add(image);
      }
    }
    return unique;
  }

  /**
   * Inline base64 or a remote reference. Local file paths are not read: the mapper runs as a
   * service, and resolving caller-supplied paths would expose the host's files.
   */
  private static Attachment attachment(Payload data, Payload evaluation) {
    String contentType = Values.firstText(data.get("content_type"), data.get("mime_type"));
    String title = Values.firstText(data.get("title"), data.get("name"), "Clinical wound image");
    String creation = Values.dateTime(Values.firstNonEmpty(data.get("captured_at"), data.get("created_at"),
        data.get("date"), evaluation.get("evaluation_date")), "captured_at");
    Attachment attachment = new Attachment().setTitle(title);
    if (creation != null) {
      attachment.setCreationElement(new DateTimeType(creation));
    }
    String inline = data.text("data");
    if (inline != null) {
      try {
        attachment.setDataElement(new org.hl7.fhir.r4.model.Base64BinaryType(Base64.getDecoder().decode(inline)));
      } catch (IllegalArgumentException e) {
        return null;
      }
      return attachment.setContentType(contentType == null ? "image/jpeg" : contentType);
    }
    String url = Values.firstText(data.get("url"), data.get("image_url"), data.get("storage_url"));
    if (url == null || !(url.startsWith("https://") || url.startsWith("urn:"))) {
      return null;
    }
    return attachment.setUrl(url).setContentType(contentType != null ? contentType : guessContentType(url));
  }

  private static String guessContentType(String url) {
    String path = url.toLowerCase(Locale.ROOT).replaceAll("[?#].*$", "");
    if (path.endsWith(".png")) {
      return "image/png";
    }
    if (path.endsWith(".webp")) {
      return "image/webp";
    }
    return "image/jpeg";
  }

  private static CarePlan.CarePlanActivityDetailComponent activity(Object task) {
    CarePlan.CarePlanActivityDetailComponent detail = new CarePlan.CarePlanActivityDetailComponent()
        .setStatus(CarePlan.CarePlanActivityStatus.SCHEDULED);
    if (!(task instanceof Map<?, ?>)) {
      return detail.setDescription(Values.firstText(task, "Unstructured care task"));
    }
    Payload data = Payload.of(task);
    List<String> parts = new ArrayList<>();
    parts.add(Values.firstText(data.get("title"), data.get("description"), "Care task"));
    String instructions = data.text("instructions");
    if (instructions != null) {
      parts.add(instructions);
    }
    joined("Materials: ", data.list("materials"), parts);
    joined("Precautions: ", data.list("precautions"), parts);
    detail.setDescription(String.join(" ", parts));
    String frequency = Values.firstText(data.get("frequency"), data.get("scheduledString"), data.get("schedule"));
    if (frequency != null) {
      detail.setScheduled(new org.hl7.fhir.r4.model.StringType(frequency));
    }
    return detail;
  }

  private static void joined(String label, List<?> values, List<String> parts) {
    List<String> items = values.stream().map(Values::text).filter(value -> value != null).toList();
    if (!items.isEmpty()) {
      parts.add(label + String.join(", ", items));
    }
  }

  private static void score(Observation observation, String code, Double value) {
    if (value != null) {
      observation.addComponent().setCode(WoundTerminology.clinicalScore(code))
          .setValue(new Quantity().setValueElement(new DecimalType(Values.decimal(value, 2))));
    }
  }

  private static Quantity ucum(double value, String unit) {
    return new Quantity().setValueElement(new DecimalType(Values.decimal(value, 2)))
        .setUnit(unit).setSystem(ClinicalFhir.UCUM).setCode(unit);
  }

  private static void note(List<Annotation> notes, String text) {
    if (text != null && !text.isBlank()) {
      notes.add(new Annotation().setText(text.trim()));
    }
  }

  private static String etiology(String value) {
    String slug = Values.slugify(value);
    if (slug.isEmpty()) {
      return "unspecified_wound";
    }
    return ETIOLOGY_ALIASES.getOrDefault(slug, slug);
  }

  private static HumanName humanName(String fullName) {
    String[] parts = fullName.trim().split("\\s+");
    HumanName name = new HumanName().setUse(HumanName.NameUse.OFFICIAL).setText(fullName.trim());
    name.setFamily(parts[parts.length - 1]);
    for (int i = 0; i < Math.max(1, parts.length - 1); i++) {
      name.addGiven(parts[i]);
    }
    return name;
  }

  private static Identifier identifier(String namespace, String value) {
    return new Identifier().setSystem(ClinicalFhir.namingSystem(namespace)).setValue(value)
        .setUse(Identifier.IdentifierUse.OFFICIAL);
  }

  private static Reference ref(Resource resource) {
    return new Reference(resource.fhirType() + "/" + resource.getIdElement().getIdPart());
  }

  private static void addIfPresent(List<Resource> target, Resource... resources) {
    for (Resource resource : resources) {
      if (resource != null) {
        target.add(resource);
      }
    }
  }

  private static boolean hasPractitionerContext(Payload data, Payload evaluation) {
    Payload meta = data.metadata();
    Payload evaluationMeta = evaluation.metadata();
    return Values.firstText(
        data.get("id"), data.get("practitioner_id"), data.get("professional_id"), data.get("uid"),
        data.get("name"), data.get("full_name"), data.get("professional_name"),
        meta.get("professional_id"), meta.get("professional_name"),
        evaluation.get("practitioner_id"), evaluation.get("professional_id"), evaluation.get("professional_name"),
        evaluationMeta.get("practitioner_id"), evaluationMeta.get("professional_id"),
        evaluationMeta.get("professional_name")) != null;
  }

  private static boolean hasEncounterContext(Payload encounter, Payload evaluation) {
    return !encounter.isEmpty() || Values.firstText(evaluation.get("id"), evaluation.get("case_id"),
        evaluation.get("evaluation_date"), evaluation.get("wound_type"), evaluation.get("wound_location")) != null;
  }

  private static String encounterId(Payload encounter, Payload evaluation) {
    return Values.stableId("encounter",
        encounter.get("id"), encounter.get("encounter_id"), encounter.metadata().get("encounter_id"),
        evaluation.get("encounter_id"), evaluation.metadata().get("encounter_id"), evaluation.get("id"),
        encounter.get("evaluation_id"), encounter.get("case_id"), evaluation.get("case_id"));
  }

  private String now() {
    return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS).format(INSTANT);
  }

  /** Health unit and care team that scope the evaluation. */
  private record Scope(String unitId, String unitName, String teamId, String teamName) {

    static Scope resolve(Payload practitioner, Payload encounter, Payload evaluation) {
      Payload[] sources = {practitioner, encounter, evaluation,
          practitioner.metadata(), encounter.metadata(), evaluation.metadata()};
      String unitId = pick(sources, "unit_id", "unit", "facility_id", "service_provider_id");
      String unitName = pick(sources, "unit_name", "unit_display", "unit_label", "facility_name", "service_provider_name");
      String teamId = pick(sources, "team_id", "team", "care_team_id");
      String teamName = pick(sources, "team_name", "team_display", "team_label", "care_team_name");
      return new Scope(unitId, unitName == null ? unitId : unitName, teamId, teamName == null ? teamId : teamName);
    }

    private static String pick(Payload[] sources, String... keys) {
      for (Payload source : sources) {
        for (String key : keys) {
          String value = source.text(key);
          if (value != null) {
            return value;
          }
        }
      }
      return null;
    }
  }
}
