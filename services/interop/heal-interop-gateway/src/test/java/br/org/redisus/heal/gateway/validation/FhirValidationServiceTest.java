package br.org.redisus.heal.gateway.validation;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import ca.uhn.fhir.context.FhirContext;
import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Profiles of the Heal+ IG enforced by the gateway before anything reaches the store. */
class FhirValidationServiceTest {

  private static FhirValidationService validator;

  @BeforeAll
  static void loadIg() throws java.io.IOException {
    validator = new FhirValidationService(FhirContext.forR4Cached(), List.of());
  }

  @Test
  void acceptsStoredImageMetadata() {
    assertThatCode(() -> validator.requireValid(storedMedia())).doesNotThrowAnyException();
  }

  @Test
  void rejectsInlineBytesInStoredImage() {
    Media media = storedMedia();
    media.getContent().setData(new byte[] {1, 2, 3});

    assertThatThrownBy(() -> validator.requireValid(media))
        .isInstanceOf(FhirProblem.class)
        .extracting(e -> ((FhirProblem) e).status())
        .isEqualTo(422);
  }

  @Test
  void rejectsMalformedSha256() {
    Media media = storedMedia();
    media.getExtensionByUrl(HealFhir.SHA256_EXTENSION).setValue(new StringType("not-a-digest"));

    assertThatThrownBy(() -> validator.requireValid(media)).isInstanceOf(FhirProblem.class);
  }

  @Test
  void acceptsProfiledAnalysisTaskAndRejectsMissingInput() {
    Task task = new Task();
    task.getMeta().addProfile(HealFhir.PROFILE_IMAGE_ANALYSIS_TASK);
    task.setStatus(Task.TaskStatus.READY).setIntent(Task.TaskIntent.ORDER);
    task.setCode(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_CODE_IMAGE_ANALYSIS, null)));
    task.setFor(new Reference("Patient/p1"));
    task.setAuthoredOnElement(new DateTimeType("2026-03-01T10:00:00-03:00"));
    task.addInput()
        .setType(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_INPUT_WOUND_IMAGE, null)))
        .setValue(new Reference("Media/m1"));

    assertThatCode(() -> validator.requireValid(task)).doesNotThrowAnyException();

    task.getInput().clear();
    assertThatThrownBy(() -> validator.requireValid(task)).isInstanceOf(FhirProblem.class);
  }

  static Media storedMedia() {
    Media media = new Media();
    media.getMeta().addProfile(HealFhir.PROFILE_STORED_IMAGE);
    media.addExtension(HealFhir.SHA256_EXTENSION, new StringType("a".repeat(64)));
    media.setStatus(Media.MediaStatus.COMPLETED);
    media.setSubject(new Reference("Patient/p1"));
    media.setCreated(new DateTimeType("2026-03-01T10:00:00-03:00"));
    media.getContent()
        .setContentType("image/jpeg")
        .setUrl("urn:heal:object:heal-clinical-images:images/0b0f5a8e-3f1c-4a52-9d1a-2f6b0b2f1c11")
        .setSize(1024)
        .setHash(new byte[20]);
    return media;
  }
}
