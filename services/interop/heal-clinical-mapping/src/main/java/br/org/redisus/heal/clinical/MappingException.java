package br.org.redisus.heal.clinical;

/**
 * The clinical input cannot become a valid wound case. {@link #reasonCode()} is stable and safe to
 * log or return; the message never quotes clinical values.
 */
public class MappingException extends RuntimeException {

  private final String reasonCode;

  public MappingException(String reasonCode, String message) {
    super(message);
    this.reasonCode = reasonCode;
  }

  public String reasonCode() {
    return reasonCode;
  }
}
