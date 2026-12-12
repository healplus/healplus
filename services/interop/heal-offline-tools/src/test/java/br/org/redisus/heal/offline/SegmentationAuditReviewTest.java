package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SegmentationAuditReviewTest {
  @TempDir Path temporary;

  @Test
  void auditsSplitLeaksAndProducesOnlyPseudonymousReports() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    Path masks = Files.createDirectory(temporary.resolve("masks"));
    Path image = writeImage(images.resolve("private-photo-a.png"), 40, 32);
    Files.copy(image, images.resolve("private-photo-b.png"));
    writeMask(masks.resolve("x.png"), 40, 32, 0, 1, 2, 3, 255);
    writeMask(masks.resolve("y.png"), 40, 32, 0, 1, 9);
    Path manifest = temporary.resolve("dataset.csv");
    Files.writeString(
        manifest,
        """
        image,mask,patient_id,lesion_id,split
        images/private-photo-a.png,masks/x.png,private-patient,private-lesion,train
        images/private-photo-b.png,masks/y.png,private-patient,private-lesion,private-split
        """);
    Path output = temporary.resolve("reports");
    var result =
        command(
            "audit-segmentation-dataset",
            "--manifest",
            manifest.toString(),
            "--output-dir",
            output.toString(),
            "--fail-on-blockers");
    assertEquals(2, result.code(), result.error());
    assertEquals("", result.error());
    var report = OfflineTools.JSON.readTree(output.resolve("segmentation_audit.json").toFile());
    assertEquals(2, report.at("/summary/paired_decodable_samples").asInt());
    assertEquals(1, report.at("/duplicates/cross_split_exact_duplicate_groups").size());
    assertEquals(1, report.at("/split_integrity/patient_leaks").size());
    assertEquals(1, report.at("/split_integrity/lesion_leaks").size());
    assertEquals(256, report.at("/class_distribution/255/pixels").asInt());
    assertTrue(report.path("release_blockers").toString().contains("unexpected_mask_values"));
    assertTrue(report.path("release_blockers").toString().contains("exact_duplicate_cross_split"));
    for (String name :
        List.of(
            "segmentation_audit.json",
            "segmentation_audit.md",
            "segmentation_samples.csv",
            "segmentation_review_queue.csv")) {
      String contents = Files.readString(output.resolve(name));
      assertFalse(contents.contains("private-"), name);
      assertFalse(contents.contains(temporary.toString()), name);
    }
    assertFalse(result.output().contains("private-"));
    assertNotNull(ImageIO.read(output.resolve("class_distribution.png").toFile()));
  }

  @Test
  void findsPairsBySuffixAndBlocksReportsThatWouldReplaceAnInput() throws Exception {
    Path image = writeImage(temporary.resolve("images/nested/a.png"), 8, 6);
    writeMask(temporary.resolve("masks/nested/a_mask.png"), 8, 6, 0, 1);
    writeMask(temporary.resolve("masks/orphan.png"), 8, 6, 0, 1);
    writeImage(temporary.resolve("images/unmatched.png"), 8, 6);
    Path report = temporary.resolve("audit");
    var result = command("audit-segmentation-dataset", "--output-dir", report.toString());
    assertEquals(0, result.code(), result.error());
    var audit = OfflineTools.JSON.readTree(report.resolve("segmentation_audit.json").toFile());
    assertEquals(1, audit.at("/summary/paired_decodable_samples").asInt());
    assertEquals(1, audit.at("/summary/masks_without_images").asInt());
    assertEquals(1, audit.at("/summary/images_without_masks").asInt());

    byte[] before = Files.readAllBytes(image);
    assertEquals(
        1,
        command(
                "review-segmentation-masks",
                "--contact-sheet",
                image.toString(),
                "--allow-local-clinical-previews")
            .code());
    org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(image));
  }

  @Test
  void gatesLocalPreviewsAndColorsOnlyNonBackgroundPixelsInTheOverlay() throws Exception {
    Path image = writeImage(temporary.resolve("images/sample.png"), 6, 2);
    Path mask = writeMask(temporary.resolve("masks/sample.png"), 6, 2, 0, 1, 255);
    writeImage(temporary.resolve("images/unpaired.png"), 6, 2);
    Path preview = temporary.resolve("local/previews.png");
    var denied = command("review-segmentation-masks", "--contact-sheet", preview.toString());
    assertEquals(1, denied.code());
    assertFalse(Files.exists(preview));
    var prepared =
        command(
            "review-segmentation-masks",
            "--contact-sheet",
            preview.toString(),
            "--allow-local-clinical-previews",
            "--alpha",
            "0.5");
    assertEquals(0, prepared.code(), prepared.error());
    var counts = OfflineTools.JSON.readTree(prepared.output());
    assertEquals(1, counts.path("prepared").asInt());
    assertEquals(1, counts.path("invalid").asInt());
    assertNotNull(ImageIO.read(preview.toFile()));

    var taxonomy = MaskTaxonomy.load(temporary.resolve("taxonomy.json"));
    var sample = new SegmentationSamples.Sample("sample-test", image, mask, null, null, null, null);
    var review = SegmentationMaskReview.load(sample, taxonomy, 0.5);
    assertEquals(0x646464, review.overlay().getRGB(0, 0) & 0xffffff);
    assertEquals(0xa04545, review.overlay().getRGB(2, 0) & 0xffffff);
    assertEquals(0x9333ea, review.coloredMask().getRGB(4, 0) & 0xffffff);
  }

  @Test
  void persistsReviewCorrectionsWithoutLosingOtherPseudonymousDecisions() throws Exception {
    Path output = temporary.resolve("local/review.csv");
    SegmentationMaskReview.saveDecision(
        output, "sample-0000000000000001", "invalid", "invalid_image_or_mask");
    SegmentationMaskReview.saveDecision(
        output, "sample-0000000000000002", "requires_review", "annotation_disagreement");
    SegmentationMaskReview.saveDecision(output, "sample-0000000000000001", "approved", "");
    var rows = DatasetManifest.records(output);
    assertEquals(2, rows.size());
    assertEquals("approved", rows.get(0).path("review_status").asString());
    assertEquals("annotation_disagreement", rows.get(1).path("reason_code").asString());
    assertEquals("sample_id,review_status,reason_code", Files.readAllLines(output).getFirst());
  }

  @Test
  void interactiveReviewWaitsForCloseAndPersistsKeyboardActions() throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "Requer uma sessão gráfica local.");
    writeImage(temporary.resolve("images/a.png"), 12, 8);
    writeMask(temporary.resolve("masks/a.png"), 12, 8, 0, 1);
    writeImage(temporary.resolve("images/b.png"), 12, 8);
    writeMask(temporary.resolve("masks/b.png"), 12, 8, 0, 2);
    Path csv = temporary.resolve("review.csv");
    var executor = Executors.newSingleThreadExecutor();
    JFrame frame = null;
    try {
      var completion =
          executor.submit(
              () ->
                  command(
                      "review-segmentation-masks",
                      "--review-csv",
                      csv.toString(),
                      "--allow-local-clinical-previews"));
      var reference = new AtomicReference<JFrame>();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (reference.get() == null && System.nanoTime() < deadline && !completion.isDone()) {
        SwingUtilities.invokeAndWait(
            () -> {
              for (Window window : Window.getWindows()) {
                if (window instanceof JFrame candidate
                    && candidate.isShowing()
                    && candidate.getTitle().equals("Revisão local de máscaras")) {
                  reference.set(candidate);
                }
              }
            });
        Thread.sleep(25);
      }
      frame = reference.get();
      assertNotNull(
          frame, completion.isDone() ? completion.get().error() : "Janela de revisão ausente.");
      assertFalse(completion.isDone(), "O comando deve aguardar o fechamento da janela.");
      JFrame active = frame;
      SwingUtilities.invokeAndWait(
          () -> {
            active.setLocation(-5000, -5000);
            for (String action :
                List.of("approve", "previous", "review", "next", "invalid", "close")) {
              var handler = active.getRootPane().getActionMap().get(action);
              assertNotNull(handler, action);
              handler.actionPerformed(
                  new ActionEvent(active, ActionEvent.ACTION_PERFORMED, action));
            }
          });
      assertEquals(0, completion.get(10, TimeUnit.SECONDS).code());
      var rows = DatasetManifest.records(csv);
      assertEquals(2, rows.size());
      assertEquals("requires_review", rows.get(0).path("review_status").asString());
      assertEquals("invalid", rows.get(1).path("review_status").asString());
    } finally {
      if (frame != null) {
        JFrame active = frame;
        SwingUtilities.invokeAndWait(active::dispose);
      }
      executor.shutdownNow();
    }
  }

  @Test
  void matchesNumpyFloat32OverlayValuesAtThreeOpacities() throws Exception {
    command(
        "audit-segmentation-dataset", "--output-dir", temporary.resolve("empty-audit").toString());
    var taxonomy = MaskTaxonomy.load(temporary.resolve("taxonomy.json"));
    var source = new BufferedImage(6, 1, BufferedImage.TYPE_INT_RGB);
    int[] colors = {0x0311e9, 0x29425b, 0xe11140, 0x3983d9, 0xfa0315, 0x010203};
    source.setRGB(0, 0, 6, 1, colors, 0, 6);
    var mask = new IndexedMask(6, 1, new byte[] {0, 1, 2, 3, (byte) 255, 1});
    double[] opacity = {0.45, 0.8, 0.99};
    int[][] reference = {
      {201193, 7943491, 15492396, 3696027, 13310068, 6492690},
      {201193, 12069680, 16098845, 3624556, 10955199, 11542047},
      {201193, 14296614, 16370197, 3621202, 9712359, 14230821}
    };
    for (int row = 0; row < opacity.length; row++) {
      var overlay = SegmentationMaskReview.overlay(source, mask, taxonomy, opacity[row]);
      for (int x = 0; x < colors.length; x++) {
        assertEquals(reference[row][x], overlay.getRGB(x, 0) & 0xffffff);
      }
    }
  }

  private Run command(String operation, String... options) throws Exception {
    Path taxonomy = temporary.resolve("taxonomy.json");
    OfflineTools.JSON.writeValue(
        taxonomy.toFile(),
        Map.of(
            "taxonomy_version",
            "synthetic",
            "schema_version",
            "1.0",
            "status",
            "approved",
            "clinically_validated",
            true,
            "ignore_index",
            255,
            "ignore_color_rgb",
            List.of(147, 51, 234),
            "classes",
            List.of(
                definition(0, "background", 0, 0, 0),
                definition(1, "class_one", 220, 38, 38),
                definition(2, "class_two", 250, 204, 21),
                definition(3, "class_three", 55, 65, 81))));
    var args =
        new ArrayList<>(
            List.of(
                operation,
                "--dataset-root",
                temporary.toString(),
                "--taxonomy",
                taxonomy.toString()));
    args.addAll(List.of(options));
    var out = new ByteArrayOutputStream();
    var error = new ByteArrayOutputStream();
    int code =
        OfflineTools.run(
            args.toArray(String[]::new),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(error, true, StandardCharsets.UTF_8));
    return new Run(
        code, out.toString(StandardCharsets.UTF_8), error.toString(StandardCharsets.UTF_8));
  }

  private static Map<String, Object> definition(
      int index, String key, int red, int green, int blue) {
    return Map.of(
        "value",
        index,
        "key",
        key,
        "label_pt_br",
        key,
        "definition",
        key,
        "color_rgb",
        List.of(red, green, blue));
  }

  private static Path writeImage(Path target, int width, int height) throws Exception {
    Files.createDirectories(target.getParent());
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        image.setRGB(x, y, 0x646464);
      }
    }
    assertTrue(ImageIO.write(image, "png", target.toFile()));
    return target;
  }

  private static Path writeMask(Path target, int width, int height, int... classes)
      throws Exception {
    Files.createDirectories(target.getParent());
    var mask = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        mask.getRaster().setSample(x, y, 0, classes[x * classes.length / width]);
      }
    }
    assertTrue(ImageIO.write(mask, "png", target.toFile()));
    return target;
  }

  private record Run(int code, String output, String error) {}
}
