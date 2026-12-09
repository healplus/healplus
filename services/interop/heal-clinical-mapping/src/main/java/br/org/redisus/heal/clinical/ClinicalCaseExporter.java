package br.org.redisus.heal.clinical;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;

/**
 * Turns a lesion timeline of the clinical core ({@code lesion}, {@code patient},
 * {@code evaluations}, {@code care_plans}) into the wound case bundle of one evaluation.
 *
 * <p>Port of {@code src/interoperability/fhir_r4/case_export.py}.
 */
public final class ClinicalCaseExporter {

  /** Bundle plus the identifiers the caller needs to file or audit the export. */
  public record CaseExport(
      String caseId,
      String patientId,
      String evaluationId,
      String carePlanId,
      Bundle.BundleType bundleType,
      int resourceCount,
      Bundle bundle) {}

  private final WoundCaseMapper mapper;
  private final WoundBundleContract contract;

  public ClinicalCaseExporter(WoundCaseMapper mapper, WoundBundleContract contract) {
    this.mapper = mapper;
    this.contract = contract;
  }

  /**
   * @param evaluationId evaluation to export; the most recent one when {@code null}
   * @throws MappingException when there is no evaluation, the requested one is not in the case, or
   *     the result breaks the contract
   */
  public CaseExport export(Payload timeline, String evaluationId, Bundle.BundleType bundleType) {
    Payload lesion = timeline.child("lesion");
    Payload patient = timeline.child("patient");
    List<Payload> evaluations = payloads(timeline.list("evaluations"));
    List<Payload> carePlans = payloads(timeline.list("care_plans"));

    Payload evaluation = selectEvaluation(evaluations, evaluationId);
    Payload carePlan = selectCarePlan(carePlans, evaluation.text("id"));
    Payload evaluationData = evaluationPayload(evaluation, lesion);
    ClinicalCaseInput input = new ClinicalCaseInput(
        patientPayload(patient),
        evaluationData,
        evaluation.child("inference_result"),
        carePlan,
        practitionerPayload(evaluation, lesion),
        encounterPayload(evaluation, lesion),
        List.of());
    Bundle bundle = mapper.map(input, bundleType);
    contract.require(bundle);
    return new CaseExport(
        lesion.text("id"),
        input.patient().text("id"),
        evaluationData.text("id"),
        carePlan.isEmpty() ? null : carePlan.text("id"),
        bundleType,
        bundle.getEntry().size(),
        bundle);
  }

  static Payload selectEvaluation(List<Payload> evaluations, String evaluationId) {
    if (evaluations.isEmpty()) {
      throw new MappingException("evaluation_missing", "A exportação FHIR exige ao menos uma avaliação.");
    }
    if (evaluationId != null && !evaluationId.isBlank()) {
      return evaluations.stream()
          .filter(item -> evaluationId.equals(item.text("id")))
          .findFirst()
          .orElseThrow(() -> new MappingException(
              "evaluation_not_in_case", "A avaliação informada não pertence a este caso."));
    }
    return evaluations.stream()
        .max(Comparator.comparing((Payload item) -> orEmpty(item.text("evaluation_date")))
            .thenComparing(item -> orEmpty(item.text("created_at")))
            .thenComparing(item -> orEmpty(item.text("id"))))
        .orElseThrow();
  }

  static Payload selectCarePlan(List<Payload> carePlans, String evaluationId) {
    if (carePlans.isEmpty()) {
      return Payload.empty();
    }
    Comparator<Payload> newest = Comparator.comparing((Payload item) -> orEmpty(item.text("created_at")))
        .thenComparingInt(item -> {
          Double version = Values.number(item.get("version"));
          return version == null ? 0 : version.intValue();
        });
    if (evaluationId != null) {
      List<Payload> matching = carePlans.stream()
          .filter(plan -> evaluationId.equals(plan.text("source_evaluation_id")))
          .toList();
      if (!matching.isEmpty()) {
        return matching.stream().max(newest).orElseThrow();
      }
    }
    List<Payload> active = carePlans.stream()
        .filter(plan -> "active".equals(orEmpty(plan.text("status")).toLowerCase(Locale.ROOT)))
        .toList();
    return (active.isEmpty() ? carePlans : active).stream().max(newest).orElseThrow();
  }

  private static Payload patientPayload(Payload patient) {
    Payload metadata = patient.metadata();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("id", patient.get("id"));
    payload.put("name", patient.get("name"));
    payload.put("birth_date", Values.firstNonEmpty(patient.get("birth_date"), metadata.get("birth_date")));
    payload.put("gender", Values.firstNonEmpty(patient.get("gender"), metadata.get("gender"), metadata.get("sex")));
    payload.put("cpf", Values.firstNonEmpty(patient.get("cpf"), metadata.get("cpf")));
    payload.put("cns", Values.firstNonEmpty(patient.get("cns"), metadata.get("cns")));
    payload.put("phone", Values.firstNonEmpty(patient.get("phone"), metadata.get("phone"), metadata.get("telefone")));
    payload.put("email", Values.firstNonEmpty(patient.get("email"), metadata.get("email")));
    payload.put("address", address(patient, metadata));
    return compact(payload);
  }

