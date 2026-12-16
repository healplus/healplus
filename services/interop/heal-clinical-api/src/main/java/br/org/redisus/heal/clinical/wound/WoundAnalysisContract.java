package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import br.org.redisus.heal.wound.ClinicalWoundAnalyzer.Analysis;
import br.org.redisus.heal.wound.ClinicalWoundAnalyzer.Tissue;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the {@code wound_analysis} resource the web app reads, with the same fields and values as
 * the Python API for the heuristic engine: this deployment has no learned model, so every result is
 * a {@code deterministic_fallback}, flagged for expert review, with no etiology.
 */
final class WoundAnalysisContract {

  static final String API_VERSION = "1.1.0";
  static final String CONTRACT_VERSION = "2026-04-07";
  static final String RESOURCE_TYPE = "wound_analysis";
  static final String ENGINE = "heal-clinical-wound-analyzer";
  static final String MODEL_VERSION = "fallback-clinical-v1";
  private static final String LEARNED_REASON = "learned_model_missing_or_inconclusive";

  private WoundAnalysisContract() {}

  /** Stable Portuguese text for the rejection codes of the analyzer. */
  static String rejectionText(String code) {
    return switch (code == null ? "" : code) {
      case ClinicalWoundAnalyzer.REJECT_NOT_WOUND ->
          "Input Inválido — A imagem fornecida não apresenta características compatíveis com ferida cutânea humana.";
      case ClinicalWoundAnalyzer.REJECT_NO_ROI ->
          "Não foi possível delimitar a região automaticamente. Marque a região manualmente ou refaça a foto.";
      case ClinicalWoundAnalyzer.REJECT_UNCLASSIFIED ->
          "Não foi possível classificar os tecidos. Revise a região marcada e a qualidade da foto.";
      case ClinicalWoundAnalyzer.REJECT_EMPTY_AREA -> "A região marcada ficou vazia. Revise a delimitação.";
      default -> "Input Inválido — imagem vazia ou malformada.";
    };
  }

