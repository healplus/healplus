package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuidedValidationTest {
  @TempDir Path temporary;

  @Test
  void holdsOutHumanImagesAndExcludesThemFromTheTrainingWorkspace() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    for (int index = 0; index < 5; index++) {
      BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
      for (int y = 0; y < 32; y++)
        for (int x = 0; x < 32; x++) {
          image.setRGB(
              x,
              y,
              ((index * 37 + x * 3) & 0xff) << 16
                  | ((index * 43 + y * 5) & 0xff) << 8
                  | ((index * 17 + x + y) & 0xff));
        }
      ImageIO.write(image, "png", images.resolve("case-" + index + ".png").toFile());
    }
    GuidedWorkspace workspace =
        GuidedWorkspace.create(images, temporary.resolve("source-workspace"));
    assertEquals(5, workspace.items().size());
    List<GuidedWorkspace.Item> sourceItems = workspace.items();
    for (int index = 0; index < sourceItems.size(); index++) {
      byte[][] mask = new byte[32][32];
      for (int pixel = 0; pixel <= index; pixel++) mask[pixel / 32][pixel % 32] = 1;
      workspace.approve(sourceItems.get(index), mask);
    }
    assertEquals(5, workspace.approvedCount());

    Map<String, Object> split = GuidedValidation.stratifiedImageHoldout(workspace, .20, 42);
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> assignments = (List<Map<String, Object>>) split.get("assignments");
    Set<String> validationIds = new HashSet<>();
    for (Map<String, Object> assignment : assignments) {
      if ("validation".equals(assignment.get("role")))
        validationIds.add((String) assignment.get("sample_id"));
    }
    GuidedWorkspace training =
        workspace.cloneForTraining(temporary.resolve("training-workspace"), validationIds);

    assertEquals(1, validationIds.size());
    assertEquals(4, training.approvedCount());
    assertTrue(training.items().stream().noneMatch(item -> validationIds.contains(item.id())));
    assertTrue(training.items().stream().allMatch(item -> Files.isRegularFile(item.humanMask())));
  }

  @Test
  void runsTeacherPseudoGenerationStudentAndHoldoutMetricsThroughCommand() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("e2e-images"));
    for (int index = 0; index < 6; index++) {
      BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
      for (int y = 0; y < 32; y++)
        for (int x = 0; x < 32; x++) {
          image.setRGB(
              x,
              y,
              ((index * 31 + x * 5) & 0xff) << 16
                  | ((index * 47 + y * 3) & 0xff) << 8
                  | ((index * 23 + x + y) & 0xff));
        }
      ImageIO.write(image, "png", images.resolve("case-" + index + ".png").toFile());
    }
    GuidedWorkspace workspace = GuidedWorkspace.create(images, temporary.resolve("e2e-source"));
    List<GuidedWorkspace.Item> sourceItems = workspace.items();
    for (int index = 0; index < 5; index++) {
      byte[][] mask = new byte[32][32];
      for (int y = 8; y < 24; y++) for (int x = 8; x < 24; x++) mask[y][x] = 1;
      workspace.approve(sourceItems.get(index), mask);
    }
    assertEquals(5, workspace.approvedCount());
    Path output = temporary.resolve("e2e-output");

    int status =
        GuidedValidation.run(
            new String[] {
              "validate-guided",
              "--source-workspace",
              workspace.root().toString(),
              "--output",
              output.toString(),
              "--confirm-authorized-data",
              "--validation-fraction",
              ".20",
              "--epochs",
              "1",
              "--image-size",
              "32",
              "--base-channels",
              "1",
              "--batch-size",
              "1",
              "--learning-rate",
              ".001",
              "--pseudo-label-weight",
              ".30",
              "--foreground-threshold",
              ".5001",
              "--background-threshold",
              ".4999",
              "--minimum-confident-pixel-ratio",
              "0",
              "--decision-threshold",
              ".50",
              "--seed",
              "42"
            });

    assertEquals(0, status);
    var report = TrainingCli.JSON.readTree(output.resolve("validation_report.json").toFile());
    assertEquals("image_level_holdout_validation_complete", report.path("status").asString());
    assertTrue(
        report
            .path("supervised_training")
            .path("checkpoint")
            .asString()
            .endsWith("supervised_holdout_last.pt"));
    assertTrue(
        report.path("semi_supervised_training").isObject(),
        "The student stage should train on an accepted pseudo-mask.");
    assertTrue(report.path("semi_supervised_validation").isObject());
    assertFalse(report.path("governance").path("validation_masks_used_for_training").asBoolean());
    assertTrue(Files.isRegularFile(output.resolve("supervised_validation/metrics.json")));
    assertTrue(Files.isRegularFile(output.resolve("semi_supervised_validation/metrics.json")));
    try (var files = Files.walk(output)) {
      for (Path file :
          files
              .filter(Files::isRegularFile)
              .filter(path -> path.toString().endsWith(".json") || path.toString().endsWith(".csv"))
              .toList()) {
        assertFalse(
            Files.readString(file).contains(temporary.toString()),
            "Generated metadata must not expose temp paths.");
      }
    }
  }

  @Test
  void summarizesImageAndPixelMetricsSeparatelyWithDeterministicIntervals() {
    Map<String, Object> first = row("1.0", "1.0", 2, 0, 0, 2);
    Map<String, Object> second = row("0.5", "0.3333333333333333", 1, 1, 1, 5);

    Map<String, Object> result = GuidedValidationMetrics.summarize(List.of(first, second), 37);

    assertEquals(2, result.get("images"));
    assertEquals(.75, result.get("macro_dice"));
    assertEquals(2.0 / 3.0, ((Number) result.get("macro_iou")).doubleValue(), 1e-12);
    assertEquals(3.0 / 4.0, result.get("micro_dice"));
    assertEquals(3.0 / 5.0, result.get("micro_iou"));
    assertEquals(3.0 / 4.0, result.get("precision"));
    assertEquals(3.0 / 4.0, result.get("recall"));
    assertEquals(7.0 / 8.0, result.get("specificity"));
    assertEquals(
        Map.of(
            "true_positive", 3L, "false_positive", 1L, "false_negative", 1L, "true_negative", 7L),
        result.get("confusion_pixels"));
    assertEquals(
        result.get("dice_95_ci"),
        GuidedValidationMetrics.summarize(List.of(first, second), 37).get("dice_95_ci"));
    @SuppressWarnings("unchecked")
    Map<String, Double> interval = (Map<String, Double>) result.get("dice_95_ci");
    assertTrue(interval.get("lower_95") <= interval.get("upper_95"));
    assertFalse(interval.get("lower_95").isNaN());
  }

  @Test
  void reportsZeroForEmptyPixelDenominators() {
    Map<String, Object> result =
        GuidedValidationMetrics.summarize(List.of(row("0.0", "0.0", 0, 0, 0, 9)), 42);
    assertEquals(0.0, result.get("micro_dice"));
    assertEquals(0.0, result.get("micro_iou"));
    assertEquals(0.0, result.get("precision"));
    assertEquals(0.0, result.get("recall"));
    assertEquals(1.0, result.get("specificity"));
  }

  private static Map<String, Object> row(
      String dice, String iou, long tp, long fp, long fn, long tn) {
    return Map.of(
        "dice",
        Double.parseDouble(dice),
        "iou",
        Double.parseDouble(iou),
        "true_positive_pixels",
        tp,
        "false_positive_pixels",
        fp,
        "false_negative_pixels",
        fn,
        "true_negative_pixels",
        tn);
  }
}
