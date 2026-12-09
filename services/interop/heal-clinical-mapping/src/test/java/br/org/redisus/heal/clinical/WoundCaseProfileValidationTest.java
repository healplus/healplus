package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.fhir.core.HealFhir;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.NpmPackageValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Validates mapped bundles with the same chain the gateway and the JPA server use, so a profile
 * declared by the mapper but missing from (or contradicted by) the Heal+ IG fails here first.
 */
class WoundCaseProfileValidationTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private static FhirValidator validator;

  @BeforeAll
  static void loadIg() throws Exception {
    NpmPackageValidationSupport packages = new NpmPackageValidationSupport(FHIR);
    packages.loadPackageFromClasspath("classpath:" + HealFhir.IG_PACKAGE_CLASSPATH);
    ValidationSupportChain chain = new ValidationSupportChain(
        packages,
        new DefaultProfileValidationSupport(FHIR),
        new CommonCodeSystemsTerminologyService(FHIR),
        new InMemoryTerminologyServerValidationSupport(FHIR),
        new SnapshotGeneratingValidationSupport(FHIR));
    FhirInstanceValidator module = new FhirInstanceValidator(chain);
    module.setAnyExtensionsAllowed(true);
    validator = FHIR.newValidator().registerValidatorModule(module);
  }

  @Test
  void reviewedCaseConformsToTheIg() {
    Bundle bundle = new WoundCaseMapper(Fixtures.CLOCK)
        .map(Fixtures.input(Fixtures.venousUlcerCase()), Bundle.BundleType.TRANSACTION);

    assertThat(errors(bundle)).isEmpty();
  }

  @Test
  void minimalClinicianRecordConformsToTheIg() {
    Map<String, Object> data = Map.of(
        "patient", Map.of("id", "patient-sintetico-02"),
        "evaluation", Map.of("id", "evaluation-sintetica-02", "case_id", "lesion-sintetica-02",
            "evaluation_date", "2026-11-30", "wound_type", "pressure_injury"));

    Bundle bundle = new WoundCaseMapper(Fixtures.CLOCK).map(Fixtures.input(data), Bundle.BundleType.COLLECTION);

    assertThat(errors(bundle)).isEmpty();
  }

  @Test
  void igProfilesAreEnforced() {
    Bundle bundle = new WoundCaseMapper(Fixtures.CLOCK)
        .map(Fixtures.input(Fixtures.venousUlcerCase()), Bundle.BundleType.COLLECTION);
    Observation observation = WoundCaseMapperTest.only(bundle, Observation.class);
    observation.setSubject(null);
    observation.getCode().getCodingFirstRep().setCode(ClinicalFhir.LOINC_WOUND_AREA);

    assertThat(errors(bundle))
        .anyMatch(error -> error.contains("Observation.subject") && error.contains("redisus-wound-observation"))
        .anyMatch(error -> error.contains(".code") && error.contains(ClinicalFhir.LOINC_WOUND_PANEL));
  }

  private static List<String> errors(Bundle bundle) {
    ValidationResult result = validator.validateWithResult(bundle);
    return result.getMessages().stream()
        .filter(m -> m.getSeverity() == ResultSeverityEnum.ERROR || m.getSeverity() == ResultSeverityEnum.FATAL)
        .map(WoundCaseProfileValidationTest::describe)
        .toList();
  }

  private static String describe(SingleValidationMessage message) {
    return message.getLocationString() + " " + message.getMessage();
  }
}
