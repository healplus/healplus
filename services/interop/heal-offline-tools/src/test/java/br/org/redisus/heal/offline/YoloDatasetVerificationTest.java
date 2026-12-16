package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

class YoloDatasetVerificationTest {
  @TempDir Path root;

  @Test
  void verifiesPositiveAndNegativePairsWithoutDecodingImagesOrRevealingPaths() throws IOException {
    pair("train", "synthetic-local-filename", "0 0.5 0.5 1.0 1.0\n1 .51 .49 .20 .22\n");
    pair("val", "synthetic-negative", "\n");
    Result result = run("--classes", "2");
    assertEquals(0, result.exit);
    assertEquals(1, result.json().at("/splits/train/valid_pairs").asInt());
    assertEquals(1, result.json().at("/splits/val/negative_images").asInt());
    assertFalse(result.output.contains("synthetic-local-filename"));
    assertFalse(result.output.contains(root.getFileName().toString()));
    Result missingTest = run("--classes", "2", "--include-test");
    assertEquals(2, missingTest.exit);
    assertFalse(missingTest.json().at("/splits/test/images_directory").asBoolean());
    pair("test", "synthetic-test", "");
    assertEquals(0, run("--classes", "2", "--include-test").exit);
  }

  @Test
  void reportsUnpairedFilesCaseDifferencesAndAmbiguousStems() throws IOException {
    pair("train", "present", "0 0.5 0.5 0.2 0.2");
    file("train/images/present.jpg", "");
    file("train/images/unpaired.png", "");
    file("train/labels/orphan.txt", "unused");
    file("train/images/Upper.png", "");
    file("train/labels/upper.txt", "");
    pair("val", "valid", "");
    Result result = run();
    assertEquals(2, result.exit);
    var train = result.json().at("/splits/train");
    assertEquals(1, train.path("duplicate_stems").asInt());
    assertEquals(1, train.path("images_without_label").asInt());
    assertEquals(1, train.path("labels_without_image").asInt());
    assertEquals(1, train.path("case_mismatches").asInt());
    assertEquals(0, train.path("valid_pairs").asInt());
    assertEquals(0, train.path("invalid_labels").asInt()); // Orphans are counted, not opened.
  }

  @Test
  void rejectsMalformedLabelsWhileAcceptingSixDecimalEdgeRounding() throws IOException {
    pair("train", "class-out-of-range", "2 0.5 0.5 0.2 0.2");
    pair("train", "non-integer-class", "0.0 0.5 0.5 0.2 0.2");
    pair("train", "outside", "0 0.95 0.5 0.2 0.2");
    pair("train", "zero-width", "0 0.5 0.5 0 0.2");
    pair("train", "non-finite", "0 NaN 0.5 0.2 0.2");
    pair("train", "polygon", "0 0.1 0.1 0.2 0.3 0.4 0.5");
    pair("train", "edge", "0 0.166666 0.5 0.333333 0.2");
    pair("val", "validation", "0 0.5 0.5 0.2 0.2");
    var invalidUtf8 = root.resolve("train/labels/bad-utf8.txt");
    pair("train", "bad-utf8", "");
    Files.write(invalidUtf8, new byte[] {(byte) 0xC3, (byte) 0x28});
    pair("train", "too-large", " ".repeat(1024 * 1024 + 1));
    Result result = run("--classes", "2");
    assertEquals(2, result.exit);
    assertEquals(8, result.json().at("/splits/train/invalid_labels").asInt());
    assertEquals(1, result.json().at("/splits/train/valid_pairs").asInt());
  }

  @Test
  void requiresTheRootAndBoundsOptionalClassCount() {
    var output = new ByteArrayOutputStream();
    var stream = new PrintStream(output, true, StandardCharsets.UTF_8);
    assertEquals(1, OfflineTools.run(new String[] {"verify-yolo-dataset"}, stream, stream));
    assertTrue(output.toString(StandardCharsets.UTF_8).contains("--root"));
    assertEquals(1, run("--classes", "0").exit);
    assertEquals(1, run("--classes", "2147483648").exit);
  }

  private void pair(String split, String stem, String annotation) throws IOException {
    file(split + "/images/" + stem + ".png", "");
    file(split + "/labels/" + stem + ".txt", annotation);
  }

  private void file(String name, String content) throws IOException {
    Path path = root.resolve(name);
    Files.createDirectories(path.getParent());
    Files.writeString(path, content);
  }

  private Result run(String... extra) {
    var args = new ArrayList<>(List.of("verify-yolo-dataset", "--root", root.toString()));
    args.addAll(List.of(extra));
    var output = new ByteArrayOutputStream();
    var stream = new PrintStream(output, true, StandardCharsets.UTF_8);
    int exit = OfflineTools.run(args.toArray(String[]::new), stream, stream);
    return new Result(exit, output.toString(StandardCharsets.UTF_8));
  }

  private record Result(int exit, String output) {
    JsonNode json() {
      return OfflineTools.JSON.readTree(output);
    }
  }
}
