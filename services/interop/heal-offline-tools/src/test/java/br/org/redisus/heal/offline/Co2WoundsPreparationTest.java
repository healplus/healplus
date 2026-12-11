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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

class Co2WoundsPreparationTest {
  private static final String ACCEPT = "--accept-non-commercial-research-license";
  private static final String PREFIX = "co2wounds_v2_";
  @TempDir Path temporary;

  @Test
  void officialSplitMergesDuplicateMasksAndReportsOverlapWithoutExposingPaths() throws Exception {
    Path root = temporary.resolve("extracted/benchmark/split");
    Path output = temporary.resolve("manifests");
    Path repeated = image(root.resolve("train/amostra-á.png"), 80);
    Files.createDirectories(root.resolve("val"));
    Files.copy(repeated, root.resolve("val/replica.png"));
    Files.createDirectories(root.resolve("test"));
    Files.copy(repeated, root.resolve("test/teste-repetido.png"));
    image(root.resolve("train/unique.png"), 30);
    write(root.resolve("train_anns/unique.png"), 0, 255, 0, 0);
    write(root.resolve("train_anns/amostra-á.png"), 2, 0, 0, 0);
    write(root.resolve("val_anns/replica.png"), 1, 0, 0, 255);

    var blocked = run(temporary.resolve("extracted"), output);
    assertEquals(1, blocked.code());
    assertFalse(Files.exists(output));
    var accepted = run(temporary.resolve("extracted"), output, ACCEPT);
    assertEquals(0, accepted.code(), accepted.error());
    var report = OfflineTools.JSON.readTree(output.resolve(PREFIX + "dataset_card.json").toFile());
    assertEquals("official_train_validation_split", report.path("split_strategy").asString());
    assertEquals(1, report.at("/deduplication/cross_split_duplicate_groups").asInt());
    assertEquals(1, report.path("labeled_test_exact_overlap_count").asInt());
    assertEquals(1, report.path("train_records").asInt());
    assertEquals(1, report.path("val_records").asInt());
    var validation = manifest(output, "val").getFirst();
    Path merged = Path.of(validation.path("mask").asString());
    var pixels = ImageIO.read(merged.toFile()).getRaster();
    assertEquals(2, pixels.getSample(0, 0, 0));
    assertEquals(255, pixels.getSample(1, 1, 0));
    assertEquals(hash(merged), validation.path("mask_sha256").asString());
    assertEquals(hash(repeated), validation.path("image_sha256").asString());
    assertEquals("amostra-á_merged", validation.path("id").asString());
    assertEquals(2, validation.path("source_ids").size());
    assertFalse(manifest(output, "unlabeled_test").getFirst().has("mask"));
    assertFalse(accepted.output().contains("amostra-á"));
    assertFalse(accepted.output().contains("teste-repetido"));
    assertFalse(accepted.output().contains("resolved_root"));
  }

  @Test
  void cocoFallbackSelectsMergedAnnotationsAndReproducesTheSeededSplit() throws Exception {
    Path root = temporary.resolve("coco");
    Path output = temporary.resolve("manifests");
    var images = new ArrayList<Map<String, Object>>();
    var annotations = new ArrayList<Map<String, Object>>();
    for (int id = 1; id <= 5; id++) {
      String name = "image-" + id + ".png";
      image(root.resolve("imgs").resolve(name), id);
      images.add(Map.of("id", id, "file_name", name));
      annotations.add(Map.of("image_id", id, "segmentation", List.of(List.of(0.9, 0, 1, 0, 0, 1))));
    }
    Files.createDirectories(root.resolve("annotations"));
    Files.writeString(root.resolve("annotations/a.json"), "{}");
    Path preferred = root.resolve("annotations/z_merged.json");
    OfflineTools.JSON.writeValue(preferred.toFile(), Map.of("images", images, "annotations", annotations));

    var prepared = run(root, output, ACCEPT, "--val-ratio", "0.4", "--seed", "42");
    assertEquals(0, prepared.code(), prepared.error());
    var validation = manifest(output, "val");
    assertEquals(List.of("2", "4"), validation.stream().map(row -> row.path("id").asString()).sorted().toList());
    assertEquals(3, manifest(output, "train").size());
    for (JsonNode row : validation) {
      assertEquals(preferred, Path.of(row.path("coco_annotations").asString()));
      var mask = ImageIO.read(Path.of(row.path("mask").asString()).toFile()).getRaster();
      assertEquals(255, mask.getSample(0, 0, 0));
      assertEquals(255, mask.getSample(1, 0, 0));
      assertEquals(255, mask.getSample(0, 1, 0));
      assertEquals(0, mask.getSample(1, 1, 0));
    }
  }

