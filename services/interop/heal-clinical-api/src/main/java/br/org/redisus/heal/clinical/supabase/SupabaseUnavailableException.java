package br.org.redisus.heal.clinical.supabase;

/** Supabase failure without upstream bodies, credentials or clinical data. */
public class SupabaseUnavailableException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public SupabaseUnavailableException(String message) {
    super(message, null, false, false);
  }
}
