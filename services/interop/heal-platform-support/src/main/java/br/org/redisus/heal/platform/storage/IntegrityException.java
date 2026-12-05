package br.org.redisus.heal.platform.storage;

/** The bytes read back do not match the custody hash. The content must not be served. */
public class IntegrityException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public IntegrityException() {
    super("Stored object failed integrity verification");
  }
}
