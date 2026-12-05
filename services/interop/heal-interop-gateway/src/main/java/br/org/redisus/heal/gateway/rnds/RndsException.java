package br.org.redisus.heal.gateway.rnds;

import java.util.List;

/** RNDS connector errors. Messages never carry tokens, certificates or clinical payloads. */
public class RndsException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public enum Kind {
    CONFIGURATION(false),
    BUNDLE_VALIDATION(false),
    AUTHENTICATION(true),
    SERVER_REJECTED(false),
    UNKNOWN_SUBMISSION_STATE(false),
    UNSUPPORTED_OPERATION(false);

    private final boolean retryable;

    Kind(boolean retryable) {
      this.retryable = retryable;
    }

    public boolean retryable() {
      return retryable;
    }
  }

  private final Kind kind;
  private final int statusCode;
  private final List<String> outcomeCodes;

  public RndsException(Kind kind, String message) {
    this(kind, message, 0, List.of());
  }

  public RndsException(Kind kind, String message, int statusCode, List<String> outcomeCodes) {
    super(message);
    this.kind = kind;
    this.statusCode = statusCode;
    this.outcomeCodes = List.copyOf(outcomeCodes);
  }

  public static RndsException rejected(int status, List<String> codes) {
    String suffix = codes.isEmpty() ? "" : " (OperationOutcome codes: " + String.join(", ", codes) + ")";
    return new RndsException(Kind.SERVER_REJECTED, "RNDS rejected the request with HTTP " + status + suffix, status, codes);
  }

  public Kind kind() {
    return kind;
  }

  public int statusCode() {
    return statusCode;
  }

  public List<String> outcomeCodes() {
    return outcomeCodes;
  }
}
