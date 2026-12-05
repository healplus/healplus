package br.org.redisus.heal.gateway.security;

/** Authorization refusal with a fixed, non-sensitive message and an audit reason code. */
public class AccessDeniedProblem extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final String reasonCode;

  public AccessDeniedProblem(String reasonCode, String message) {
    super(message);
    this.reasonCode = reasonCode;
  }

  public String reasonCode() {
    return reasonCode;
  }
}
