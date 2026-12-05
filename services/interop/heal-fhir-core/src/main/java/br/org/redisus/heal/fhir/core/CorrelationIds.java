package br.org.redisus.heal.fhir.core;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Technical correlation identifiers; they never carry patient identifiers. */
public final class CorrelationIds {

  private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9._:-]{8,128}$");

  private CorrelationIds() {}

  public static boolean isValid(String value) {
    return value != null && VALID.matcher(value).matches();
  }

  /** Keeps a well-formed inbound value; otherwise issues a fresh one. */
  public static String acceptOrGenerate(String inbound) {
    return Optional.ofNullable(inbound).filter(CorrelationIds::isValid).orElseGet(CorrelationIds::generate);
  }

  public static String generate() {
    return UUID.randomUUID().toString();
  }
}
