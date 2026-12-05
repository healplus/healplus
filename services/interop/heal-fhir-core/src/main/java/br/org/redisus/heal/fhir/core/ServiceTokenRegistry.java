package br.org.redisus.heal.fhir.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Resolves internal service tokens to roles. Only SHA-256 digests are configured, so the store's
 * environment never holds a usable credential.
 *
 * <p>Format: {@code role:sha256hex[,role:sha256hex...]}, for example {@code
 * ml-platform:9f86d0...}.
 */
public final class ServiceTokenRegistry {

  private static final Pattern DIGEST = Pattern.compile("^[0-9a-f]{64}$");
  private static final int MIN_TOKEN_LENGTH = 32;
  private static final int MAX_TOKEN_LENGTH = 512;

  private final Map<ServiceRole, byte[]> digests;

  private ServiceTokenRegistry(Map<ServiceRole, byte[]> digests) {
    this.digests = digests;
  }

  public static ServiceTokenRegistry parse(String configuration) {
    Map<ServiceRole, byte[]> parsed = new EnumMap<>(ServiceRole.class);
    if (configuration != null) {
      for (String pair : configuration.split(",")) {
        String trimmed = pair.trim();
        if (trimmed.isEmpty()) {
          continue;
        }
        int separator = trimmed.indexOf(':');
        if (separator <= 0) {
          throw new IllegalArgumentException("Service token entry must be role:sha256hex");
        }
        ServiceRole role =
            ServiceRole.fromId(trimmed.substring(0, separator))
                .orElseThrow(() -> new IllegalArgumentException("Unknown service role in token entry"));
        String digest = trimmed.substring(separator + 1).trim().toLowerCase(java.util.Locale.ROOT);
        if (!DIGEST.matcher(digest).matches()) {
          throw new IllegalArgumentException("Service token digest must be 64 hex characters");
        }
        if (parsed.put(role, HexFormat.of().parseHex(digest)) != null) {
          throw new IllegalArgumentException("Each service role accepts a single token digest");
        }
      }
    }
    return new ServiceTokenRegistry(Map.copyOf(parsed));
  }

  public boolean isEmpty() {
    return digests.isEmpty();
  }

  /** Returns the role for a presented bearer token, comparing digests in constant time. */
  public Optional<ServiceRole> authenticate(String presentedToken) {
    if (presentedToken == null
        || presentedToken.length() < MIN_TOKEN_LENGTH
        || presentedToken.length() > MAX_TOKEN_LENGTH) {
      return Optional.empty();
    }
    byte[] candidate = sha256(presentedToken);
    ServiceRole match = null;
    for (Map.Entry<ServiceRole, byte[]> entry : digests.entrySet()) {
      // Evaluate every entry so timing does not reveal which role matched.
      if (MessageDigest.isEqual(candidate, entry.getValue())) {
        match = entry.getKey();
      }
    }
    return Optional.ofNullable(match);
  }

  /** Extracts the token from an {@code Authorization: Bearer} header value. */
  public static Optional<String> bearerToken(String authorizationHeader) {
    if (authorizationHeader == null) {
      return Optional.empty();
    }
    String value = authorizationHeader.trim();
    if (value.length() < 8 || !value.regionMatches(true, 0, "Bearer ", 0, 7)) {
      return Optional.empty();
    }
    String token = value.substring(7).trim();
    return token.isEmpty() ? Optional.empty() : Optional.of(token);
  }

  public static String sha256Hex(String token) {
    return HexFormat.of().formatHex(sha256(token));
  }

  private static byte[] sha256(String token) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