  /**
   * @param analysisMs time spent in the analyzer
   * @param totalMs time spent decoding, analysing and encoding
   */
  static Map<String, Object> result(
      Analysis analysis,
      String analysisId,
      String patientId,
      String evaluationId,
      UploadedImage image,
      String imageSha256,
      List<Map<String, Object>> roiMetadataList,
      Map<String, Object> roiSummary,
      String generatedAt,
      double analysisMs,
      double totalMs) {
    double[] pcts = new double[4];
    for (int i = 0; i < analysis.tissues().size(); i++) {
      pcts[i] = analysis.tissues().get(i).percentage();
    }
    boolean valid = analysis.valid();
    String rejection = valid ? "" : rejectionText(analysis.rejection());
    String primaryName = valid ? analysis.primaryTissue().displayName() : "";

    Map<String, Object> tissuePercentages = new LinkedHashMap<>();
    tissuePercentages.put("granulation", round(pcts[Tissue.GRANULATION.ordinal()], 2));
    tissuePercentages.put("slough", round(pcts[Tissue.SLOUGH.ordinal()], 2));
    tissuePercentages.put("necrosis", round(pcts[Tissue.NECROSIS.ordinal()], 2));

    String risk = riskLevel(tissuePercentages);
    int followUpDays = followUpDays(risk);

    Map<String, Object> inference = new LinkedHashMap<>();
    inference.put("etiology", "UNSPECIFIED_WOUND");
    inference.put("etiology_label", "Unspecified Wound");
    inference.put("confidence", 0.0);
    inference.put("tissue_percentages", valid ? tissuePercentages : Map.of());
    inference.put("wound_area_cm2", 0.0);
    // 0.0 is a placeholder, not a measurement: the photo has no physical scale. Likewise the
    // confidence of the heuristic engine is not a probability. The status fields say so explicitly.
    inference.put("wound_area_status", "unavailable_no_scale");
    inference.put("confidence_status", "unavailable_no_learned_model");
    inference.put("fallback_used", true);
    inference.put("needs_expert_review", true);
    inference.put("confidence_level", "");
    inference.put("confidence_entropy", 0.0);
    inference.put("confidence_margin", 0.0);

    String summary;
    if (!valid) {
      summary = rejection;
    } else if (!analysis.primaryJustification().isEmpty()) {
      summary = analysis.primaryJustification();
    } else {
      summary = primaryName + " identified in headless integration analysis.";
    }
    List<String> recommendations = new ArrayList<>();
    if (valid) {
      for (var share : analysis.tissues()) {
        if (share.percentage() > 0 && !share.tissue().clinicalAction().isBlank()) {
          recommendations.add(share.tissue().clinicalAction().strip());
          break;
        }
      }
    }
    if (recommendations.isEmpty()) {
      recommendations.add("Validar clinicamente o resultado antes de tomada de decisao.");
    }
    Map<String, Object> interpretation = new LinkedHashMap<>();
    interpretation.put("summary", summary);
    interpretation.put("risk_level", risk);
    interpretation.put("priority", risk.equals("critico") ? "urgente" : risk);
    interpretation.put("follow_up_days", followUpDays);
    interpretation.put("requires_expert_review", true);
    interpretation.put("recommendations", recommendations);

    Map<String, Object> roi = valid ? analysis.roi() : (roiSummary.isEmpty() ? null : roiSummary);
    List<Map<String, Object>> rois = valid ? analysis.rois() : roiMetadataList;

    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("source", "integration_headless_analyzer");
    metadata.put("evaluation_date", generatedAt);
    metadata.put("wound_area_px", valid ? analysis.woundAreaPixels() : 0L);
    metadata.put("primary_tissue", primaryName.isEmpty() ? "Unspecified wound" : primaryName);
    metadata.put("is_valid_wound", valid);
    metadata.put("analysis_id", analysisId);
    // The uploaded file name is not kept: it often carries the patient's name.
    metadata.put("image_filename", "image" + image.extension());
    metadata.put("image_content_type", image.mimeType());
    metadata.put("image_sha256", imageSha256);
    metadata.put("image_width", image.width());
    metadata.put("image_height", image.height());
    metadata.put("roi_count", roiMetadataList.size());

    Map<String, Object> out = new LinkedHashMap<>();
    out.put("resource_type", RESOURCE_TYPE);
    out.put("api_version", API_VERSION);
    out.put("contract_version", CONTRACT_VERSION);
    out.put("analysis_id", analysisId);
    out.put("status", "completed");
    out.put("generated_at", generatedAt);
    out.put("model_version", MODEL_VERSION);
    Map<String, Object> subject = new LinkedHashMap<>();
    subject.put("patient_id", patientId);
    subject.put("evaluation_id", evaluationId);
    out.put("subject", subject);
    out.put("execution", execution(!roiMetadataList.isEmpty(), totalMs));
    out.put("safety", safety());
    out.put("is_valid_wound", valid);
    out.put("rejection_reason", rejection);
    out.put("processing_time_ms", analysisMs);
    out.put("wound_area_px", valid ? analysis.woundAreaPixels() : 0L);
    out.put("tissues", tissues(analysis));
    out.put("inference", inference);
    out.put("interpretation", interpretation);
    out.put("metadata", metadata);
    Map<String, Object> links = new LinkedHashMap<>();
    links.put("self", "/api/v1/wound-analyses/" + analysisId);
    links.put("capabilities", "/api/v1/wound-analyses/capabilities");
    out.put("links", links);

    out.put("analysis_type", "wound_assessment");
    out.put("patient_id", patientId == null ? "" : patientId);
    out.put("case_id", analysisId);
    out.put("evaluation_id", evaluationId == null ? "" : evaluationId);
    out.put("review", Map.of("status", "pending"));
    out.put("primary_tissue", primaryName);
    out.put("primary_justification", valid ? analysis.primaryJustification() : "");
    out.put("health_score", valid ? analysis.healthScore() : 0.0);
    out.put("border_analysis", valid ? border(analysis) : null);
    if (valid) {
      out.put("tissue_analysis_trace", analysis.tissueTrace());
      out.put("wound_segmentation", analysis.woundSegmentation());
    }
    if (roi != null) {
      out.put("roi", roi);
    }
    if (rois != null && !rois.isEmpty()) {
      out.put("rois", rois);
    }
    out.put("visuals", visuals(analysis, roiMetadataList.size(), !roiMetadataList.isEmpty()));
    return out;
  }

