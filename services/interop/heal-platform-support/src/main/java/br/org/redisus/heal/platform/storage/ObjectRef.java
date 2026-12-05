package br.org.redisus.heal.platform.storage;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Internal location of a stored object, serialized as {@code urn:heal:object:<bucket>:<key>}.
 * Keys are random and never contain patient identifiers. The URN is meaningful only inside the
 * platform; the gateway rewrites it before anything leaves.
 */
public record ObjectRef(String bucket, String key) {

  private static final String PREFIX = "urn:heal:object:";
  private static final Pattern BUCKET = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
  private static final Pattern KEY = Pattern.compile("^[a-z0-9-]{1,32}/[0-9a-f-]{36}$");

  public ObjectRef {
    Objects.requireNonNull(bucket, "bucket");
    Objects.requireNonNull(key, "key");
    if (!BUCKET.matcher(bucket).matches() || !KEY.matcher(key).matches()) {
      throw new IllegalArgumentException("Invalid object reference");
    }
  }

  public String toUrn() {
    return PREFIX + bucket + ":" + key;
  }

  public static boolean isUrn(String value) {
    return value != null && value.startsWith(PREFIX);
  }

  public static ObjectRef parse(String urn) {
    if (!isUrn(urn)) {
      throw new IllegalArgumentException("Invalid object reference");
    }
    String rest = urn.substring(PREFIX.length());
    int separator = rest.indexOf(':');
    if (separator <= 0) {
      throw new IllegalArgumentException("Invalid object reference");
    }
    return new ObjectRef(rest.substring(0, separator), rest.substring(separator + 1));
  }
}
