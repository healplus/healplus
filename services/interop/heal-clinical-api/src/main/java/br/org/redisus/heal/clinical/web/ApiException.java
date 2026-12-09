package br.org.redisus.heal.clinical.web;

/**
 * An HTTP error rendered as {@code application/problem+json}. {@code detail} is shown to the
 * person, so it must never carry tokens, provider messages or clinical content.
 */
public class ApiException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final int status;
  private final String code;
  private final String title;
  private final String detail;

  /** Standard HTTP problem: code and title follow the status, as in the Flask API. */
  public ApiException(int status, String detail) {
    this(status, Problems.standardCode(status), Problems.standardTitle(status), detail);
  }

  /** Domain problem with its own stable code and Portuguese title. */
  public ApiException(int status, String code, String title, String detail) {
    super(code, null, false, false);
    this.status = status;
    this.code = code;
    this.title = title;
    this.detail = detail;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }

  public String title() {
    return title;
  }

  public String detail() {
    return detail;
  }
}