  @Test
  void invalidRatioAndAnEmptyTrainingSplitDoNotPublishManifests() throws Exception {
    Path root = temporary.resolve("split");
    Path output = temporary.resolve("manifests");
    assertEquals(1, run(root, output, ACCEPT, "--val-ratio", "NaN").code());
    Path file = image(root.resolve("train/repeated.png"), 12);
    Files.createDirectories(root.resolve("val"));
    Files.copy(file, root.resolve("val/repeated.png"));
    write(root.resolve("train_anns/repeated.png"), 0, 255, 0, 0);
    write(root.resolve("val_anns/repeated.png"), 255, 0, 0, 0);
    assertEquals(1, run(root, output, ACCEPT).code());
    assertFalse(Files.exists(output.resolve(PREFIX + "train.jsonl")));
  }

  @Test
  void refusesToWriteIntoSourceDirectoriesOrReadCocoImagesFromOutsideImgs() throws Exception {
    Path root = temporary.resolve("coco");
    Path outside = image(root.resolve("outside.png"), 12);
    String previousHash = hash(outside);
    Files.createDirectories(root.resolve("imgs"));
    Files.createDirectories(root.resolve("annotations"));
    OfflineTools.JSON.writeValue(root.resolve("annotations/merged.json").toFile(), Map.of(
        "images", List.of(Map.of("id", 1, "file_name", "../outside.png")),
        "annotations", List.of(Map.of("image_id", 1, "segmentation", List.of(List.of(0, 0, 1, 0, 0, 1))))));

    var writeToSource = run(root, root.resolve("imgs"), ACCEPT);
    assertEquals(1, writeToSource.code());
    assertFalse(Files.exists(root.resolve("imgs").resolve(PREFIX + "train.jsonl")));
    var pathRejection = run(root, root.resolve("prepared"), ACCEPT);
    assertEquals(1, pathRejection.code());
    assertTrue(pathRejection.error().contains("pasta imgs"));
    assertFalse(Files.exists(root.resolve("prepared")));
    assertEquals(previousHash, hash(outside));
  }

  private static Path image(Path file, int intensity) throws Exception {
    return write(file, intensity, intensity, intensity, intensity);
  }

  private static Path write(Path file, int... values) throws Exception {
    Files.createDirectories(file.getParent());
    var image = new BufferedImage(2, 2, BufferedImage.TYPE_BYTE_GRAY);
    image.getRaster().setPixels(0, 0, 2, 2, values);
    assertTrue(ImageIO.write(image, "png", file.toFile()));
    return file;
  }

  private static String hash(Path file) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  private static List<JsonNode> manifest(Path output, String split) throws Exception {
    return Files.readAllLines(output.resolve(PREFIX + split + ".jsonl")).stream()
        .map(OfflineTools.JSON::readTree).toList();
  }

  private static Run run(Path root, Path output, String... options) {
    var args = new ArrayList<>(List.of("prepare-co2wounds-v2", "--root", root.toString(),
        "--output-dir", output.toString()));
    args.addAll(List.of(options));
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    int code = OfflineTools.run(args.toArray(String[]::new),
        new PrintStream(stdout, true, StandardCharsets.UTF_8), new PrintStream(stderr, true, StandardCharsets.UTF_8));
    return new Run(code, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }

  private record Run(int code, String output, String error) {}
}
