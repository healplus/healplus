package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.PolicyViolationException;
import br.org.redisus.heal.fhir.core.ResultStatusPolicy;
import br.org.redisus.heal.fhir.core.ServiceRole;
import ca.uhn.fhir.context.FhirContext;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.Test;

class WoundCaseMapperTest {

  private final FhirContext fhir = FhirContext.forR4Cached();
  private final WoundCaseMapper mapper = new WoundCaseMapper(Fixtures.CLOCK);
  private final WoundBundleContract contract = new WoundBundleContract(fhir);

  @Test
  void mapsReviewedCaseIntoContractBundle() {
    Bundle bundle = mapper.map(Fixtures.input(Fixtures.venousUlcerCase()), Bundle.BundleType.COLLECTION);

    assertThat(types(bundle)).containsExactly(
        "Patient", "Organization", "Organization", "Practitioner", "PractitionerRole", "Condition", "Encounter",
        "Media", "Observation", "DiagnosticReport", "CarePlan", "Provenance");
    assertThat(contract.violations(bundle)).isEmpty();
    assertThat(bundle.getMeta().getTag()).anyMatch(tag -> ClinicalFhir.CONTRACT_VERSION.equals(tag.getCode()));

    Observation observation = only(bundle, Observation.class);
    assertThat(observation.getStatus()).isEqualTo(Observation.ObservationStatus.FINAL);
    assertThat(observation.getIdPart()).isEqualTo("evaluation-2026-04-19-001");
    assertThat(observation.getComponent()).extracting(c -> c.getCode().getCodingFirstRep().getCode())
        .contains("granulation", "slough", "necrosis", ClinicalFhir.LOINC_WOUND_AREA, ClinicalFhir.LOINC_WOUND_DEPTH,
            ClinicalFhir.LOINC_PAIN, "push-score", "bwat-score", "wound-health-score", "ai-confidence", "risk-level");

    Condition condition = only(bundle, Condition.class);
    assertThat(condition.getVerificationStatus().getCodingFirstRep().getCode()).isEqualTo("confirmed");
    assertThat(condition.getSeverity().getCodingFirstRep().getSystem()).isEqualTo(ClinicalFhir.codeSystem("risk-level"));
    assertThat(condition.getCode().getCodingFirstRep().getCode()).isEqualTo("venous_ulcer");

    DiagnosticReport report = only(bundle, DiagnosticReport.class);
    assertThat(report.getResultsInterpreter()).extracting(r -> r.getReference())
        .containsExactly("Practitioner/practitioner-user-helena-martins");
    assertThat(report.getPresentedForm()).as("image bytes are not duplicated in the report").isEmpty();
    assertThat(report.getMedia()).hasSize(1);
  }

