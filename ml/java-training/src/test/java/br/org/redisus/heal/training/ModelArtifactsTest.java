package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.NDManager;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelArtifactsTest {
  @TempDir Path directory;

  @Test
  void infersAtOriginalSizeUsingAResizedRoiAndAbstainsWhenNeeded() throws IOException {
    Path weights = checkpoint(2f);
    Path image = directory.resolve("input.png");
    Path roi = directory.resolve("roi.png");
    Path mask = directory.resolve("mask.png");
    Path metadata = directory.resolve("mask.json");
    ImageIO.write(new BufferedImage(40, 24, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
    var region = new BufferedImage(20, 12, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 3; y < 9; y++) {
      for (int x = 4; x < 10; x++) {
        region.getRaster().setSample(x, y, 0, 255);
      }
    }
    region.getRaster().setSample(15, 7, 0, 255);
    region.getRaster().setSample(15, 3, 0, 255);
    region.getRaster().setSample(17, 9, 0, 255);
    ImageIO.write(region, "png", roi.toFile());

    assertEquals(1, infer(weights, image, roi, mask, false));
    assertFalse(Files.exists(mask));
    assertEquals(0, infer(weights, image, roi, mask, true));
    var result = TrainingCli.JSON.readTree(metadata.toFile());
    assertTrue(result.path("accepted").asBoolean());
    assertEquals("accepted", result.path("reason").asString());
    assertEquals(3, result.path("checkpoint_epoch").asInt());
    assertFalse(result.has("image"));
    assertFalse(result.has("roi_mask"));
    var pixels = ImageIO.read(mask.toFile());
    assertEquals(40, pixels.getWidth());
    assertEquals(24, pixels.getHeight());
    for (int y = 0; y < 24; y++) {
      for (int x = 0; x < 40; x++) {
        int expected = x >= 8 && x < 20 && y >= 6 && y < 18 ? 255 : 0;
        assertEquals(expected, pixels.getRaster().getSample(x, y, 0));
      }
    }
    assertEquals(0, infer(checkpoint(0.2f), image, roi, mask, true));
    assertEquals("low_foreground_confidence", reason(metadata));
    assertEquals(0, infer(weights, image, null, mask, true));
    assertEquals("predicted_wound_too_large", reason(metadata));
    ImageIO.write(new BufferedImage(20, 12, BufferedImage.TYPE_BYTE_GRAY), "png", roi.toFile());
    assertEquals(0, infer(weights, image, roi, mask, true));
    assertEquals("predicted_wound_too_small_or_empty", reason(metadata));
  }

  @Test
  void closingCannotFillExclusionsInTheRequestedRegion() throws IOException {
    Path image = directory.resolve("input.png");
    Path roi = directory.resolve("roi.png");
    Path mask = directory.resolve("mask.png");
    ImageIO.write(new BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
    var region = new BufferedImage(24, 24, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 4; y < 20; y++) {
      for (int x = 4; x < 20; x++) {
        if (x != 12 || y != 12) {
          region.getRaster().setSample(x, y, 0, 255);
        }
      }
    }
    ImageIO.write(region, "png", roi.toFile());

    assertEquals(0, infer(checkpoint(2f), image, roi, mask, true));
    var pixels = ImageIO.read(mask.toFile()).getRaster();
    for (int y = 0; y < 24; y++) {
      for (int x = 0; x < 24; x++) {
        assertEquals(region.getRaster().getSample(x, y, 0), pixels.getSample(x, y, 0));
      }
    }
    var metadata = TrainingCli.JSON.readTree(directory.resolve("mask.json").toFile());
    assertEquals(1.0, metadata.path("coverage_ratio").asDouble(), 1e-6);
    assertEquals("predicted_wound_too_large", metadata.path("reason").asString());
  }

  @Test
  void exportsAndLoadsBothRuntimeFormatsAndProtectsTheInputs() throws IOException {
    Path weights = checkpoint(null);
    byte[] original = Files.readAllBytes(weights);
    Path card = directory.resolve("model.md");
    Files.writeString(card, "# Modelo sintético");
    for (String format : new String[] {"onnx", "torchscript"}) {
      String extension = format.equals("onnx") ? ".onnx" : ".ts";
      Path output = directory.resolve("model" + extension);
      assertEquals(1, export(weights, format, output, directory.resolve("missing.md")));
      assertFalse(Files.exists(output));
      assertEquals(0, export(weights, format, output, card));
      var result = TrainingCli.JSON.readTree(directory.resolve("model" + extension + ".json").toFile());
      assertEquals(format, result.path("format").asString());
      assertEquals(16, result.path("image_size").asInt());
      assertEquals(Files.size(output), result.path("bytes").asLong());
      assertTrue(result.path("verification_max_abs_error").asDouble(Double.POSITIVE_INFINITY) < 1e-4);
    }
    assertEquals(1, export(weights, "onnx", weights, card));
    assertArrayEquals(original, Files.readAllBytes(weights));
  }

  @Test
  void evaluatesASyntheticManifestAndWritesAggregateModelMetrics() throws IOException {
    Path checkpoint = checkpoint(2f);
    Path image = directory.resolve("evaluation-image.png");
    Path mask = directory.resolve("evaluation-mask.png");
    Path manifest = directory.resolve("evaluation.jsonl");
    Path output = directory.resolve("evaluation.json");
    ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
    var positive = new BufferedImage(16, 16, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 0; y < 16; y++) {
      for (int x = 0; x < 16; x++) {
        positive.getRaster().setSample(x, y, 0, 255);
      }
    }
    ImageIO.write(positive, "png", mask.toFile());
    Files.writeString(manifest, TrainingCli.JSON.writeValueAsString(Map.of(
        "image", image.toString(), "mask", mask.toString())) + System.lineSeparator());

    assertEquals(0, TrainingCli.run(new String[] {"evaluate-model", "--manifest", manifest.toString(),
        "--model", checkpoint.toString(), "--output", output.toString(), "--batch-size", "1",
        "--allow-non-commercial-research"}));
    var report = TrainingCli.JSON.readTree(output.toFile());
    assertEquals(1, report.path("sample_count").asInt());
    assertEquals(1, report.path("micro").path("dice").asDouble(), 1e-6);
    assertEquals(1, report.path("macro").path("dice").asDouble(), 1e-6);
    assertEquals("experimental_not_clinically_validated", report.path("clinical_status").asString());
  }

  private String reason(Path metadata) throws IOException {
    return TrainingCli.JSON.readTree(metadata.toFile()).path("reason").asString();
  }

  private Path checkpoint(Float bias) throws IOException {
    var weights = new LinkedHashMap<String, TorchPickle.Tensor>();
    Engine.getEngine("PyTorch").setRandomSeed(321);
    try (var manager = NDManager.newBaseManager(Device.cpu(), "PyTorch")) {
      var model = new SmallUnet(manager, 2, null);
      model.parameters().forEach((name, array) -> {
        float[] values = array.toFloatArray();
        if (bias != null) {
          java.util.Arrays.fill(values, name.equals("head.bias") ? bias : 0f);
        }
        weights.put(name, new TorchPickle.Tensor(array.getShape().getShape(), values));
      });
    }
    Path path = directory.resolve("fixture-" + bias + ".pt");
    TorchCheckpointFile.write(path, Map.of("architecture", SmallUnet.ARCHITECTURE, "model_state_dict", weights,
        "base_channels", 2, "training_args", Map.of("image_size", 16), "epoch", 3, "decision_threshold", 0.5,
        "license_scope", "non_commercial_research", "model_version", "synthetic"));
    return path;
  }

  private static int infer(Path checkpoint, Path image, Path roi, Path mask, boolean allowed) {
    var args = new java.util.ArrayList<>(java.util.List.of("infer-image", "--model", checkpoint.toString(),
        "--image", image.toString(), "--output-mask", mask.toString()));
    if (roi != null) {
      args.add("--roi-mask");
      args.add(roi.toString());
    }
    if (allowed) {
      args.add("--allow-non-commercial-research");
    }
    return TrainingCli.run(args.toArray(String[]::new));
  }

  private static int export(Path checkpoint, String format, Path output, Path card) {
    return TrainingCli.run(new String[] {"export-model", "--checkpoint", checkpoint.toString(), "--format", format,
        "--output", output.toString(), "--model-card", card.toString(), "--allow-non-commercial-research"});
  }
}
