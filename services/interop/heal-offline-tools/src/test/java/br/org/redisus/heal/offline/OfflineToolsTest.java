package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

class OfflineToolsTest {
  @TempDir Path temp;

  @Test
  void classAuditKeepsTheReportAndExitCodeForCrossLabelDuplicates() throws Exception {
    Path root = temp.resolve("data");
    Path image = mask(root.resolve("A/asymmetric.png"), 2, 2, 0, 0, 255, 255);
    Files.createDirectories(root.resolve("B"));
    Files.copy(image, root.resolve("B/copy.png"));
    mask(root.resolve("A/similar.png"), 2, 2, 0, 0, 254, 254);
    Files.writeString(root.resolve("B/corrupt.PNG"), "invalid image");
    Path report = temp.resolve("audit.json");
    var run = run("audit-classification", "--root", root.toString(), "--output", report.toString(),
        "--near-duplicate-distance", "0", "--fail-on-cross-label-conflict");
    assertEquals(2, run.code());
    JsonNode json = OfflineTools.JSON.readTree(report.toFile());
    assertEquals(3, json.path("files").asInt());
    assertEquals(1, json.path("decode_failures").size());
    assertEquals("B/corrupt.PNG", json.at("/decode_failures/0/path").asString());
    assertEquals(1, json.path("near_duplicate_pairs").asInt());
    assertEquals(1, json.path("cross_label_exact_conflict_groups").asInt());
    assertEquals(2, json.path("cross_label_exact_conflict_files").asInt());
    assertEquals(1, json.at("/class_counts_unique_non_conflicting/A").asInt());
    assertFalse(run.out().contains("copy.png"));
  }

  @Test
  void maskValidationReportsMalformedMissingCorruptAndInvalidMasks() throws Exception {
    Path image = mask(temp.resolve("image.png"), 2, 2, 0, 0, 255, 255);
    Path valid = mask(temp.resolve("valid.png"), 2, 2, 0, 0, 1, 0);
    Path wrong = mask(temp.resolve("wrong.png"), 1, 1, 255);
    Path empty = mask(temp.resolve("empty.png"), 2, 2, 0, 0, 0, 0);
    Path full = mask(temp.resolve("full.png"), 2, 2, 255, 255, 255, 255);
    Path missing = temp.resolve("missing.png");
    Path corrupt = Files.writeString(temp.resolve("corrupt.png"), "invalid image");
    Path manifest = Files.writeString(temp.resolve("data.jsonl"), String.join("\n", entry(1, image, valid),
        "", entry(2, image, wrong), entry(3, image, empty), entry(4, image, full),
        entry(5, image, missing), entry(6, image, corrupt), "{"));
    var failure = run("validate-masks", "--manifest", manifest.toString());
    assertEquals(1, failure.code());
    assertEquals("", failure.err());
    JsonNode report = OfflineTools.JSON.readTree(failure.out());
    assertEquals(7, report.path("records").asInt());
    assertEquals(6, report.path("failures").asInt());
    assertEquals("size_mismatch", report.at("/failure_examples/0/error").asString());
    assertEquals(2, report.at("/failure_examples/0/image/1").asInt());
    assertEquals("mask_too_small", report.at("/failure_examples/1/error").asString());
    assertEquals("mask_too_large", report.at("/failure_examples/2/error").asString());
    assertEquals(1.0, report.at("/failure_examples/2/positive_ratio").asDouble());
    assertEquals("missing_file", report.at("/failure_examples/3/error").asString());
    assertEquals("undecodable_image", report.at("/failure_examples/4/error").asString());
    assertEquals("invalid_record", report.at("/failure_examples/5/error").asString());
    assertEquals(0, run("validate-masks", "--manifest",
        Files.writeString(manifest, entry(1, image, valid)).toString()).code());
  }

  @Test
  void evaluationKeepsConfusionTotalsMicroMacroAndWorstExamples() throws Exception {
    Path truth = temp.resolve("truth");
    Path predictions = temp.resolve("predicted");
    mask(truth.resolve("nested/one.png"), 2, 2, 255, 255, 0, 0);
    mask(predictions.resolve("nested/one.png"), 2, 2, 255, 0, 255, 0);
    mask(truth.resolve("two.png"), 1, 2, 255, 255);
    mask(predictions.resolve("two.png"), 1, 1, 255);
    mask(truth.resolve("missing.png"), 1, 1, 0);
    Path output = temp.resolve("report.json");
    var command = run("evaluate-segmentation", "--ground-truth", truth.toString(), "--predictions",
        predictions.toString(), "--output", output.toString());
    assertEquals(0, command.code());
    JsonNode report = OfflineTools.JSON.readTree(output.toFile());
    assertEquals(3, report.path("tp").asInt());
    assertEquals(1, report.path("fp").asInt());
    assertEquals(1, report.path("tn").asInt());
    assertEquals(1, report.path("fn").asInt());
    assertEquals(2, report.path("matched").asInt());
    assertEquals(1, report.path("missing").asInt());
    assertEquals(0.75, report.at("/micro/dice").asDouble());
    assertEquals(0.5, report.at("/micro/false_positive_rate").asDouble());
    assertEquals(0.75, report.at("/macro/dice/median").asDouble());
    assertEquals(0.525, report.at("/macro/dice/p05").asDouble());
    assertEquals("nested/one.png", report.at("/worst_dice_examples/0/file").asString());
    assertFalse(command.out().contains("nested/one.png"));
  }

  @Test
  void evaluationKeepsPillowParityWhenExpandingWidthAndReducingHeight() throws Exception {
    Path truth = temp.resolve("truth");
    Path predictions = temp.resolve("predicted");
    mask(predictions.resolve("mask.png"), 5, 5,
        255, 0, 0, 0, 0,
        255, 0, 255, 0, 255,
        0, 0, 255, 255, 0,
        0, 0, 0, 255, 255,
        0, 0, 0, 255, 0);
    mask(truth.resolve("mask.png"), 8, 3,
        1, 1, 0, 1, 1, 1, 1, 1,
        1, 1, 1, 1, 1, 1, 1, 1,
        0, 0, 0, 0, 1, 1, 1, 1);
    var report = SegmentationEvaluation.evaluate(truth, predictions);
    assertEquals(19, report.tp());
    assertEquals(0, report.fn());
    assertEquals(0, report.fp());
  }

  @Test
  void emptyEvaluationReturnsZeroMetricsAndCliErrorsDoNotEchoValues() throws Exception {
    Path truth = Files.createDirectory(temp.resolve("truth"));
    Path predictions = Files.createDirectory(temp.resolve("predicted"));
    var report = SegmentationEvaluation.evaluate(truth, predictions);
    assertEquals(0, report.micro().dice());
    assertEquals(0, report.macro().get("dice").median());
    var failure = run("fetch-artifact", "--token", "secret");
    assertEquals(1, failure.code());
    assertFalse(failure.err().contains("secret"));
    assertTrue(run("--help").out().contains("evaluate-segmentation"));
  }

  private static String entry(int id, Path image, Path mask) {
    return OfflineTools.JSON.writeValueAsString(Map.of("id", id, "image", image.toString(), "mask", mask.toString()));
  }

  private static Path mask(Path file, int width, int height, int... values) throws Exception {
    Files.createDirectories(file.getParent());
    var image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    image.getRaster().setSamples(0, 0, width, height, 0, values);
    ImageIO.write(image, "png", file.toFile());
    return file;
  }

  private static Result run(String... args) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int code = OfflineTools.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private record Result(int code, String out, String err) {}
}
