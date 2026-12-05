package br.org.redisus.heal.fhir.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;

class ResultStatusPolicyTest {

  @Test
  void mlPlatformMayWritePreliminaryResults() {
    assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, null, mlReport(DiagnosticReportStatus.PRELIMINARY)))
        .doesNotThrowAnyException();
  }

  @Test
  void mlPlatformCannotWriteFinalResults() {
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, null, mlReport(DiagnosticReportStatus.FINAL)))
        .isInstanceOf(PolicyViolationException.class)
        .extracting("code")
        .isEqualTo("ml_not_preliminary");
  }

  @Test
  void mlPlatformMustDeclareOrigin() {
    DiagnosticReport report = new DiagnosticReport().setStatus(DiagnosticReportStatus.PRELIMINARY);
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, null, report))
        .extracting("code")
        .isEqualTo("ml_origin_missing");
  }

  @Test
  void mlPlatformCannotForgeReview() {
    DiagnosticReport report = mlReport(DiagnosticReportStatus.PRELIMINARY);
    report.getMeta().addTag(HealFhir.REVIEW_STATUS_SYSTEM, HealFhir.REVIEW_APPROVED, null);
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, null, report))
        .extracting("code")
        .isEqualTo("ml_review_forged");
  }

  @Test
  void mlPlatformCannotOverwriteReviewedResult() {
    DiagnosticReport previous = reviewed(mlReport(DiagnosticReportStatus.FINAL), HealFhir.REVIEW_APPROVED);
    assertThatThrownBy(
            () -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, previous, mlReport(DiagnosticReportStatus.PRELIMINARY)))
        .extracting("code")
        .isEqualTo("ml_overwrites_review");
  }

  @Test
  void clinicalCoreFinalizesOnlyWithApprovedReviewAndReviewer() {
    DiagnosticReport withoutReview = mlReport(DiagnosticReportStatus.FINAL);
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, withoutReview))
        .extracting("code")
        .isEqualTo("review_missing");

    DiagnosticReport withoutReviewer = mlReport(DiagnosticReportStatus.FINAL);
    withoutReviewer.getMeta().addTag(HealFhir.REVIEW_STATUS_SYSTEM, HealFhir.REVIEW_APPROVED, null);
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, withoutReviewer))
        .extracting("code")
        .isEqualTo("reviewer_missing");

    DiagnosticReport approved = reviewed(mlReport(DiagnosticReportStatus.FINAL), HealFhir.REVIEW_APPROVED);
    assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, approved)).doesNotThrowAnyException();
  }

  @Test
  void clinicalCoreRejectionRequiresRejectedReview() {
    DiagnosticReport rejected = reviewed(mlReport(DiagnosticReportStatus.ENTEREDINERROR), HealFhir.REVIEW_APPROVED);
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, rejected))
        .extracting("code")
        .isEqualTo("review_missing");
    DiagnosticReport recorded = reviewed(mlReport(DiagnosticReportStatus.ENTEREDINERROR), HealFhir.REVIEW_REJECTED);
    assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, recorded)).doesNotThrowAnyException();
  }

  @Test
  void observationReviewerIsTheProfessionalPerformer() {
    Observation observation = new Observation().setStatus(ObservationStatus.FINAL);
    observation.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML, null);
    observation.getMeta().addTag(HealFhir.REVIEW_STATUS_SYSTEM, HealFhir.REVIEW_CORRECTED, null);
    observation.addPerformer(new Reference("Device/heal-analyzer"));
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, observation))
        .extracting("code")
        .isEqualTo("reviewer_missing");
    observation.addPerformer(new Reference("PractitionerRole/nurse-1"));
    assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, null, observation)).doesNotThrowAnyException();
  }

  @Test
  void gatewayCannotTouchAutomatedResults() {
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.GATEWAY, null, mlReport(DiagnosticReportStatus.PRELIMINARY)))
        .extracting("code")
        .isEqualTo("external_ml_write");
    DiagnosticReport external = new DiagnosticReport().setStatus(DiagnosticReportStatus.FINAL);
    assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.GATEWAY, null, external)).doesNotThrowAnyException();
  }

  @Test
  void originTagCannotBeRemoved() {
    DiagnosticReport previous = mlReport(DiagnosticReportStatus.PRELIMINARY);
    DiagnosticReport stripped = new DiagnosticReport().setStatus(DiagnosticReportStatus.FINAL);
    assertThatThrownBy(() -> ResultStatusPolicy.check(ServiceRole.CLINICAL_CORE, previous, stripped))
        .extracting("code")
        .isEqualTo("origin_removed");
  }

  @Test
  void ungovernedResourcesPassThrough() {
    assertThat(ResultStatusPolicy.isGoverned(new Media())).isFalse();
    assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, null, new Media())).doesNotThrowAnyException();
  }

  private static DiagnosticReport mlReport(DiagnosticReportStatus status) {
    DiagnosticReport report = new DiagnosticReport().setStatus(status);
    report.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML, null);
    return report;
  }

  private static DiagnosticReport reviewed(DiagnosticReport report, String review) {
    report.getMeta().addTag(HealFhir.REVIEW_STATUS_SYSTEM, review, null);
    report.addResultsInterpreter(new Reference("Practitioner/reviewer-1"));
    return report;
  }
}
