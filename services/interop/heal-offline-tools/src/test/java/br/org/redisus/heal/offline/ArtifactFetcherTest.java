package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArtifactFetcherTest {
  @TempDir Path temp;

  @Test
  void verifiesAndReplacesTheCacheOnlyAfterMatchingTheEntireDigest() throws Exception {
    Path source = Files.writeString(temp.resolve("artefato local.txt"), "conteúdo de teste");
    Path cache = Files.writeString(temp.resolve("cache.txt"), "anterior");
    String digest = ArtifactFetcher.sha256(source);
    ArtifactFetcher.fetch(source.toUri().toString(), cache, digest.toUpperCase(java.util.Locale.ROOT), 100);
    assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(cache));
    ArtifactFetcher.fetch(cache.toUri().toString(), cache, digest, 100);
    assertEquals(digest, ArtifactFetcher.sha256(cache));
  }

  @Test
  void mismatchesAndSizeOverflowLeaveThePriorCacheAndNoPartFiles() throws Exception {
    Path source = Files.writeString(temp.resolve("source.txt"), "synthetic");
    Path cache = Files.writeString(temp.resolve("cache.txt"), "previous");
    assertThrows(ToolException.class, () ->
        ArtifactFetcher.fetch(source.toUri().toString(), cache, "0".repeat(64), 100));
    assertThrows(ToolException.class, () ->
        ArtifactFetcher.fetch(source.toUri().toString(), cache, ArtifactFetcher.sha256(source), 2));
    assertEquals("previous", Files.readString(cache));
    try (var entries = Files.list(temp)) {
      assertEquals(2, entries.count());
    }
  }

  @Test
  void rejectsUntrustedUriComponentsBeforeConnecting() {
    var base = URI.create("https://example.invalid/original");
    assertEquals("https://example.invalid/another", ArtifactFetcher.resolveRedirect(base, "another").toString());
    for (String uri : new String[] {"https://me:secret@example.invalid/file", "https://example.invalid/file?secret",
        "https://example.invalid/file#secret", "http://example.invalid/file", "file://attacker/file"}) {
      var failure = assertThrows(ToolException.class,
          () -> ArtifactFetcher.fetch(uri, temp.resolve("unused"), "0".repeat(64), 100));
      assertTrue(!failure.getMessage().contains("secret"));
      assertThrows(ToolException.class, () -> ArtifactFetcher.resolveRedirect(base, uri));
    }
    assertThrows(ToolException.class, () -> ArtifactFetcher.resolveRedirect(base, "file:///local"));
  }

  @Test
  void rejectsAnUnpinnedFhirSchemaBeforeReplacingTheOutput() throws Exception {
    Path archive = temp.resolve("artifact.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      zip.putNextEntry(new ZipEntry("fhir.schema.json"));
      zip.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    Path output = Files.writeString(temp.resolve("schema.json"), "{}");
    assertThrows(ToolException.class, () -> FhirSchemaVendor.vendor(archive.toString(), output));
    assertEquals("{}", Files.readString(output));
  }
}
