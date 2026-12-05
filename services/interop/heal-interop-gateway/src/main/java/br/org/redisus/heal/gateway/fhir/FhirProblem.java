package br.org.redisus.heal.gateway.fhir;

import java.util.List;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;

/**
 * Error returned to the caller as an OperationOutcome. Messages are fixed text written for the
 * person or system that has to act; they never contain payload content, tokens or internal detail.
 */
public class FhirProblem extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public record Issue(IssueType type, String message, String expression) {}

  private final int status;
  private final String reasonCode;
  private final transient List<Issue> issues;

  public FhirProblem(int status, IssueType type, String reasonCode, String message) {
    this(status, reasonCode, List.of(new Issue(type, message, null)));
  }

  public FhirProblem(int status, String reasonCode, List<Issue> issues) {
    super(issues.isEmpty() ? reasonCode : issues.get(0).message());
    this.status = status;
    this.reasonCode = reasonCode;
    this.issues = List.copyOf(issues);
  }

  public int status() {
    return status;
  }

  public String reasonCode() {
    return reasonCode;
  }

  public List<Issue> issues() {
    return issues;
  }

  public static FhirProblem badRequest(String reasonCode, String message) {
    return new FhirProblem(400, IssueType.INVALID, reasonCode, message);
  }

  public static FhirProblem unprocessable(String reasonCode, String message) {
    return new FhirProblem(422, IssueType.PROCESSING, reasonCode, message);
  }

  public static FhirProblem forbidden(String reasonCode, String message) {
    return new FhirProblem(403, IssueType.FORBIDDEN, reasonCode, message);
  }

  public static FhirProblem notFound() {
    return new FhirProblem(404, IssueType.NOTFOUND, "not_found", "Recurso não encontrado ou indisponível para este acesso.");
  }

  public static FhirProblem upstream() {
    return new FhirProblem(
        502, IssueType.TRANSIENT, "upstream_failure", "O servidor clínico não respondeu como esperado. Tente novamente.");
  }
}
