package br.org.redisus.heal.clinical;

import java.util.Locale;
import java.util.Map;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;

/**
 * Codes of the wound case contract. A standard coding is added only where the destination was
 * reviewed (see the contract table); everything else stays in an explicit Heal+ namespace instead
 * of being presented as LOINC, SNOMED CT or ICD-10.
 */
public final class WoundTerminology {

  private record Concept(String display, Coding standard) {}

  private static final Map<String, Concept> CLINICAL_ROLES = Map.of(
      "doctor", new Concept("Doctor", new Coding(ClinicalFhir.PRACTITIONER_ROLE, "doctor", "Doctor")),
      "nurse", new Concept("Nurse", new Coding(ClinicalFhir.PRACTITIONER_ROLE, "nurse", "Nurse")),
      "researcher",
          new Concept("Researcher", new Coding(ClinicalFhir.PRACTITIONER_ROLE, "researcher", "Researcher")),
      "clinician", new Concept("Clinician", null),
      "estomaterapeuta", new Concept("Stomatherapy specialist", null));

  private static final Map<String, String> WOUND_CLASSIFICATIONS = Map.of(
      "venous_ulcer", "Venous ulcer",
      "arterial_ulcer", "Arterial ulcer",
      "diabetic_foot", "Diabetic foot ulcer",
      "pressure_injury", "Pressure injury",
      "surgical_wound", "Surgical wound",
      "unspecified_wound", "Unspecified wound");

  private static final Map<String, Concept> CLINICAL_SCORES = Map.ofEntries(
      Map.entry("pain-score", new Concept(
          "Pain severity - 0-10 verbal numeric rating",
          new Coding(ClinicalFhir.LOINC, ClinicalFhir.LOINC_PAIN, "Pain severity - 0-10 verbal numeric rating"))),
      Map.entry("push-score", new Concept("PUSH score", null)),
      Map.entry("bwat-score", new Concept("BWAT score", null)),
      Map.entry("wound-health-score", new Concept("Heal+ wound health score", null)),
      Map.entry("ai-confidence", new Concept("AI confidence", null)),
      Map.entry("risk-level", new Concept("Heal+ risk level", null)),
      Map.entry("wound-area", new Concept(
          "Wound area", new Coding(ClinicalFhir.LOINC, ClinicalFhir.LOINC_WOUND_AREA, "Area of wound"))),
      Map.entry("granulation", new Concept("Wound bed granulation tissue percentage", null)),
      Map.entry("epithelialization", new Concept("Wound bed epithelial tissue percentage", null)),
      Map.entry("slough", new Concept("Wound bed slough percentage", null)),
      Map.entry("necrosis", new Concept("Wound bed necrotic tissue percentage", null)));

  private static final Map<String, String> ORGANIZATION_TYPES = Map.of(
      "health-unit", "Health unit", "care-team", "Care team", "ai-system", "AI clinical system");

  private static final Map<String, String> RISK_LEVELS = Map.of(
      "baixo", "Low risk", "moderado", "Moderate risk", "alto", "High risk", "critico", "Critical risk");

  private static final Map<String, Coding> PROVENANCE_AGENT_TYPES = Map.of(
      "author", new Coding(ClinicalFhir.PROVENANCE_PARTICIPANT_TYPE, "author", "Author"),
      "assembler", new Coding(ClinicalFhir.PROVENANCE_PARTICIPANT_TYPE, "assembler", "Assembler"),
      "performer", new Coding(ClinicalFhir.PROVENANCE_PARTICIPANT_TYPE, "performer", "Performer"),
      "verifier", new Coding(ClinicalFhir.PROVENANCE_PARTICIPANT_TYPE, "verifier", "Verifier"));

  private WoundTerminology() {}

  /** Local coding, preceded by the reviewed standard coding when there is one. */
  public static CodeableConcept concept(String namespace, String code, String text, Coding standard) {
    CodeableConcept concept = new CodeableConcept().setText(text);
    if (standard != null) {
      concept.addCoding(standard.copy());
    }
    concept.addCoding(new Coding(ClinicalFhir.codeSystem(namespace), code, text));
    return concept;
  }

  public static CodeableConcept local(String namespace, String code, String text) {
    return concept(namespace, code, text, null);
  }

  public static CodeableConcept practitionerRole(String role) {
    String code = normalize(role, "clinician");
    Concept known = CLINICAL_ROLES.get(code);
    String display = known != null ? known.display() : Values.titleCase(code);
    return concept("clinical-role", code, display, known == null ? null : known.standard());
  }

  public static CodeableConcept organizationType(String kind) {
    String code = normalize(kind, "organization");
    return local("organization-type", code, ORGANIZATION_TYPES.getOrDefault(code, Values.titleCase(code)));
  }

  public static CodeableConcept encounterType(String code) {
    String normalized = normalize(code, "wound-evaluation");
    String display = "wound-evaluation".equals(normalized) ? "Wound evaluation encounter" : Values.titleCase(normalized);
    return local("encounter-type", normalized, display);
  }

  public static CodeableConcept serviceType(String code) {
    String normalized = normalize(code, "wound-care-follow-up");
    String display = "wound-care-follow-up".equals(normalized) ? "Wound care follow-up" : Values.titleCase(normalized);
    return local("service-type", normalized, display);
  }

  public static CodeableConcept encounterReason(String code, String text) {
    return local("encounter-reason", normalize(code, "wound-assessment"),
        text == null || text.isBlank() ? "Clinical wound assessment" : text);
  }

  public static CodeableConcept provenanceAgentType(String code) {
    String normalized = normalize(code, "author");
    Coding standard = PROVENANCE_AGENT_TYPES.get(normalized);
    String display = standard != null ? standard.getDisplay() : Values.titleCase(normalized);
    return concept("provenance-agent-type", normalized, display, standard);
  }

  public static CodeableConcept clinicalScore(String code) {
    String normalized = normalize(code, "clinical-score");
    Concept known = CLINICAL_SCORES.get(normalized);
    String display = known != null ? known.display() : Values.titleCase(normalized);
    return concept("clinical-score", normalized, display, known == null ? null : known.standard());
  }

  public static CodeableConcept woundClassification(String code) {
    String normalized = normalize(code, "unspecified_wound");
    return local("wound-classification", normalized,
        WOUND_CLASSIFICATIONS.getOrDefault(normalized, Values.titleCase(normalized)));
  }

  public static CodeableConcept riskLevel(String code) {
    return local("risk-level", code, RISK_LEVELS.getOrDefault(code, Values.titleCase(code)));
  }

  public static boolean isKnownRiskLevel(String code) {
    return RISK_LEVELS.containsKey(code);
  }

  private static String normalize(String value, String fallback) {
    String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    return normalized.isEmpty() ? fallback : normalized;
  }
}
