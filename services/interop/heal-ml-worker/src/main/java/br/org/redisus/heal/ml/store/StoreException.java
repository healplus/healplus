package br.org.redisus.heal.ml.store;

/** FHIR store failure. Carries the HTTP status only: response bodies can quote clinical input. */
public class StoreException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final int status;

  public StoreException(int status) {
    super("FHIR store returned HTTP " + status, null, false, false);
    this.status = status;
  }

  public int status() {
    return status;
  }
}
