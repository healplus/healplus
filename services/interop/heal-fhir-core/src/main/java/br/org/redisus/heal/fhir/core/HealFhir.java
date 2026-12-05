package br.org.redisus.heal.fhir.core;

/** Canonical identifiers shared by the gateway, the JPA server extensions and internal jobs. */
public final class HealFhir {

  public static final String CANONICAL_BASE = "https://heal.redisus.org.br/fhir";

  public static final String TASK_CODE_SYSTEM = CANONICAL_BASE + "/CodeSystem/heal-task-code";
  public static final String TASK_CODE_IMAGE_ANALYSIS = "heal-wound-image-analysis";
  public static final String TASK_INPUT_WOUND_IMAGE = "wound-image";
  public static final String TASK_OUTPUT_REPORT = "analysis-report";
  public static final String TASK_OUTPUT_MASK = "segmentation-mask";

  public static final String RESULT_ORIGIN_SYSTEM = CANONICAL_BASE + "/CodeSystem/heal-result-origin";
  public static final String ORIGIN_ML = "ml";
  public static final String ORIGIN_CLINICIAN = "clinician";
  public static final String ORIGIN_EXTERNAL_EHR = "external-ehr";

  public static final String REVIEW_STATUS_SYSTEM = CANONICAL_BASE + "/CodeSystem/heal-review-status";
  public static final String REVIEW_PENDING = "pending";
  public static final String REVIEW_APPROVED = "approved";
  public static final String REVIEW_CORRECTED = "corrected";
  public static final String REVIEW_REJECTED = "rejected";

  public static final String SHA256_EXTENSION = CANONICAL_BASE + "/StructureDefinition/heal-sha256";
  public static final String PROFILE_STORED_IMAGE = CANONICAL_BASE + "/StructureDefinition/heal-stored-image";
  public static final String PROFILE_IMAGE_ANALYSIS_TASK =
      CANONICAL_BASE + "/StructureDefinition/heal-image-analysis-task";

  /** Classpath location of the NPM package produced by the build. */
  public static final String IG_PACKAGE_CLASSPATH = "heal-ig/heal-plus-ig.tgz";

  /** Propagated through the gateway, the FHIR server, the outbox and the bus. */
  public static final String CORRELATION_HEADER = "X-Correlation-ID";

  private HealFhir() {}
}
