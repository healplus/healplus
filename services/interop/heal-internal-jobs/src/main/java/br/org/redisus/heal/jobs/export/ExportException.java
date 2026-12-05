package br.org.redisus.heal.jobs.export;

/** Export failure with a stable reason code; never carries payload content. */
public class ExportException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final String reasonCode;
  private final int httpStatus;

  public ExportException(String reasonCode, int httpStatus) {
    super("Export failed: " + reasonCode + (httpStatus > 0 ? " (HTTP " + httpStatus + ")" : ""));
    this.reasonCode = reasonCode;
    this.httpStatus = httpStatus;
  }

  public String reasonCode() {
    return reasonCode;
  }

  public int httpStatus() {
    return httpStatus;
  }
}
