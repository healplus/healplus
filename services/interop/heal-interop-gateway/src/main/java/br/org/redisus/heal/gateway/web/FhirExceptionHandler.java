package br.org.redisus.heal.gateway.web;

import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.audit.RequestAudit;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.platform.storage.IntegrityException;
import br.org.redisus.heal.platform.storage.ObjectNotFoundException;
import ca.uhn.fhir.context.FhirContext;
import jakarta.servlet.http.HttpServletRequest;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueSeverity;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.StringType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Converts failures into OperationOutcome responses and closes the audit entry of the request.
 * Logs carry the correlation id and exception type only: messages may contain clinical content.
 */
@RestControllerAdvice
public class FhirExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(FhirExceptionHandler.class);

  private final FhirContext context;
  private final AuditTrail audit;

  public FhirExceptionHandler(FhirContext context, AuditTrail audit) {
    this.context = context;
    this.audit = audit;
  }

  @ExceptionHandler(FhirProblem.class)
  ResponseEntity<String> problem(FhirProblem problem, HttpServletRequest request) {
    OperationOutcome outcome = new OperationOutcome();
    for (FhirProblem.Issue issue : problem.issues()) {
      var component = outcome.addIssue().setSeverity(IssueSeverity.ERROR).setCode(issue.type()).setDiagnostics(issue.message());
      if (issue.expression() != null) {
        component.addExpression(issue.expression());
      }
    }
    String auditOutcome = problem.status() == 403 || problem.status() == 401 ? "denied" : "failed";
    close(request, auditOutcome, problem.status(), problem.reasonCode());
    return respond(problem.status(), outcome);
  }

  @ExceptionHandler(AccessDeniedProblem.class)
  ResponseEntity<String> denied(AccessDeniedProblem denied, HttpServletRequest request) {
    close(request, "denied", 403, denied.reasonCode());
    return respond(403, single(IssueType.FORBIDDEN, denied.getMessage()));
  }

  @ExceptionHandler(IntegrityException.class)
  ResponseEntity<String> integrity(IntegrityException e, HttpServletRequest request) {
    LOG.error("Object integrity verification failed correlationId={}", CorrelationIdFilter.current(request));
    close(request, "failed", 500, "integrity_failure");
    return respond(500, single(IssueType.EXCEPTION,
        "A imagem armazenada não passou na verificação de integridade e não será exibida. A equipe de suporte foi sinalizada."));
  }

  @ExceptionHandler(ObjectNotFoundException.class)
  ResponseEntity<String> missingObject(ObjectNotFoundException e, HttpServletRequest request) {
    close(request, "failed", 404, "object_missing");
    return respond(404, single(IssueType.NOTFOUND, "Conteúdo da imagem indisponível."));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  ResponseEntity<String> noRoute(NoResourceFoundException e, HttpServletRequest request) {
    return respond(404, single(IssueType.NOTSUPPORTED, "Operação não suportada pelo gateway."));
  }

  @ExceptionHandler(RestClientException.class)
  ResponseEntity<String> upstream(RestClientException e, HttpServletRequest request) {
    LOG.warn("Internal FHIR store unreachable correlationId={} type={}", CorrelationIdFilter.current(request),
        e.getClass().getSimpleName());
    return problem(FhirProblem.upstream(), request);
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<String> unexpected(Exception e, HttpServletRequest request) {
    LOG.error("Unexpected gateway failure correlationId={} type={}", CorrelationIdFilter.current(request),
        e.getClass().getName());
    close(request, "failed", 500, "unexpected");
    return respond(500, single(IssueType.EXCEPTION,
        "Falha inesperada no gateway. Informe o identificador de correlação ao suporte."));
  }

  private void close(HttpServletRequest request, String outcome, int status, String reason) {
    RequestAudit trail = RequestAudit.current(request);
    if (trail != null) {
      trail.meta("reason_code", reason);
      try {
        trail.finish(audit, outcome, status);
      } catch (RuntimeException auditFailure) {
        LOG.error("Audit append failed correlationId={}", trail.correlationId());
      }
    }
  }

  private static OperationOutcome single(IssueType type, String message) {
    OperationOutcome outcome = new OperationOutcome();
    outcome.addIssue().setSeverity(IssueSeverity.ERROR).setCode(type).setDiagnosticsElement(new StringType(message));
    return outcome;
  }

  private ResponseEntity<String> respond(int status, OperationOutcome outcome) {
    return ResponseEntity.status(status)
        .contentType(InternalFhirClient.FHIR_JSON)
        .cacheControl(CacheControl.noStore())
        .body(context.newJsonParser().encodeResourceToString(outcome));
  }
}