  @Test
  void reviewedOutputIsAcceptedByTheStoreStatusPolicy() {
    Bundle bundle = mapper.map(Fixtures.input(Fixtures.venousUlcerCase()), Bundle.BundleType.TRANSACTION);

    for (Resource resource : resources(bundle)) {
      if (ResultStatusPolicy.isGoverned(resource)) {
        assertThat(ResultStatusPolicy.isMlOrigin(resource)).isTrue();
        ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, resource);
      }
    }
  }

  @Test
  void pendingReviewStaysPreliminaryAndCannotBeFinalizedByTheGateway() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    Map<String, Object> result = Fixtures.section(data, "inference_result");
    result.put("review", Map.of("status", "pending"));

    Bundle bundle = mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION);

    assertThat(only(bundle, Observation.class).getStatus()).isEqualTo(Observation.ObservationStatus.PRELIMINARY);
    assertThat(only(bundle, DiagnosticReport.class).getStatus())
        .isEqualTo(DiagnosticReport.DiagnosticReportStatus.PRELIMINARY);
    assertThat(only(bundle, Condition.class).getVerificationStatus().getCodingFirstRep().getCode())
        .isEqualTo("provisional");
    assertThat(only(bundle, DiagnosticReport.class).getResultsInterpreter()).isEmpty();
    Observation observation = only(bundle, Observation.class);
    assertThat(observation.getMeta().getTag(HealFhir.REVIEW_STATUS_SYSTEM, HealFhir.REVIEW_PENDING)).isNotNull();
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.GATEWAY, null, observation))
        .isInstanceOf(PolicyViolationException.class);
  }

  @Test
  void reviewerOtherThanTheEvaluatorBecomesAnIdentifiedPractitioner() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    Fixtures.section(data, "inference_result").put("review",
        Map.of("status", "corrected", "reviewer_id", "user-revisora-01", "reviewer_role", "nurse"));

    Bundle bundle = mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION);

    assertThat(resources(bundle).stream().filter(Practitioner.class::isInstance).map(r -> r.getIdElement().getIdPart()))
        .containsExactly("practitioner-user-helena-martins", "practitioner-user-revisora-01");
    assertThat(only(bundle, DiagnosticReport.class).getResultsInterpreterFirstRep().getReference())
        .isEqualTo("Practitioner/practitioner-user-revisora-01");
    assertThat(only(bundle, Condition.class).getAsserter().getReference())
        .isEqualTo("Practitioner/practitioner-user-revisora-01");
    assertThat(contract.violations(bundle)).isEmpty();
    for (Resource resource : resources(bundle)) {
      if (ResultStatusPolicy.isGoverned(resource)) {
        ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, resource);
      }
    }
  }

  @Test
  void reviewWithoutReviewerIsRejectedInsteadOfUsingAPlaceholder() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    Fixtures.section(data, "inference_result").put("review", Map.of("status", "approved"));

    assertThatThrownBy(() -> mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION))
        .isInstanceOfSatisfying(MappingException.class, e -> assertThat(e.reasonCode()).isEqualTo("reviewer_missing"));
  }

  @Test
  void absentMeasurementsAreOmittedNotDefaulted() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    data.remove("inference_result");
    Map<String, Object> evaluation = Fixtures.section(data, "evaluation");
    for (String key : List.of("tissue_composition", "wound_area_cm2", "depth_mm", "pain_score", "push_score",
        "bwat_score", "health_score")) {
      evaluation.remove(key);
    }

    Bundle bundle = mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION);

    Observation observation = only(bundle, Observation.class);
    assertThat(observation.getComponent()).isEmpty();
    assertThat(observation.getInterpretation()).isEmpty();
    assertThat(only(bundle, Condition.class).hasSeverity()).isFalse();
    assertThat(only(bundle, Condition.class).getExtension()).isEmpty();
    assertThat(observation.getMeta().getTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_CLINICIAN)).isNotNull();
    assertThat(observation.getStatus()).isEqualTo(Observation.ObservationStatus.PRELIMINARY);
  }

  @Test
  void localPathsAndPlainHttpImagesAreNotAttached() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    Fixtures.section(data, "evaluation").put("images", List.of(
        Map.of("image_path", "C:/Windows/win.ini"),
        Map.of("url", "file:///etc/passwd"),
        Map.of("url", "http://example.org/photo.jpg"),
        Map.of("id", "inline-1", "data", "/9j/4AAQSkZJRg==", "content_type", "image/jpeg",
            "captured_at", "2026-04-19T14:31:00-03:00")));

    Bundle bundle = mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION);

    List<Media> media = resources(bundle).stream().filter(Media.class::isInstance).map(Media.class::cast).toList();
    assertThat(media).singleElement().satisfies(item -> {
      assertThat(item.getContent().hasData()).isTrue();
      assertThat(item.getContent().hasUrl()).isFalse();
    });
  }

  @Test
  void localTimeWithoutOffsetIsRejected() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    Fixtures.section(data, "evaluation").put("evaluation_date", "2026-04-19T14:30:00");

    assertThatThrownBy(() -> mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION))
        .isInstanceOfSatisfying(MappingException.class,
            e -> assertThat(e.reasonCode()).isEqualTo("datetime_without_offset"));
  }

  @Test
  void idsAreStableAcrossExportsSoTransactionsUpdateInsteadOfDuplicating() {
    Bundle first = mapper.map(Fixtures.input(Fixtures.venousUlcerCase()), Bundle.BundleType.TRANSACTION);
    Bundle second = mapper.map(Fixtures.input(Fixtures.venousUlcerCase()), Bundle.BundleType.TRANSACTION);

    assertThat(first.getEntry()).extracting(e -> e.getRequest().getUrl())
        .isEqualTo(second.getEntry().stream().map(e -> e.getRequest().getUrl()).toList());
    assertThat(first.getEntry()).allSatisfy(entry -> {
      assertThat(entry.getRequest().getMethod()).isEqualTo(Bundle.HTTPVerb.PUT);
      assertThat(entry.getFullUrl()).isEqualTo(ClinicalFhir.BASE + "/" + entry.getRequest().getUrl());
    });
  }

  @Test
  void patientWithoutLocalIdIsRejected() {
    Map<String, Object> data = Fixtures.venousUlcerCase();
    Fixtures.section(data, "patient").remove("id");

    assertThatThrownBy(() -> mapper.map(Fixtures.input(data), Bundle.BundleType.COLLECTION))
        .isInstanceOfSatisfying(MappingException.class, e -> assertThat(e.reasonCode()).isEqualTo("patient_id_missing"));
  }

  static List<String> types(Bundle bundle) {
    return bundle.getEntry().stream().map(e -> e.getResource().fhirType()).toList();
  }

  static List<Resource> resources(Bundle bundle) {
    return bundle.getEntry().stream().map(Bundle.BundleEntryComponent::getResource).toList();
  }

  static <T extends Resource> T only(Bundle bundle, Class<T> type) {
    List<T> matches = resources(bundle).stream().filter(type::isInstance).map(type::cast).toList();
    assertThat(matches).hasSize(1);
    return matches.get(0);
  }
}
