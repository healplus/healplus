package br.org.redisus.heal.fhir.core;

/**
 * Rejection raised by a domain rule. Messages are fixed technical text and never echo resource
 * content, so they are safe for OperationOutcome bodies and logs.
 */
public class PolicyViolationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String code;

  public PolicyViolationException(String code, String message) {
    super(message);
    this.code = code;
  }

  /** Stable machine-readable reason, for audit metadata. */
  public String code() {
    return code;
  }
}
