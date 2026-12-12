package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.*;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.types.Shape;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Golden outputs generated from the retained Python implementation with CPU PyTorch 2.7.1. */
class MulticlassPytorchParityTest {
  @Test
  void architectureMatchesPythonForwardAndBackward() throws Exception {
    var golden = golden();
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var model = new MulticlassUnet(manager, 3, 4, 4, null);
      int number = 0;
      for (var entry : model.parameters().entrySet()) {
        NDArray parameter = entry.getValue();
        float[] values = new float[(int) parameter.size()];
        for (int i = 0; i < values.length; i++) {
          values[i] = ((i + number * 7) % 31 - 15) / 100f;
          if (entry.getKey().contains(".layers.")
              && parameter.getShape().dimension() == 1
              && entry.getKey().endsWith(".weight")) values[i] += 1;
        }
        parameter.set(values);
        number++;
      }
      float[] input = new float[3 * 32 * 32];
      for (int i = 0; i < input.length; i++) input[i] = (i % 251) / 250f;
      try (var collector = engine.newGradientCollector()) {
        var logits = model.forward(manager.create(input, new Shape(1, 3, 32, 32)));
        float[] actual = logits.toFloatArray();
        assertEquals(golden.path("logits").size(), actual.length);
        double max = 0;
        for (int i = 0; i < actual.length; i++)
          max = Math.max(max, Math.abs(actual[i] - golden.path("logits").get(i).asDouble()));
        assertTrue(max < 1e-4, "Maximum PyTorch forward error: " + max);
        collector.backward(logits.square().mean());
      }
      for (var entry : model.parameters().entrySet()) {
        try (var gradient = entry.getValue().getGradient()) {
          float[] actual = gradient.toFloatArray();
          var expected = golden.path("gradients").path(entry.getKey());
          assertEquals(Math.min(3, actual.length), expected.size(), entry.getKey());
          for (int i = 0; i < expected.size(); i++)
            assertEquals(
                expected.get(i).asDouble(), actual[i], 2e-4, entry.getKey() + "[" + i + "]");
        }
      }
      new TorchAdamW(model.parameters(), 3e-4, 1e-4).step(model.parameters());
      for (var entry : model.parameters().entrySet()) {
        float[] actual = entry.getValue().toFloatArray();
        var expected = golden.path("adamw_parameters").path(entry.getKey());
        for (int i = 0; i < expected.size(); i++)
          assertEquals(
              expected.get(i).asDouble(),
              actual[i],
              2e-6,
              "AdamW " + entry.getKey() + "[" + i + "]");
      }
    }
  }

  @Test
  void threeLossesMatchPythonValuesAndEveryLogitGradient() throws Exception {
    var golden = golden().path("losses");
    var engine = Engine.getEngine("PyTorch");
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var targets = manager.create(new long[] {0, 1, 2, 255}, new Shape(1, 2, 2));
      for (var name : MulticlassLoss.Name.values()) {
        var logits =
            manager.create(new float[] {2, 0, 0, 2, 0, 0, 0, 0, 2, 0, 0, 2}, new Shape(1, 3, 2, 2));
        logits.setRequiresGradient(true);
        var expected = golden.path(name.name().toLowerCase(java.util.Locale.ROOT));
        try (var collector = engine.newGradientCollector()) {
          var value =
              new MulticlassLoss(3, 255, name, new float[] {1, 2, 3}, .4f).forward(logits, targets);
          assertEquals(expected.path("value").asDouble(), value.getFloat(), 2e-6, name.name());
          collector.backward(value);
        }
        try (var gradient = logits.getGradient()) {
          float[] actual = gradient.toFloatArray();
          for (int i = 0; i < actual.length; i++)
            assertEquals(
                expected.path("gradient").get(i).asDouble(),
                actual[i],
                2e-6,
                name.name() + "[" + i + "]");
        }
      }
    }
  }

  private static JsonNode golden() throws Exception {
    try (var stream =
        MulticlassPytorchParityTest.class.getResourceAsStream("/multiclass-pytorch-golden.json")) {
      assertNotNull(stream);
      return TrainingCli.JSON.readTree(stream);
    }
  }
}
