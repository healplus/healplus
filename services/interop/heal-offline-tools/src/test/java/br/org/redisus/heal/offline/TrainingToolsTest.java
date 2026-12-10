package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrainingToolsTest {
  private static final Path TAXONOMY = Path.of("..", "..", "..", "ml", "configs", "tissue_taxonomy_v0.json");
  @TempDir Path temp;

  @Test
  void agreementUsesPaletteIndicesAndIgnoresUnscorablePixelsWithoutExposingIds() throws Exception {
    mask("left.png", 3, 0, 1, 2, 3, 255, 1);
    var palette = new byte[256];
    palette[3] = (byte) 200;
    var right = new BufferedImage(3, 2, BufferedImage.TYPE_BYTE_INDEXED,
        new IndexColorModel(8, 256, palette, new byte[256], new byte[256]));
    right.getRaster().setSamples(0, 0, 3, 2, 0, new int[] {0, 1, 3, 3, 2, 1});
    ImageIO.write(right, "png", temp.resolve("right,máscara.png").toFile());
    Path manifest = Files.writeString(temp.resolve("pairs.csv"),
        "\uFEFFsample_id,mask_a,mask_b\r\n\"private,\"\"case\"\"\",left.png,\"right,máscara.png\"\r\n"
            + "private-missing,left.png,missing.png\r\n");
    Path output = temp.resolve("results");
    var result = command("evaluate-annotation-agreement", "--dataset-root", temp.toString(),
        "--manifest", manifest.toString(), "--taxonomy", TAXONOMY.toString(), "--output-dir", output.toString(),
        "--fail-on-invalid-pairs");
    assertEquals(2, result.code(), result.stderr());
    String json = Files.readString(output.resolve("annotation_agreement.json"));
    var report = OfflineTools.JSON.readTree(json);
    assertEquals(1, report.at("/summary/accepted_pairs").asInt());
    assertEquals(1, report.at("/summary/invalid_pairs").asInt());
    assertEquals(5, report.at("/summary/valid_pixels").asInt());
    assertEquals(1, report.at("/pixel_confusion_matrix/2/3").asInt());
    assertEquals(1.0, report.at("/class_metrics/1/dice").asDouble());
    assertEquals(DatasetManifest.sampleId("private,\"case\""), report.at("/samples/0/sample_id").asString());
    assertFalse(json.contains("private"));
    assertFalse(result.stdout().contains(temp.toString()));
    assertTrue(Files.readString(output.resolve("annotation_agreement_samples.csv")).contains("missing_mask_b"));
    assertTrue(Files.readString(output.resolve("annotation_agreement.md")).contains("Kappa de Cohen"));
  }

  @Test
  void agreementDistinguishesSizeEncodingUnexpectedAndCompletelyIgnoredMasks() throws Exception {
    mask("a.png", 2, 0, 9);
    mask("b.png", 2, 0, 255);
    mask("ignored.png", 2, 255, 255);
    mask("short.png", 1, 0);
    var colored = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
    colored.setRGB(0, 0, 0xff0000);
    ImageIO.write(colored, "png", temp.resolve("color.png").toFile());
    Path manifest = Files.writeString(temp.resolve("pairs.jsonl"), """
        {"annotator_a_mask":"a.png","annotator_b_mask":"b.png"}
        {"mask_a":"ignored.png","mask_b":"ignored.png"}
        {"mask_a":"a.png","mask_b":"short.png"}
        {"mask_a":"a.png","mask_b":"color.png"}
        """);
    var result = AnnotationAgreement.evaluate(temp, manifest, MaskTaxonomy.load(TAXONOMY));
    assertEquals(1, result.summary().reviewPairs());
    assertEquals(1, result.summary().acceptedPairs());
    assertEquals(2, result.summary().invalidPairs());
    assertEquals(List.of("mask_decode_or_encoding_error", "mask_size_mismatch", "unexpected_mask_values"),
        result.blockers());
    assertEquals(1, result.summary().validPixels());
    assertEquals(null, result.summary().cohenKappa());
    assertEquals(1.0, result.samples().get(1).get("ignore_ratio"));
  }

  @Test
  void foldsPreserveThePythonCsvContractAndKeepPatientsIntact() throws Exception {
    mask("a.png", 4, 0, 1, 2, 3);
    var rows = new ArrayList<Map<String, String>>();
    for (int i = 0; i < 6; i++) {
      for (int j = 0; j < 2; j++) {
        rows.add(Map.of("id", "raw-" + i + "_" + j, "image_path", "synthetic.png",
            "mask_path", "a.png", "patient", "patient-" + i, "wound_id", "lesion-" + i));
      }
    }
    Path manifest = temp.resolve("fold.json");
    Reports.write(manifest, Map.of("samples", rows));
    Path output = temp.resolve("out");
    var result = command("create-multiclass-folds", "--dataset-root", temp.toString(), "--manifest",
        manifest.toString(), "--taxonomy", TAXONOMY.toString(), "--folds", "3", "--seed", "7",
        "--output-dir", output.toString());
    assertEquals(0, result.code(), result.stderr());
    String json = Files.readString(output.resolve("grouped_folds.json"));
    var report = OfflineTools.JSON.readTree(json);
    Map<String, Integer> byId = report.path("assignments").valueStream().collect(
        Collectors.toMap(row -> row.path("sample_id").asString(), row -> row.path("fold").asInt()));
    int[] expected = {1, 1, 2, 0, 0, 2};
    for (int patient = 0; patient < 6; patient++) {
      for (int view = 0; view < 2; view++) {
        assertEquals(expected[patient], byId.get(DatasetManifest.sampleId("raw-" + patient + "_" + view)));
      }
    }
    assertFalse(json.contains("patient-"));
    assertFalse(json.contains("lesion-"));
    assertTrue(Files.readString(output.resolve("grouped_fold_assignments.csv")).startsWith("sample_id,fold"));
    assertEquals(4, report.at("/folds/fold_0/images").asInt());
    assertEquals(4, report.at("/folds/fold_0/class_pixels/0").asInt());
    assertEquals(3, report.path("n_splits").asInt());
  }

  @Test
  void foldsRejectSharedLesionsMissingGroupsAndDuplicateSamples() throws Exception {
    mask("a.png", 4, 0, 1, 2, 3);
    Path manifest = temp.resolve("fold.csv");
    var taxonomy = MaskTaxonomy.load(TAXONOMY);
    for (String invalid : List.of("y,a.png,patient-a,lesion-a", "y,a.png,,lesion-b", "x,a.png,patient-b,lesion-b")) {
      Files.writeString(manifest, "id,mask,patient_id,lesion_id\nx,a.png,patient-b,lesion-a\n" + invalid);
      var failure = assertThrows(ToolException.class,
          () -> GroupedFolds.create(temp, manifest, taxonomy, 2, BigInteger.valueOf(42)));
      assertTrue(failure.getMessage().contains("Split bloqueado"));
      assertFalse(failure.getMessage().contains("patient-"));
    }
  }

  @Test
  void shuffleMatchesCpythonWithLongNegativeSeeds() {
    var values = new ArrayList<>(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9));
    PythonShuffle.shuffle(values, BigInteger.valueOf(Long.MIN_VALUE));
    assertEquals(List.of(5, 7, 9, 2, 0, 4, 1, 3, 6, 8), values);
  }

  @Test
  void datasetLayoutAllowsNoTestAndPreservesAnExistingConfiguration() throws Exception {
    var first = command("setup-dataset-structure", "--root", temp.toString(), "--no-test");
    assertEquals(0, first.code(), first.stderr());
    Path yolo = temp.resolve("yolo_wounds");
    Path unet = temp.resolve("tissue_segmentation");
    Path config = yolo.resolve("data.yaml");
    assertTrue(Files.isDirectory(yolo.resolve("train/labels")));
    assertTrue(Files.isDirectory(unet.resolve("val/masks")));
    assertFalse(Files.exists(yolo.resolve("test")));
    assertFalse(Files.readString(config).contains("test:"));
    Files.writeString(config, "custom: true\n");
    assertEquals(0, command("setup-dataset-structure", "--root", temp.toString()).code());
    assertTrue(Files.isDirectory(unet.resolve("test/masks")));
    assertEquals("custom: true\n", Files.readString(config));
  }

  @Test
  void binaryManifestPairsByStemAndRejectsAmbiguousInputs() throws Exception {
    Files.createDirectories(temp.resolve("images"));
    Files.createDirectories(temp.resolve("masks"));
    Path image = mask("images/fixture-private.png", 2, 0, 1);
    mask("images/missing-private.png", 2, 0, 1);
    mask("masks/fixture-private.png", 2, 0, 1);
    Path output = temp.resolve("manifest.jsonl");
    String[] command = {"prepare-dataset", "--images", temp.resolve("images").toString(), "--masks",
        temp.resolve("masks").toString(), "--dataset-name", "fixture", "--license", "test license",
        "--output", output.toString()};
    var result = command(command);
    assertEquals(0, result.code(), result.stderr());
    assertFalse(result.stdout().contains("private"));
    assertEquals(1, OfflineTools.JSON.readTree(result.stdout()).path("missing_masks").asInt());
    var record = OfflineTools.JSON.readTree(output.toFile());
    assertEquals("fixture-private", record.path("id").asString());
    assertEquals("source_dataset_or_pending", record.path("professional_mask_review").asString());
    assertEquals("test license", record.path("license").asString());
    Path duplicate = Files.createDirectories(temp.resolve("images/duplicate")).resolve(image.getFileName());
    Files.copy(image, duplicate);
    assertEquals(1, command(command).code());
    assertEquals(record, OfflineTools.JSON.readTree(output.toFile()));
  }

  private Path mask(String name, int width, int... grid) throws Exception {
    var image = new BufferedImage(width, grid.length / width, BufferedImage.TYPE_BYTE_GRAY);
    image.getRaster().setSamples(0, 0, width, grid.length / width, 0, grid);
    Path path = temp.resolve(name);
    ImageIO.write(image, "png", path.toFile());
    return path;
  }

  private static Result command(String... args) {
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    int code = OfflineTools.run(args, new PrintStream(stdout, true, StandardCharsets.UTF_8),
        new PrintStream(stderr, true, StandardCharsets.UTF_8));
    return new Result(code, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }

  private record Result(int code, String stdout, String stderr) {}
}
