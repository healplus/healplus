package br.org.redisus.heal.fhir.server;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.ServiceRole;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;

class ResultStatusInterceptorTest {

  private final ResultStatusInterceptor interceptor = new ResultStatusInterceptor();

  @Test
  void mlFinalReportIsRejectedInsideTransactionsToo() {
    DiagnosticReport report = new DiagnosticReport().setStatus(DiagnosticReportStatus.FINAL);
    report.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML, null);
    assertThatThrownBy(
            () -> interceptor.onCreate(report, ServiceAuthorizationInterceptorTest.authenticated(ServiceRole.ML_PLATFORM)))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("preliminares");
  }

  @Test
  void mlPreliminaryReportIsAccepted() {
    DiagnosticReport report = new DiagnosticReport().setStatus(DiagnosticReportStatus.PRELIMINARY);
    report.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML, null);
    assertThatCode(
            () -> interceptor.onCreate(report, ServiceAuthorizationInterceptorTest.authenticated(ServiceRole.ML_PLATFORM)))
        .doesNotThrowAnyException();
  }

  @Test
  void mlCannotWritePatientsInsideTransactions() {
    assertThatThrownBy(
            () -> interceptor.onCreate(new Patient(), ServiceAuthorizationInterceptorTest.authenticated(ServiceRole.ML_PLATFORM)))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void callersCannotDeleteClinicalRecords() {
    assertThatThrownBy(
            () -> interceptor.onDelete(new Patient(), ServiceAuthorizationInterceptorTest.authenticated(ServiceRole.CLINICAL_CORE)))
        .isInstanceOf(ForbiddenOperationException.class);
  }
}
