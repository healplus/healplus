package br.org.redisus.heal.fhir.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import java.nio.charset.StandardCharsets;
import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Annotation;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Narrative;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;

class PseudonymizerTest {

  private static final FhirContext CTX = FhirContext.forR4Cached();
  private static final byte[] KEY = "test-only-pseudonymization-key-0123456789".getBytes(StandardCharsets.UTF_8);

  private final Pseudonymizer pseudonymizer = new Pseudonymizer(CTX, KEY);

  @Test
  void removesDirectIdentifiersAndKeepsStablePseudonyms() {
    Patient patient = new Patient();
    patient.setId("patient-1");
    patient.addName().setFamily("Silva").addGiven("Maria");
    patient.addTelecom().setValue("+55 11 99999-0000");
    patient.addIdentifier().setSystem("https://saude.gov.br/fhir/sid/cpf").setValue("12345678909");
    patient.addAddress(new Address().addLine("Rua A, 10").setCity("São Paulo").setState("SP").setCountry("BR"));
    patient.setBirthDateElement(new DateType("1950-07-14"));
    patient.setGender(AdministrativeGender.FEMALE);
    patient.setText(new Narrative().setStatus(Narrative.NarrativeStatus.GENERATED));

    String json = CTX.newJsonParser().encodeResourceToString(pseudonymizer.pseudonymize(patient));

    assertThat(json)
        .doesNotContain("Silva", "Maria", "99999", "12345678909", "Rua A", "São Paulo", "patient-1", "1950-07-14", "\"text\"")
        .contains("\"birthDate\":\"1950\"", "\"state\":\"SP\"", "\"gender\":\"female\"")
        .contains(pseudonymizer.pseudonym("Patient", "patient-1"));
    assertThat(patient.getNameFirstRep().getFamily()).as("input must stay untouched").isEqualTo("Silva");
  }

  @Test
  void referencesFollowThePseudonymizedIds() {
    Observation observation = new Observation();
    observation.setId("obs-1");
    observation.setSubject(new Reference("Patient/patient-1").setDisplay("Maria Silva"));
    observation.setValue(new StringType("paciente relata dor intensa"));
    observation.addNote(new Annotation().setText("observação livre"));
    observation.setEncounter(new Reference("https://outro-sistema.example/Encounter/9"));

    Observation result = (Observation) pseudonymizer.pseudonymize(observation);

    assertThat(result.getSubject().getReference()).isEqualTo("Patient/" + pseudonymizer.pseudonym("Patient", "patient-1"));
    assertThat(result.getSubject().getDisplay()).isNull();
    assertThat(result.getEncounter().getReference()).isNull();
    String json = CTX.newJsonParser().encodeResourceToString(result);
    assertThat(json).doesNotContain("dor intensa", "observação livre", "Maria", "outro-sistema");
  }

  @Test
  void dropsImageLocationsAndFreeTextConclusions() {
    Media media = new Media();
    media.setId("media-1");
    media.getContent().setContentType("image/jpeg").setUrl("urn:heal:object:images:abc").setData(new byte[] {1, 2});
    media.addExtension(HealFhir.SHA256_EXTENSION, new StringType("a".repeat(64)));
    DiagnosticReport report = new DiagnosticReport();
    report.setConclusion("Lesão com sinais de infecção");
    report.addPresentedForm().setData(new byte[] {3});

    String mediaJson = CTX.newJsonParser().encodeResourceToString(pseudonymizer.pseudonymize(media));
    String reportJson = CTX.newJsonParser().encodeResourceToString(pseudonymizer.pseudonymize(report));

    assertThat(mediaJson).doesNotContain("urn:heal", "heal-sha256", "\"data\"").contains("image/jpeg");
    assertThat(reportJson).doesNotContain("infecção", "presentedForm");
  }

  @Test
  void pseudonymsDependOnTheKey() {
    Pseudonymizer other = new Pseudonymizer(CTX, "another-key-for-tests-0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    assertThat(other.pseudonym("Patient", "1")).isNotEqualTo(pseudonymizer.pseudonym("Patient", "1"));
    assertThat(pseudonymizer.pseudonym("Patient", "1")).hasSize(64).matches("[0-9a-f]+");
  }

  @Test
  void rejectsWeakKeys() {
    assertThatThrownBy(() -> new Pseudonymizer(CTX, new byte[16])).isInstanceOf(IllegalArgumentException.class);
  }

}
