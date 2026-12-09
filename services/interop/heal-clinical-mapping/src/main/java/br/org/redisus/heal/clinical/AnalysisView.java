package br.org.redisus.heal.clinical;

import br.org.redisus.heal.fhir.core.HealFhir;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Normalized view of an analysis result. The analyzer has produced several shapes over time
 * (flat, {@code inference}/{@code interpretation} blocks, {@code etiology}/{@code segmentation}
 * blocks); this class reads all of them and nothing else does.
 */
final class AnalysisView {

  /** Professional review recorded for the automated output. */
  record Review(String status, String reviewerId, String reviewerRole, String reviewerName) {

    boolean reviewed() {
      return accepted() || rejected();
    }

    boolean accepted() {
      return HealFhir.REVIEW_APPROVED.equals(status) || HealFhir.REVIEW_CORRECTED.equals(status);
    }

    boolean rejected() {
      return HealFhir.REVIEW_REJECTED.equals(status);
    }
  }

  private static final Set<String> REVIEW_STATUSES = Set.of(
      HealFhir.REVIEW_PENDING, HealFhir.REVIEW_APPROVED, HealFhir.REVIEW_CORRECTED, HealFhir.REVIEW_REJECTED);

  private static final Map<String, String> RISK_ALIASES = Map.of(
      "low", "baixo", "baixo", "baixo",
      "medium", "moderado", "moderate", "moderado", "moderado", "moderado",
      "high", "alto", "alto", "alto",
      "critical", "critico", "critico", "critico");

  final boolean present;
  final Payload inference;
  final Payload interpretation;
  final Review review;

  AnalysisView(Payload result) {
    this.present = !result.isEmpty();
    this.inference = flattenInference(result);
    this.interpretation = interpretation(result);
    this.review = review(result);
  }

  /** Workflow risk level ({@code baixo|moderado|alto|critico}), or {@code null} when unknown. */
  String riskLevel(Payload result) {
    String raw = Values.firstText(interpretation.get("risk_level"), result.get("risk_level"));
    return raw == null ? null : RISK_ALIASES.get(Values.slugify(raw));
  }

  String summary(Payload result) {
    return Values.firstText(interpretation.get("summary"), result.get("diagnosis_summary"));
  }

  List<?> recommendations() {
    return interpretation.list("recommendations");
  }

  private static Payload flattenInference(Payload result) {
    if (result.isEmpty()) {
      return Payload.empty();
    }
    Map<String, Object> flat = new LinkedHashMap<>(
        result.isMap("inference") ? result.child("inference").asMap() : result.asMap());
    Payload etiology = result.child("etiology");
    if (!etiology.isEmpty()) {
      flat.putIfAbsent("etiology", etiology.get("primary"));
      flat.putIfAbsent("confidence", etiology.get("confidence"));
    }
    Payload segmentation = result.child("segmentation");
    if (!segmentation.isEmpty()) {
      flat.putIfAbsent("tissue_percentages", segmentation.get("tissue_percentages"));
      flat.putIfAbsent("wound_area_cm2", segmentation.get("wound_area_cm2"));
    }
    if (flat.containsKey("area_cm2")) {
      flat.putIfAbsent("wound_area_cm2", flat.get("area_cm2"));
    }
    if (flat.containsKey("healthScore")) {
      flat.putIfAbsent("health_score", flat.get("healthScore"));
    }
    flat.values().removeIf(value -> value == null);
    return Payload.of(flat);
  }

  private static Payload interpretation(Payload result) {
    if (result.isMap("interpretation")) {
      return result.child("interpretation");
    }
    Map<String, Object> derived = new LinkedHashMap<>();
    derived.put("summary", Values.firstNonEmpty(result.get("diagnosis_summary"), result.get("summary")));
    derived.put("risk_level", result.get("risk_level"));
    derived.put("recommendations", result.get("recommendations"));
    derived.values().removeIf(value -> value == null);
    return Payload.of(derived);
  }

  private static Review review(Payload result) {
    Payload review = result.isMap("review") ? result.child("review") : result.child("payload").child("review");
    String status = review.text("status");
    String normalized = status == null ? HealFhir.REVIEW_PENDING : status.toLowerCase(Locale.ROOT);
    if (!REVIEW_STATUSES.contains(normalized)) {
      throw new MappingException("review_status_unknown", "Status de revisão profissional não reconhecido.");
    }
    return new Review(
        normalized, review.text("reviewer_id"), review.text("reviewer_role"), review.text("reviewer_name"));
  }
}