  private static Object address(Payload patient, Payload metadata) {
    if (patient.isMap("address")) {
      return patient.get("address");
    }
    if (metadata.isMap("address")) {
      return metadata.get("address");
    }
    Map<String, Object> address = new LinkedHashMap<>();
    address.put("line", Values.firstNonEmpty(metadata.get("address_line"), metadata.get("logradouro")));
    address.put("city", Values.firstNonEmpty(metadata.get("city"), metadata.get("cidade")));
    address.put("state", Values.firstNonEmpty(metadata.get("state"), metadata.get("uf")));
    address.put("postalCode", Values.firstNonEmpty(metadata.get("postal_code"), metadata.get("cep")));
    Payload compacted = compact(address);
    if (compacted.isEmpty()) {
      return null;
    }
    return compacted.with("country", Values.firstNonEmpty(metadata.get("country"), metadata.get("pais"), "BR")).asMap();
  }

  private static Payload evaluationPayload(Payload evaluation, Payload lesion) {
    Payload payload = evaluation;
    if (payload.text("case_id") == null) {
      payload = payload.with("case_id", lesion.get("id"));
    }
    if (payload.text("wound_type") == null) {
      payload = payload.with("wound_type", lesion.get("wound_type"));
    }
    if (payload.text("wound_location") == null) {
      payload = payload.with("wound_location", lesion.get("location"));
    }
    return payload;
  }

  private static Payload practitionerPayload(Payload evaluation, Payload lesion) {
    Payload evaluationMeta = evaluation.metadata();
    Payload lesionMeta = lesion.metadata();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("id", Values.firstNonEmpty(evaluation.get("professional_id"), evaluationMeta.get("professional_id"),
        evaluationMeta.get("practitioner_id"), lesion.get("assigned_to_uid"), lesion.get("claimed_by_uid"),
        lesion.get("handoff_to_uid")));
    payload.put("name", Values.firstNonEmpty(evaluation.get("professional_name"),
        evaluationMeta.get("professional_name"), lesion.get("assigned_to_name"), lesion.get("claimed_by_name"),
        lesion.get("handoff_to_name")));
    payload.put("role", Values.firstNonEmpty(evaluation.get("professional_role"),
        evaluationMeta.get("professional_role"), lesion.get("assigned_to_role"), lesion.get("claimed_by_role"),
        lesion.get("handoff_to_role")));
    putScope(payload, lesion, lesionMeta);
    return compact(payload);
  }

  private static Payload encounterPayload(Payload evaluation, Payload lesion) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("id", evaluation.get("encounter_id"));
    payload.put("case_id", Values.firstNonEmpty(lesion.get("id"), evaluation.get("case_id")));
    payload.put("evaluation_id", evaluation.get("id"));
    payload.put("status", Values.firstNonEmpty(evaluation.get("encounter_status"), "finished"));
    payload.put("class_code", Values.firstNonEmpty(evaluation.get("encounter_class"), "AMB"));
    payload.put("reason_text", Values.firstNonEmpty(evaluation.get("clinical_description"), lesion.get("title"),
        evaluation.get("wound_type"), lesion.get("wound_type")));
    payload.put("period_start", Values.firstNonEmpty(evaluation.get("evaluation_date"), evaluation.get("created_at")));
    payload.put("period_end", Values.firstNonEmpty(evaluation.get("updated_at"), evaluation.get("evaluation_date")));
    payload.put("wound_type", Values.firstNonEmpty(evaluation.get("wound_type"), lesion.get("wound_type")));
    payload.put("wound_location", Values.firstNonEmpty(evaluation.get("wound_location"), lesion.get("location")));
    putScope(payload, lesion, lesion.metadata());
    return compact(payload);
  }

  private static void putScope(Map<String, Object> payload, Payload lesion, Payload lesionMeta) {
    payload.put("unit_id", Values.firstNonEmpty(lesion.get("unit_id"), lesionMeta.get("unit_id"), lesionMeta.get("unit")));
    payload.put("unit_name", Values.firstNonEmpty(lesion.get("unit_name"), lesionMeta.get("unit_name"),
        lesionMeta.get("unit")));
    payload.put("team_id", Values.firstNonEmpty(lesion.get("team_id"), lesionMeta.get("team_id"), lesionMeta.get("team")));
    payload.put("team_name", Values.firstNonEmpty(lesion.get("team_name"), lesionMeta.get("team_name"),
        lesionMeta.get("team")));
  }

  private static Payload compact(Map<String, Object> values) {
    values.values().removeIf(value -> Values.firstNonEmpty(value) == null);
    return Payload.of(values);
  }

  private static List<Payload> payloads(List<?> values) {
    List<Payload> result = new ArrayList<>();
    for (Object value : values) {
      Payload payload = Payload.of(value);
      if (!payload.isEmpty()) {
        result.add(payload);
      }
    }
    return result;
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }
}