  private static Map<String, Object> border(Analysis analysis) {
    Map<String, Object> border = new LinkedHashMap<>();
    border.put("maceration", analysis.border().maceration());
    border.put("inflammation", analysis.border().inflammation());
    border.put("regular_borders", analysis.border().regularBorders());
    border.put("description", analysis.border().description());
    return border;
  }

  private static List<Map<String, Object>> tissues(Analysis analysis) {
    List<Map<String, Object>> list = new ArrayList<>();
    for (var share : analysis.tissues()) {
      Tissue t = share.tissue();
      Map<String, Object> tissue = new LinkedHashMap<>();
      tissue.put("name", t.displayName());
      tissue.put("name_en", t.nameEn());
      tissue.put("percentage", share.percentage());
      tissue.put("color_hex", t.colorHex());
      tissue.put("description", t.description());
      tissue.put("clinical_action", t.clinicalAction());
      list.add(tissue);
    }
    return list;
  }

  private static Map<String, Object> execution(boolean manualRoi, double elapsedMs) {
    Map<String, Object> components = new LinkedHashMap<>();
    components.put("wound_validation", "ready");
    components.put("roi", manualRoi ? "manual" : "automatic");
    components.put("tissue_segmentation", "ready");
    components.put("learned_classifier", "unavailable");
    Map<String, Object> status = new LinkedHashMap<>();
    status.put("wound_validation", component("ready", "required_component_ready"));
    status.put("roi", component("ready", manualRoi ? "manual_roi" : "automatic_roi"));
    status.put("tissue_segmentation", component("ready", "deterministic_segmentation_ready"));
    status.put("learned_classifier", component("unavailable", LEARNED_REASON));
    Map<String, Object> execution = new LinkedHashMap<>();
    execution.put("engine", ENGINE);
    execution.put("mode", "deterministic_fallback");
    execution.put("degraded", true);
    execution.put("processing_time_ms", round(Math.max(0.0, elapsedMs), 2));
    execution.put("components", components);
    execution.put("component_status", status);
    execution.put("fallback_reason_codes", List.of(LEARNED_REASON));
    execution.put("warnings", List.of(
        "O resultado exige revisão clínica e não substitui diagnóstico profissional.",
        "Modelo aprendido indisponível ou inconclusivo; heurísticas determinísticas foram utilizadas."));
    execution.put("engine_version", ClinicalWoundAnalyzer.VERSION);
    return execution;
  }

  private static Map<String, Object> component(String status, String reason) {
    Map<String, Object> component = new LinkedHashMap<>();
    component.put("status", status);
    component.put("reason_code", reason);
    return component;
  }

  private static Map<String, Object> safety() {
    Map<String, Object> safety = new LinkedHashMap<>();
    safety.put("intended_use", "Apoio à avaliação visual de feridas por profissional habilitado.");
    safety.put("decision_support_only", true);
    safety.put("clinician_review_required", true);
    safety.put("regulatory_status", "not_declared");
    safety.put("limitations", List.of(
        "A qualidade, iluminação, escala e enquadramento da imagem alteram o resultado.",
        "Percentuais sem escala física não representam área em cm².",
        "Etiologia e conduta não podem ser confirmadas apenas por fotografia."));
    return safety;
  }

  private static Map<String, Object> visuals(Analysis analysis, int regions, boolean manual) {
    String detectionLabel = "Região analisada";
    String detectionDescription = "Contorno e área considerada pelo motor clínico.";
    if (regions > 1) {
      detectionLabel = regions + " ROIs manuais confirmadas";
      detectionDescription = "ROIs manuais confirmadas e unidas como filtro principal da análise.";
    } else if (manual) {
      detectionLabel = "ROI manual confirmada";
      detectionDescription = "Delimitação manual aplicada como filtro principal da análise.";
    }
    boolean valid = analysis.valid();
    Map<String, Object> visuals = new LinkedHashMap<>();
    visuals.put("detection", valid ? visual(detectionLabel, detectionDescription, "image/jpeg", analysis.detectionJpeg()) : null);
    visuals.put("segmentation", valid ? visual("Mapa de tecidos",
        "Distribuição segmentada; azul-ardósia representa região interna incerta.", "image/png",
        analysis.segmentationPng()) : null);
    visuals.put("combined", valid ? visual("Visualização combinada",
        "Imagem original combinada com a leitura do motor clínico.", "image/jpeg", analysis.combinedJpeg()) : null);
    visuals.put("attention", null);
    return visuals;
  }

