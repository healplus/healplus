package br.org.redisus.heal.wound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VerifiedModelTest {

  /** Well-formed digest used to build malformed variants. */
  private static final String DIGEST = "ab".repeat(32);

  @TempDir
  Path dir;

  private Path weights() throws IOException {
    return Files.write(dir.resolve("weights.bin"), "synthetic-weights".getBytes(StandardCharsets.US_ASCII));
  }

  private static String sha256(String text) throws Exception {
    return java.util.HexFormat.of().formatHex(
        java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII)));
  }

  @Test
  void loadsAFileWhoseDigestMatchesThePin() throws Exception {
    String pinned = sha256("synthetic-weights");
    VerifiedModel model = VerifiedModel.load(weights(), pinned, 1024);
    assertThat(model.content()).isEqualTo("synthetic-weights".getBytes(StandardCharsets.US_ASCII));
    assertThat(model.sha256()).isEqualTo(pinned);
  }

  @Test
  void refusesRegistryPlaceholdersAndMalformedDigests() throws IOException {
    Path file = weights();
    for (String pin : new String[] {null, "", "TBD", "generated-per-local-checkpoint", DIGEST.toUpperCase(), DIGEST + "0"}) {
      assertThatThrownBy(() -> VerifiedModel.load(file, pin, 1024)).hasMessage("model_digest_not_pinned");
    }
  }

  @Test
  void refusesAMismatchedFile() throws Exception {
    String other = sha256("other-weights");
    assertThatThrownBy(() -> VerifiedModel.load(weights(), other, 1024)).hasMessage("model_digest_mismatch");
  }

  @Test
  void refusesMissingAndOversizedFiles() throws Exception {
    String pinned = sha256("synthetic-weights");
    assertThatThrownBy(() -> VerifiedModel.load(dir.resolve("absent.bin"), pinned, 1024)).hasMessage("model_file_missing");
    assertThatThrownBy(() -> VerifiedModel.load(dir, pinned, 1024)).hasMessage("model_file_missing");
    assertThatThrownBy(() -> VerifiedModel.load(weights(), pinned, 4)).hasMessage("model_file_too_large");
  }

  @Test
  void refusalMessagesDoNotLeakPathsOrDigests() throws Exception {
    String pinned = sha256("other-weights");
    assertThatThrownBy(() -> VerifiedModel.load(weights(), pinned, 1024))
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(dir.toString()).doesNotContain(pinned));
  }
}
