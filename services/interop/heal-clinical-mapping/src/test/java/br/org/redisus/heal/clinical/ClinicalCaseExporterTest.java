package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CarePlan;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;

class ClinicalCaseExporterTest {

  private final FhirContext fhir = FhirContext.forR4Cached();
  private final ClinicalCaseExporter exporter =
      new ClinicalCaseExporter(new WoundCaseMapper(Fixtures.CLOCK), new WoundBundleContract(fhir));

  @Test
  void exportsLatestEvaluationWithItsCarePlan() {
    ClinicalCaseExporter.CaseExport export = exporter.export(timeline(), null, Bundle.BundleType.COLLECTION);

    assertThat(export.caseId()).isEqualTo("lesion-sintetica-01");
    assertThat(export.evaluationId()).isEqualTo("evaluation-b");
    assertThat(export.carePlanId()).isEqualTo("careplan-b");
    assertThat(export.resourceCount()).isEqualTo(export.bundle().getEntry().size());
    CarePlan plan = WoundCaseMapperTest.only(export.bundle(), CarePlan.class);
    assertThat(plan.getIdPart()).isEqualTo("careplan-b");
    Observation observation = WoundCaseMapperTest.only(export.bundle(), Observation.class);
    assertThat(observation.getBodySite().getText()).as("lesion location fills the evaluation").isEqualTo("sacral");
  }

  @Test
  void exportsRequestedEvaluation() {
    ClinicalCaseExporter.CaseExport export = exporter.export(timeline(), "evaluation-a", Bundle.BundleType.TRANSACTION);

    assertThat(export.evaluationId()).isEqualTo("evaluation-a");
    assertThat(export.carePlanId()).as("falls back to the active plan").isEqualTo("careplan-b");
  }

  @Test
  void rejectsEvaluationOutsideTheCase() {
    assertThatThrownBy(() -> exporter.export(timeline(), "evaluation-x", Bundle.BundleType.COLLECTION))
        .isInstanceOfSatisfying(MappingException.class,
            e -> assertThat(e.reasonCode()).isEqualTo("evaluation_not_in_case"));
  }

  @Test
  void rejectsCaseWithoutEvaluations() {
    Map<String, Object> timeline = new LinkedHashMap<>(timeline().asMap());
    timeline.put("evaluations", List.of());
    assertThatThrownBy(() -> exporter.export(Payload.of(timeline), null, Bundle.BundleType.COLLECTION))
        .isInstanceOfSatisfying(MappingException.class, e -> assertThat(e.reasonCode()).isEqualTo("evaluation_missing"));
  }

  @Test
  void contractFlagsBrokenReferencesAndUnreviewedLoinc() {
    Bundle bundle = exporter.export(timeline(), null, Bundle.BundleType.COLLECTION).bundle();
    Observation observation = WoundCaseMapperTest.only(bundle, Observation.class);
    observation.setSubject(new Reference("Patient/nao-existe"));
    observation.getCode().addCoding(new Coding(ClinicalFhir.LOINC, "8302-2", "Body height"));

    assertThat(new WoundBundleContract(fhir).violations(bundle))
        .anyMatch(error -> error.contains("unresolvable reference"))
        .anyMatch(error -> error.contains("unapproved LOINC code"));
  }

  private static Payload timeline() {
    return Payload.of(Map.of(
        "lesion", Map.of("id", "lesion-sintetica-01", "wound_type", "pressure_injury", "location", "sacral",
            "unit_id", "UBS-Sintetica", "assigned_to_uid", "user-sintetico", "assigned_to_name", "Profissional Sintetico"),
        "patient", Map.of("id", "patient-sintetico-01", "name", "Paciente Sintetico",
            "metadata", Map.of("sex", "F", "cidade", "Campinas", "uf", "SP")),
        "evaluations", List.of(
            Map.of("id", "evaluation-a", "evaluation_date", "2026-11-01T10:00:00-03:00", "wound_area_cm2", 8.0),
            Map.of("id", "evaluation-b", "evaluation_date", "2026-11-15T10:00:00-03:00", "wound_area_cm2", 6.5)),
        "care_plans", List.of(
            Map.of("id", "careplan-a", "status", "completed", "created_at", "2026-11-01T11:00:00-03:00",
                "source_evaluation_id", "evaluation-0"),
            Map.of("id", "careplan-b", "status", "active", "created_at", "2026-11-15T11:00:00-03:00",
                "source_evaluation_id", "evaluation-b", "tasks", List.of("Reposicionar a cada 2 horas")))));
  }
}
