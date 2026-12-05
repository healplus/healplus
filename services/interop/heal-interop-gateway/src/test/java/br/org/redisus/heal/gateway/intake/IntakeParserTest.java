package br.org.redisus.heal.gateway.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.gateway.fhir.FhirProblem;
import java.util.stream.IntStream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.Test;

/** Port of the FastAPI intake contract tests to the gateway parser. */
class IntakeParserTest {

  private final IntakeParser parser = new IntakeParser(8);

  @Test
  void acceptsSingleMediaWithPatientAndEncounter() {
    Media media = media("img-1", "Patient/p1");
    media.setEncounter(new Reference("Encounter/e1"));

    IntakeBatch batch = parser.parse(media);

    assertThat(batch.patientId()).isEqualTo("p1");
    assertThat(batch.encounterId()).contains("e1");
    assertThat(batch.images()).singleElement().satisfies(image -> assertThat(image.content()).hasSize(4));
  }

  @Test
  void resolvesFullUrlAliasesInsideCollectionBundles() {
    Bundle bundle = new Bundle().setType(Bundle.BundleType.COLLECTION);
    bundle.addEntry().setFullUrl("urn:uuid:patient").setResource(new Patient().setId("p1"));
    bundle.addEntry().setFullUrl("urn:uuid:image").setResource(media("img-1", "urn:uuid:patient"));

    assertThat(parser.parse(bundle).patientId()).isEqualTo("p1");
  }

  @Test
  void acceptsRequestedTaskWithContainedImages() {
    Task task = new Task().setStatus(Task.TaskStatus.REQUESTED).setIntent(Task.TaskIntent.ORDER);
    task.setFor(new Reference("Patient/p1")).setEncounter(new Reference("Encounter/e1"));
    Media media = media("img-1", null);
    task.addContained(media);
    task.addInput().setValue(new Reference("#img-1"));

    IntakeBatch batch = parser.parse(task);

    assertThat(batch.patientId()).isEqualTo("p1");
    assertThat(batch.encounterId()).contains("e1");
  }

  @Test
  void rejectsInlineEncounter() {
    Bundle bundle = new Bundle().setType(Bundle.BundleType.COLLECTION);
    bundle.addEntry().setResource(new Encounter().setId("e1"));
    bundle.addEntry().setResource(media("img-1", "Patient/p1"));

    assertThatThrownBy(() -> parser.parse(bundle)).isInstanceOf(FhirProblem.class)
        .extracting(e -> ((FhirProblem) e).status()).isEqualTo(422);
  }

  @Test
  void rejectsNonJpegAndRemoteImages() {
    Media png = media("img-1", "Patient/p1");
    png.getContent().setContentType("image/png");
    Media remote = media("img-2", "Patient/p1");
    remote.getContent().setUrl("https://example.org/a.jpg");

    assertThatThrownBy(() -> parser.parse(png)).extracting(e -> ((FhirProblem) e).status()).isEqualTo(415);
    assertThatThrownBy(() -> parser.parse(remote)).extracting(e -> ((FhirProblem) e).status()).isEqualTo(415);
  }

  @Test
  void rejectsCaptureTimeWithoutTimezone() {
    Media media = media("img-1", "Patient/p1");
    media.setCreated(new DateTimeType("2026-03-01T10:00:00"));

    assertThatThrownBy(() -> parser.parse(media)).extracting(e -> ((FhirProblem) e).status()).isEqualTo(422);
  }

  @Test
  void rejectsMixedPatientsAndOversizedBatches() {
    Bundle mixed = new Bundle().setType(Bundle.BundleType.COLLECTION);
    mixed.addEntry().setResource(media("img-1", "Patient/p1"));
    mixed.addEntry().setResource(media("img-2", "Patient/p2"));
    Bundle oversized = new Bundle().setType(Bundle.BundleType.COLLECTION);
    IntStream.range(0, 9).forEach(i -> oversized.addEntry().setResource(media("img-" + i, "Patient/p1")));

    assertThatThrownBy(() -> parser.parse(mixed)).isInstanceOf(FhirProblem.class);
    assertThatThrownBy(() -> parser.parse(oversized)).isInstanceOf(FhirProblem.class);
  }

  @Test
  void rejectsExternalReferences() {
    Media media = media("img-1", "https://other.example/fhir/Patient/p1");

    assertThatThrownBy(() -> parser.parse(media)).extracting(e -> ((FhirProblem) e).status()).isEqualTo(422);
  }

  static Media media(String id, String subject) {
    Media media = new Media();
    media.setId(id);
    media.setStatus(Media.MediaStatus.COMPLETED);
    if (subject != null) {
      media.setSubject(new Reference(subject));
    }
    media.setCreated(new DateTimeType("2026-03-01T10:00:00-03:00"));
    media.getContent().setContentType("image/jpeg").setData(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0});
    return media;
  }
}
