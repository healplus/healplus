package br.org.redisus.heal.clinical;

import br.org.redisus.heal.fhir.core.HealFhir;

/**
 * Canonical URLs of the wound case contract. Profiles keep the {@code redisus-*} names already used
 * by consumers of the Python export, so only the IG that defines them is new.
 */
public final class ClinicalFhir {

  /**
   * Version of the wound case contract. Changes from {@code 2026-08-03} are listed in
   * docs/architecture/fhir-r4-interoperability.md.
   */
  public static final String CONTRACT_VERSION = "2026-12-09";

  public static final String BASE = HealFhir.CANONICAL_BASE;
  public static final String CODE_SYSTEM = BASE + "/CodeSystem";
  public static final String NAMING_SYSTEM = BASE + "/NamingSystem";
  public static final String STRUCTURE_DEFINITION = BASE + "/StructureDefinition";

  public static final String LOINC = "http://loinc.org";
  public static final String UCUM = "http://unitsofmeasure.org";
  public static final String PRACTITIONER_ROLE = "http://terminology.hl7.org/CodeSystem/practitioner-role";
  public static final String PROVENANCE_PARTICIPANT_TYPE =
      "http://terminology.hl7.org/CodeSystem/provenance-participant-type";
  public static final String ACT_CODE = "http://terminology.hl7.org/CodeSystem/v3-ActCode";
  public static final String CPF = "https://saude.gov.br/fhir/r4/NamingSystem/cpf";
  public static final String CNS = "https://saude.gov.br/fhir/r4/NamingSystem/cns";

  public static final String PROFILE_PATIENT = STRUCTURE_DEFINITION + "/redisus-patient";
  public static final String PROFILE_PRACTITIONER = STRUCTURE_DEFINITION + "/redisus-practitioner";
  public static final String PROFILE_ORGANIZATION = STRUCTURE_DEFINITION + "/redisus-organization";
  public static final String PROFILE_PRACTITIONER_ROLE = STRUCTURE_DEFINITION + "/redisus-practitioner-role";
  public static final String PROFILE_ENCOUNTER = STRUCTURE_DEFINITION + "/redisus-encounter";
  public static final String PROFILE_MEDIA = STRUCTURE_DEFINITION + "/redisus-wound-media";
  public static final String PROFILE_OBSERVATION = STRUCTURE_DEFINITION + "/redisus-wound-observation";
  public static final String PROFILE_CONDITION = STRUCTURE_DEFINITION + "/redisus-wound-condition";
  public static final String PROFILE_DIAGNOSTIC_REPORT = STRUCTURE_DEFINITION + "/redisus-wound-diagnostic-report";
  public static final String PROFILE_CARE_PLAN = STRUCTURE_DEFINITION + "/redisus-wound-care-plan";
  public static final String PROFILE_PROVENANCE = STRUCTURE_DEFINITION + "/redisus-provenance";
  public static final String PROFILE_CASE_BUNDLE = STRUCTURE_DEFINITION + "/redisus-wound-case-bundle";

  public static final String EXTENSION_AI_CONFIDENCE = STRUCTURE_DEFINITION + "/ai-confidence";
  public static final String EXTENSION_ORGANIZATION_SCOPE = STRUCTURE_DEFINITION + "/organization-scope";

  public static final String LOINC_WOUND_PANEL = "39135-9";
  public static final String LOINC_WOUND_AREA = "89260-4";
  public static final String LOINC_WOUND_DEPTH = "39127-6";
  public static final String LOINC_PAIN = "72514-3";

  public static String codeSystem(String namespace) {
    return CODE_SYSTEM + "/" + namespace;
  }

  public static String namingSystem(String namespace) {
    return NAMING_SYSTEM + "/" + namespace;
  }

  private ClinicalFhir() {}
}
