package br.org.redisus.heal.platform.storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/** Private object storage for clinical images, masks and pseudonymized exports. */
public interface ObjectStorage {

  Pattern PREFIX = Pattern.compile("^[a-z0-9-]{1,32}$");

  /** Stores bytes under {@code prefix/<random uuid>} and returns the custody metadata. */
  StoredObject put(String prefix, byte[] content, String contentType);

  /** Stores bytes at a caller-chosen key (used for export files with a manifest). */
  StoredObject putAt(ObjectRef ref, byte[] content, String contentType);

  /**
   * Reads an object and verifies it against the expected SHA-256.
   *
   * @throws IntegrityException when the content does not match
   * @throws ObjectNotFoundException when the object does not exist
   */
  byte[] getVerified(ObjectRef ref, String expectedSha256);

  /** Compensation for a write that never became a FHIR resource; idempotent. */
  void delete(ObjectRef ref);

  static String newKey(String prefix) {
    if (prefix == null || !PREFIX.matcher(prefix).matches()) {
      throw new IllegalArgumentException("Invalid object prefix");
    }
    return prefix + "/" + UUID.randomUUID();
  }

  static String sha256Hex(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  static void verify(byte[] content, String expectedSha256) {
    if (expectedSha256 == null
        || !MessageDigest.isEqual(
            sha256Hex(content).getBytes(StandardCharsets.US_ASCII),
            expectedSha256.getBytes(StandardCharsets.US_ASCII))) {
      throw new IntegrityException();
    }
  }
}
