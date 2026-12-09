package br.org.redisus.heal.wound;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Gate for a future trained model (for example an ONNX segmentation network): the file is loaded
 * only when its SHA-256 equals a digest pinned in {@code ml/registry/models.yaml}.
 *
 * <p>No model has been released yet, so nothing in the pipeline loads one and no inference runtime
 * is bundled. The bytes are returned from the same read that was hashed, so the file cannot be
 * swapped between verification and use. Model files are never committed to the repository.
 */
public final class VerifiedModel {

  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  /** Reason codes, safe to log: they contain no path or digest. */
  public static final class RefusedModelException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    RefusedModelException(String reason) {
      super(reason, null, false, false);
    }
  }

  private final byte[] content;
  private final String sha256;

  private VerifiedModel(byte[] content, String sha256) {
    this.content = content;
    this.sha256 = sha256;
  }

  /**
   * Reads and verifies a model file.
   *
   * @param expectedSha256 pinned lowercase hex digest; placeholders such as {@code TBD} are refused
   * @param maxBytes upper bound on the file size
   */
  public static VerifiedModel load(Path file, String expectedSha256, long maxBytes) {
    if (expectedSha256 == null || !SHA256.matcher(expectedSha256).matches()) {
      throw new RefusedModelException("model_digest_not_pinned");
    }
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new RefusedModelException("model_file_missing");
    }
    byte[] content;
    try {
      if (Files.size(file) > maxBytes) {
        throw new RefusedModelException("model_file_too_large");
      }
      try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        content = in.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE - 8));
      }
    } catch (IOException e) {
      throw new RefusedModelException("model_file_unreadable");
    }
    if (content.length > maxBytes) {
      throw new RefusedModelException("model_file_too_large");
    }
    byte[] actual = digest(content);
    if (!MessageDigest.isEqual(actual, HexFormat.of().parseHex(expectedSha256))) {
      throw new RefusedModelException("model_digest_mismatch");
    }
    return new VerifiedModel(content, expectedSha256);
  }

  private static byte[] digest(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(content);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /** A copy of the verified bytes. */
  public byte[] content() {
    return content.clone();
  }

  public String sha256() {
    return sha256;
  }
}
