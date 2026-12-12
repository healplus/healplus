package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.types.Shape;
import org.junit.jupiter.api.Test;

class MulticlassComponentsTest {
  @Test
  void metricsMatchConfusionMatrixGoldenValuesAndIgnoreVoidPixels() {
    long[][] confusion =
        MulticlassMetrics.confusion(new int[] {0, 1, 0, 2, 2}, new int[] {0, 1, 1, 2, 255}, 3);
    assertEquals(1, confusion[0][0]);
    assertEquals(1, confusion[1][1]);
    assertEquals(1, confusion[1][0]);
    assertEquals(1, confusion[2][2]);
    var values = MulticlassMetrics.calculate(confusion);
    double[] dice = (double[]) values.get("dice_per_class");
    assertEquals(2.0 / 3, dice[0], 1e-12);
    assertEquals(2.0 / 3, dice[1], 1e-12);
    assertEquals(1, dice[2], 1e-12);
    assertEquals(
        5.0 / 6, ((Number) values.get("macro_dice_without_background")).doubleValue(), 1e-12);
  }

  @Test
  void lossesRemainDifferentiableAndAllIgnoredBatchReturnsZero() {
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var logits =
          manager.create(new float[] {2, 0, 0, 2, 0, 0, 0, 0, 2, 0, 0, 2}, new Shape(1, 3, 2, 2));
      logits.setRequiresGradient(true);
      var targets = manager.create(new long[] {0, 1, 2, 255}, new Shape(1, 2, 2));
      for (var name : MulticlassLoss.Name.values()) {
        var loss = new MulticlassLoss(3, 255, name, new float[] {1, 2, 3}, .4f);
        try (var collector = engine.newGradientCollector()) {
          var value = loss.forward(logits, targets);
          assertTrue(Float.isFinite(value.getFloat()));
          collector.backward(value);
          assertTrue(logits.hasGradient());
          for (float gradient : logits.getGradient().toFloatArray())
            assertTrue(Float.isFinite(gradient));
        }
      }
      var ignored = manager.create(new long[] {255, 255, 255, 255}, new Shape(1, 2, 2));
      assertEquals(
          0,
          new MulticlassLoss(3, 255, MulticlassLoss.Name.CROSS_ENTROPY_DICE, null, .5f)
              .forward(logits, ignored)
              .getFloat(),
          1e-7);
    }
  }

  @Test
  void compactModelProducesNchwMulticlassLogitsAndKeepsReferenceParameterNames() {
    try (var manager = Engine.getEngine("PyTorch").newBaseManager(Device.cpu())) {
      var model = new MulticlassUnet(manager, 3, 4, 3, null);
      var output = model.forward(manager.zeros(new Shape(1, 3, 32, 32)));
      assertEquals(new Shape(1, 3, 32, 32), output.getShape());
      assertTrue(model.parameters().containsKey("encoder_1.layers.0.weight"));
      assertTrue(model.parameters().containsKey("up_4.reduce.weight"));
      assertTrue(model.parameters().containsKey("up_4.conv.layers.3.weight"));
      assertEquals(3, model.parameters().get("output.weight").getShape().get(0));
    }
  }
}
