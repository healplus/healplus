package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.types.Shape;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class GuidedTrainingTest {
  @Test
  void defaultsMatchPythonTeacherStudentConfiguration() {
    var config = GuidedTraining.Config.defaults();
    assertEquals(100, config.minimumHumanMasks());
    assertEquals(256, config.imageSize());
    assertEquals(16, config.baseChannels());
    assertEquals(.30, config.pseudoLabelWeight(), 1e-12);
    assertEquals(.90, config.foregroundThreshold(), 1e-12);
    assertEquals(.10, config.backgroundThreshold(), 1e-12);
    assertEquals(.70, config.minimumConfidentPixelRatio(), 1e-12);
  }

  @Test
  void rejectsUnsafeConfigurationAndWeightsOnlyPseudoSampleLoss() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new GuidedTraining.Config(1, 31, 4, 1, 1, 1, 1e-3, .3, .9, .1, .7, 1));
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var logits = manager.create(new float[] {2, -2, 2, -2}, new Shape(2, 1, 1, 2));
      logits.setRequiresGradient(true);
      var targets = manager.create(new float[] {1, 0, 0, 1}, new Shape(2, 1, 2));
      var weights = manager.create(new float[] {1, .3f}, new Shape(2));
      try (var collector = engine.newGradientCollector()) {
        var loss = GuidedTraining.binaryLoss(logits, targets, weights, 1);
        assertTrue(Float.isFinite(loss.getFloat()));
        // PyTorch 2.7.1 semi_supervised_binary_loss for the same logits and sample weights.
        assertEquals(.39255180954933167, loss.getFloat(), 1e-6);
        collector.backward(loss);
      }
      for (float gradient : logits.getGradient().toFloatArray())
        assertTrue(Float.isFinite(gradient));

      float human = binaryLoss(manager, new float[] {2, -2}, new float[] {1, 0}, 1);
      float pseudo = binaryLoss(manager, new float[] {2, -2}, new float[] {0, 1}, 1);
      assertEquals(
          (human + .3 * pseudo) / 1.3,
          GuidedTraining.binaryLoss(logits, targets, weights, 1).getFloat(),
          1e-5);
      assertEquals(.1032, human, .001);
    }
  }

  @Test
  void allIgnoredPseudoPixelsProduceFiniteZeroLoss() {
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var logits = manager.create(new float[] {0, 1}, new Shape(1, 1, 1, 2));
      var targets = manager.create(new float[] {255, 255}, new Shape(1, 1, 2));
      var weights = manager.create(new float[] {.3f}, new Shape(1));
      assertEquals(0, GuidedTraining.binaryLoss(logits, targets, weights, 1).getFloat(), 1e-7);
    }
  }

  @Test
  void binaryCrossEntropyStaysFiniteForSaturatedLogits() {
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var logits = manager.create(new float[] {100, -100}, new Shape(1, 1, 1, 2));
      var targets = manager.create(new float[] {0, 1}, new Shape(1, 1, 2));
      var weights = manager.create(new float[] {1}, new Shape(1));
      assertTrue(Float.isFinite(GuidedTraining.binaryLoss(logits, targets, weights, 1).getFloat()));
      assertEquals(
          50 + 1.0 / 3, GuidedTraining.binaryLoss(logits, targets, weights, 1).getFloat(), 1e-3);
    }
  }

  @Test
  void stableSoftplusHasHalfGradientAtZero() {
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var value = manager.create(new float[] {0}, new Shape(1));
      value.setRequiresGradient(true);
      try (var collector = engine.newGradientCollector()) {
        var output = GuidedTraining.stableSoftplus(value);
        assertEquals(Math.log(2), output.getFloat(), 1e-6);
        collector.backward(output);
      }
      assertEquals(.5, value.getGradient().getFloat(), 1e-6);
    }
  }

  @Test
  void trainsSyntheticTeacherThenWeightedStudentAndPredictsAtOriginalSize() throws Exception {
    var root = Files.createTempDirectory("guided-training-test-");
    var imageDirectory = Files.createDirectory(root.resolve("images"));
    var workspaceDirectory = root.resolve("workspace");
    for (int sample = 0; sample < 2; sample++) {
      var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
      for (int y = 0; y < 32; y++)
        for (int x = 0; x < 32; x++)
          image.setRGB(x, y, (x * 7 << 16) | (y * 7 << 8) | (60 + sample));
      ImageIO.write(image, "png", imageDirectory.resolve("sample-" + sample + ".png").toFile());
    }
    var workspace = GuidedWorkspace.create(imageDirectory, workspaceDirectory);
    var items = workspace.items();
    byte[][] human = tinyMask();
    workspace.approve(items.get(0), human);
    var config = new GuidedTraining.Config(1, 32, 1, 1, 1, 1, .001, .3, .9, .1, .7, 42);
    var teacherPath = root.resolve("teacher.pt");
    var teacher = GuidedTraining.train(workspace, config, teacherPath, "teacher", 1, null, false);
    assertEquals(1, ((Number) teacher.get("human_samples")).intValue());
    byte[][] pseudo = tinyMask();
    Map<String, Object> metadata = new java.util.LinkedHashMap<>();
    metadata.put("pseudo_training_eligible", true);
    metadata.put("teacher_version", "synthetic-test");
    workspace.updatePseudo(items.get(1), pseudo, "pseudo_pending_review", metadata);
    assertEquals(1, GuidedTraining.eligibleCount(workspace));
    var studentPath = root.resolve("student.pt");
    var student =
        GuidedTraining.train(workspace, config, studentPath, "student", 1, teacherPath, true);
    assertEquals(1, ((Number) student.get("pseudo_samples")).intValue());
    try (var predictor = GuidedPredictor.open(studentPath)) {
      float[][] probabilities = predictor.predict(ImageIO.read(items.get(0).image().toFile()));
      assertEquals(32, probabilities.length);
      assertEquals(32, probabilities[0].length);
      for (float[] row : probabilities)
        for (float probability : row)
          assertTrue(Float.isFinite(probability) && probability >= 0 && probability <= 1);
    }
  }

  private static byte[][] tinyMask() {
    byte[][] mask = new byte[32][32];
    for (int y = 10; y < 22; y++) for (int x = 10; x < 22; x++) mask[y][x] = 1;
    return mask;
  }

  private static float binaryLoss(
      ai.djl.ndarray.NDManager manager, float[] logits, float[] targets, float weight) {
    try (var x = manager.create(logits, new Shape(1, 1, 1, 2));
        var y = manager.create(targets, new Shape(1, 1, 2));
        var weights = manager.create(new float[] {weight}, new Shape(1))) {
      return GuidedTraining.binaryLoss(x, y, weights, 1).getFloat();
    }
  }
}
