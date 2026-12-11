package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.types.Shape;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrainingParityTest {
  private static final float LR = 0.0003f;
  private static final float[] LOGITS = {0.05424774f, 0.047337286f, 0.044015154f, 0.04514785f,
      0.04521861f, 0.046991f, 0.048809912f, 0.0521819f};
  @TempDir Path temporary;

  @Test
  void matchesThePythonUnetForwardAndAdamwStepsOnTheSameSyntheticTensors() {
    var engine = Engine.getEngine("PyTorch");
    Map<String, float[]> initial = new LinkedHashMap<>();
    float[] images = new float[2 * 3 * 16 * 16];
    float[] masks = new float[2 * 16 * 16];
    for (int i = 0; i < images.length; i++) {
      images[i] = (i % 17) / 16f;
    }
    for (int i = 0; i < masks.length; i++) {
      masks[i] = i % 13 < 4 ? 1 : 0;
    }
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var template = new SmallUnet(manager, 2, null);
      template.parameters().forEach((name, array) -> initial.put(name, weights(name, (int) array.size())));
      var model = new SmallUnet(manager, 2, initial);
      var batch = manager.create(images, new Shape(2, 3, 16, 16));
      float[] actual = model.forward(batch).toFloatArray();
      compare(LOGITS, actual, 3e-6f);
    }
    var input = new TrainingExperiment.Input(2, 16, 16, 42, 3, LR,
        List.of(new TrainingExperiment.Batch(2, images, masks)), initial);
    var trained = TrainingExperiment.run(input);
    assertEquals("small_unet_gn_v2", trained.architecture());
    assertEquals("experimental_not_clinically_validated", trained.clinicalStatus());
    double[] losses = {0.6594182253, 0.6592513919, 0.6590806246};
    for (int index = 0; index < losses.length; index++) {
      assertEquals(losses[index], trained.epochs().get(index).loss(), 5e-6);
    }
    compare(new float[] {0.023098873f, 0.051105373f}, trained.parameters().get("head.weight"), 2e-6f);
    compare(new float[] {0.055099525f}, trained.parameters().get("head.bias"), 2e-6f);
    assertEquals(initial.keySet(), trained.parameters().keySet());
  }

  @Test
  void refusesUnconfirmedOrInvalidInputsBeforeCreatingOutput() throws Exception {
    Path output = temporary.resolve("result.json");
    Path input = Files.writeString(temporary.resolve("bad.json"), """
        {"base_channels":2,"height":16,"width":16,"seed":4,"epochs":1,"learning_rate":0.0003,
         "batches":[{"samples":1,"images":[0],"masks":[2]}]}
        """);
    assertEquals(2, TrainingCli.run(new String[] {input.toString(), output.toString()}));
    assertEquals(1, TrainingCli.run(new String[] {
        "--accept-experimental-non-commercial-use", input.toString(), output.toString()}));
    assertFalse(Files.exists(output));
  }

  @Test
  void keepsExistingArtifactsAndRejectsIncompatibleGroupNormChannels() throws Exception {
    Path output = Files.writeString(temporary.resolve("result.json"), "previous");
    assertEquals(2, TrainingCli.run(new String[] {
        "--accept-experimental-non-commercial-use", "ignored.json", output.toString()}));
    assertEquals("previous", Files.readString(output));
    try (var manager = Engine.getEngine("PyTorch").newBaseManager(Device.cpu())) {
      assertThrows(IllegalArgumentException.class, () -> new SmallUnet(manager, 12, null));
    }
  }

  private static float[] weights(String name, int size) {
    var values = new float[size];
    int offset = name.chars().sum() * 3;
    double shift = name.endsWith("block.1.weight") || name.endsWith("block.4.weight") ? 1 : 0;
    for (int i = 0; i < size; i++) {
      values[i] = (float) (shift + ((i * 7 + offset) % 101 - 50) / 250.0);
    }
    return values;
  }

  private static void compare(float[] expected, float[] actual, float delta) {
    assertTrue(actual.length >= expected.length);
    for (int i = 0; i < expected.length; i++) {
      assertEquals(expected[i], actual[i], delta, "index " + i);
    }
  }
}