  private static Map<String, Object> visual(String label, String description, String mime, byte[] bytes) {
    Map<String, Object> visual = new LinkedHashMap<>();
    visual.put("label", label);
    visual.put("description", description);
    visual.put("mime_type", mime);
    visual.put("data_url", "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes));
    return visual;
  }

  /** {@code derive_risk_level} for a result without area, depth, pain or etiology. */
  static String riskLevel(Map<String, Object> tissuePercentages) {
    double necrosis = (double) tissuePercentages.get("necrosis");
    double slough = (double) tissuePercentages.get("slough");
    int score = 0;
    if (necrosis >= 20) {
      score += 3;
    } else if (necrosis >= 10) {
      score += 2;
    } else if (necrosis > 0) {
      score += 1;
    }
    if (slough >= 40) {
      score += 1;
    }
    score += 2; // confidence 0 is below 0.55
    score += 1; // heuristic fallback
    if (score >= 8) {
      return "critico";
    }
    if (score >= 5) {
      return "alto";
    }
    return score >= 3 ? "moderado" : "baixo";
  }

  static int followUpDays(String risk) {
    return switch (risk) {
      case "critico" -> 1;
      case "alto" -> 3;
      case "baixo" -> 14;
      default -> 7;
    };
  }

  static double round(double value, int digits) {
    return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
  }

  /** Runtime description for API consumers. */
  static Map<String, Object> capabilities(boolean analyzerAvailable) {
    String state = analyzerAvailable ? "ready" : "unavailable";
    Map<String, Object> runtime = new LinkedHashMap<>();
    runtime.put("status", state);
    runtime.put("canonical_engine", ENGINE);
    runtime.put("generative_fallback_allowed", false);
    Map<String, Object> components = new LinkedHashMap<>();
    components.put("canonical_analyzer", component(state, analyzerAvailable ? "configured" : "not_configured"));
    components.put("torch", component("unavailable", "optional_dependency_missing"));
    components.put("transformers", component("unavailable", "optional_dependency_missing"));
    runtime.put("components", components);

    Map<String, Object> inputs = new LinkedHashMap<>();
    inputs.put("content_type", "multipart/form-data");
    inputs.put("image_field", "image");
    inputs.put("image_formats", List.of("image/jpeg", "image/png", "image/webp"));
    inputs.put("optional_fields", List.of("patient_id", "evaluation_id", "roi_payload"));
    inputs.put("roi_tools", List.of("polygon", "freehand", "circle"));
    inputs.put("multiple_rois", true);
    Map<String, Object> outputs = new LinkedHashMap<>();
    outputs.put("tissue_taxonomy", List.of("granulation", "slough", "necrosis", "epithelial"));
    outputs.put("visuals", List.of("detection", "segmentation", "combined", "attention"));
    outputs.put("retrievable", true);
    outputs.put("idempotency_key_supported", true);
    Map<String, Object> clinical = new LinkedHashMap<>();
    clinical.put("classification", "clinical_decision_support_research");
    clinical.put("clinician_review_required", true);
    clinical.put("limitations_disclosed_per_result", true);

    Map<String, Object> out = new LinkedHashMap<>();
    out.put("service", "HEAL+ Wound Analysis API");
    out.put("resource", RESOURCE_TYPE);
    out.put("api_version", API_VERSION);
    out.put("contract_version", CONTRACT_VERSION);
    out.put("runtime", runtime);
    out.put("inputs", inputs);
    out.put("outputs", outputs);
    out.put("clinical_use", clinical);
    out.put("evidence_basis", List.of(
        Map.of("title", "Wound tissue classification using color and texture features",
            "url", "https://pmc.ncbi.nlm.nih.gov/articles/PMC4121018/", "scope", "methodological_reference"),
        Map.of("title", "AI-assisted wound tissue color calibration study",
            "url", "https://pmc.ncbi.nlm.nih.gov/articles/PMC9858639/", "scope", "methodological_reference")));
    return out;
  }
}
