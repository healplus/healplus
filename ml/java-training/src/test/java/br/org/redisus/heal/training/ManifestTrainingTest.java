package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ManifestTrainingTest {
  @TempDir Path temporary;

  @Test
  void resumesTheModelAndMomentsExactlyAcrossTwoRuns() throws Exception {
    var inputs = inputs();
    var uninterrupted = temporary.resolve("uninterrupted");
    var resumed = temporary.resolve("resumed");
    assertEquals(0, run(inputs, uninterrupted, 2));
    assertEquals(0, run(inputs, resumed, 1));
    var initial = ManifestCheckpoint.load(resumed.resolve(ManifestTrainer.LAST), 2);
    assertEquals(1, initial.epoch());
    assertEquals(1, initial.optimizerSteps());
    assertEquals(0, run(inputs, resumed, 2, "--resume"));
    var expected = ManifestCheckpoint.load(uninterrupted.resolve(ManifestTrainer.LAST), 2);
    var actual = ManifestCheckpoint.load(resumed.resolve(ManifestTrainer.LAST), 2);
    assertEquals(expected.bestEpoch(), actual.bestEpoch());
    assertEquals(2, actual.optimizerSteps());
    assertEquals(2, actual.history().size());
    for (String name : expected.tensors().keySet()) {
      assertArrayEquals(expected.tensors().get(name).values(), actual.tensors().get(name).values());
      assertArrayEquals(expected.moments().get(name).first().values(), actual.moments().get(name).first().values());
      assertArrayEquals(expected.moments().get(name).second().values(), actual.moments().get(name).second().values());
    }
    assertTrue(Files.isRegularFile(resumed.resolve(ManifestTrainer.BEST)));
    assertEquals(2, TrainingCli.JSON.readTree(resumed.resolve("history.json").toFile()).size());
    assertFalse(Files.readString(resumed.resolve("training_plan.json")).contains("source-id"));
    var state = TorchCheckpointFile.read(resumed.resolve(ManifestTrainer.LAST));
    assertEquals("not_declared", state.get("dataset"));
    assertEquals(Map.of(), state.get("dataset_provenance"));
    assertEquals("small-unet-epoch-2", state.get("model_version"));
    assertEquals(DatasetProvenance.RESEARCH_SCOPE, state.get("license_scope"));
  }

  @Test
  void refusesCrossSplitImagesAndAPreviousOutputWithoutExplicitResume() throws Exception {
    var inputs = inputs();
    Path normal = temporary.resolve("normal");
    assertEquals(0, run(inputs, normal, 1));
    var original = Files.readAllBytes(normal.resolve(ManifestTrainer.LAST));
    assertEquals(1, run(inputs, normal, 2));
    assertArrayEquals(original, Files.readAllBytes(normal.resolve(ManifestTrainer.LAST)));

    Path leaked = temporary.resolve("leaked");
    assertEquals(1, run(List.of(inputs.getFirst(), inputs.getFirst()), leaked, 1, "--dry-run"));
    var split = TrainingCli.JSON.readTree(leaked.resolve("training_plan.json").toFile()).path("split_audit");
    assertEquals(1, split.path("exact_overlap_count").asInt());
    assertFalse(Files.exists(leaked.resolve(ManifestTrainer.LAST)));
  }

  @Test
  void dryRunAuditsHashesAndResumeRejectsChangedDatasetContents() throws Exception {
    var inputs = inputs();
    Path output = temporary.resolve("audit");
    assertEquals(0, run(inputs, output, 1, "--dry-run"));
    assertFalse(Files.exists(output.resolve(ManifestTrainer.LAST)));
    assertEquals(0, run(inputs, output, 1));
    var original = Files.readAllBytes(output.resolve(ManifestTrainer.LAST));
    writeMask(temporary.resolve("mask-0.png"), 7);
    assertEquals(1, run(inputs, output, 2, "--resume"));
    assertArrayEquals(original, Files.readAllBytes(output.resolve(ManifestTrainer.LAST)));

    Path bad = temporary.resolve("bad.jsonl");
    Files.writeString(bad, TrainingCli.JSON.writeValueAsString(Map.of("image", temporary.resolve("image-0.png").toString(),
        "mask", temporary.resolve("mask-0.png").toString(), "image_sha256", "0".repeat(64))));
    Path rejected = temporary.resolve("bad-hash");
    assertEquals(1, run(List.of(bad, inputs.getLast()), rejected, 1, "--dry-run"));
    assertEquals(1, TrainingCli.JSON.readTree(rejected.resolve("training_plan.json").toFile())
        .at("/train_audit/invalid_files").asInt());
  }

  @Test
  void writesADataOnlyPyTorchArchiveWithNamedTensorsAndScalarMoments() throws Exception {
    Path checkpoint = temporary.resolve("fixture.pt");
    var weights = new TorchPickle.Tensor(new long[] {2, 2}, new float[] {1f, 2f, 3f, 4f});
    var steps = new TorchPickle.Tensor(new long[0], new float[] {5});
    TorchCheckpointFile.write(checkpoint, Map.of("model_state_dict", Map.of("layer.weight", weights), "step", steps));
    var state = TorchCheckpointFile.read(checkpoint);
    var layer = (TorchPickle.Tensor) ((Map<?, ?>) state.get("model_state_dict")).get("layer.weight");
    assertArrayEquals(weights.shape(), layer.shape());
    assertArrayEquals(weights.values(), layer.values());
    assertEquals(0, ((TorchPickle.Tensor) state.get("step")).shape().length);
    assertThrows(IOException.class, () -> TorchPickle.read(new byte[] {(byte) 0x80, 4, '}'}, (key, count) -> new float[count]));
  }

  @Test
  void recordsTheExistingDatasetDeclarationWhileKeepingTheExperimentalScope() throws Exception {
    var inputs = inputs();
    for (Path manifest : inputs) {
      declare(manifest, Map.of("dataset", "CO2Wounds-V2",
          "license", "CC BY-NC 3.0 on Mendeley v2; authors' GitHub states CC BY-NC-ND",
          "dataset_doi", "10.17632/s2w7rjwz49.2"));
    }
    Path output = temporary.resolve("declared");
    assertEquals(0, run(inputs, output, 1));
    var finalMetrics = TrainingCli.JSON.readTree(output.resolve("final_metrics.json").toFile());
    assertEquals("CO2Wounds-V2", finalMetrics.path("dataset").asString());
    assertEquals("10.17632/s2w7rjwz49.2", finalMetrics.at("/dataset_provenance/dataset_doi").asString());
    var checkpoint = TorchCheckpointFile.read(output.resolve(ManifestTrainer.LAST));
    assertEquals(DatasetProvenance.RESEARCH_SCOPE, checkpoint.get("license_scope"));
    var declaration = (Map<?, ?>) checkpoint.get("dataset_provenance");
    assertEquals("CO2Wounds-V2", declaration.get("dataset"));
    assertTrue(((String) declaration.get("license")).contains("CC BY-NC-ND"));
    assertEquals(0, run(inputs, output, 2, "--resume"));
  }

  @Test
  void bindsDeclaredProvenanceToResumeAndRejectsConflicts() throws Exception {
    var inputs = inputs();
    Path output = temporary.resolve("declared-by-cli");
    assertEquals(0, run(inputs, output, 1, "--dataset-name", "Synthetic", "--dataset-version", "v1",
        "--dataset-license", "local fixtures"));
    var plan = Files.readAllBytes(output.resolve("training_plan.json"));
    var original = Files.readAllBytes(output.resolve(ManifestTrainer.LAST));
    assertEquals(1, run(inputs, output, 2, "--resume", "--dataset-name", "Synthetic",
        "--dataset-version", "v2", "--dataset-license", "local fixtures"));
    assertArrayEquals(original, Files.readAllBytes(output.resolve(ManifestTrainer.LAST)));
    assertArrayEquals(plan, Files.readAllBytes(output.resolve("training_plan.json")));
    declare(inputs.getFirst(), Map.of("dataset", "Fixture A"));
    assertEquals(1, run(inputs, temporary.resolve("partial"), 1, "--dry-run"));
    declare(inputs.getLast(), Map.of("dataset", "Fixture B"));
    assertEquals(1, run(inputs, temporary.resolve("conflicting"), 1, "--dry-run", "--dataset-name", "Fixture A"));
  }

  @Test
  void neverRelabelsLegacyWeightsOrResumesWithoutBothFingerprints() throws Exception {
    var inputs = inputs();
    Path output = temporary.resolve("legacy");
    assertEquals(0, run(inputs, output, 1));
    Path saved = output.resolve(ManifestTrainer.LAST);
    var legacy = new java.util.LinkedHashMap<String, Object>();
    TorchCheckpointFile.read(saved).forEach((key, value) -> legacy.put((String) key, value));
    legacy.remove("dataset_provenance");
    legacy.put("dataset", "CO2Wounds-V2");
    TorchCheckpointFile.write(saved, legacy);
    assertEquals(1, run(inputs, output, 2, "--resume", "--dataset-name", "Synthetic"));
    assertEquals(0, run(inputs, output, 2, "--resume"));
    assertEquals("not_declared", TorchCheckpointFile.read(saved).get("dataset"));

    legacy.remove("validation_fingerprint");
    TorchCheckpointFile.write(saved, legacy);
    assertEquals(1, run(inputs, output, 3, "--resume"));
  }

  private static void declare(Path manifest, Map<String, String> declaration) throws IOException {
    var row = TrainingCli.JSON.readTree(manifest.toFile());
    var output = new java.util.LinkedHashMap<String, String>(declaration);
    for (String name : List.of("id", "image", "mask")) {
      output.put(name, row.path(name).asString());
    }
    Files.writeString(manifest, TrainingCli.JSON.writeValueAsString(output));
  }

  private List<Path> inputs() throws IOException {
    var manifests = new ArrayList<Path>();
    for (int i = 0; i < 2; i++) {
      Path image = temporary.resolve("image-" + i + ".png");
      Path mask = temporary.resolve("mask-" + i + ".png");
      var pixels = new BufferedImage(23, 13, BufferedImage.TYPE_INT_RGB);
      for (int y = 0; y < pixels.getHeight(); y++) {
        for (int x = 0; x < pixels.getWidth(); x++) {
          pixels.setRGB(x, y, (x * 54113 + y * 724021 + i * 31) & 0xffffff);
        }
      }
      ImageIO.write(pixels, "png", image.toFile());
      writeMask(mask, 4 + i);
      Path manifest = temporary.resolve("split-" + i + ".jsonl");
      Files.writeString(manifest, TrainingCli.JSON.writeValueAsString(
          Map.of("id", "source-id-" + i, "image", image.toString(), "mask", mask.toString())));
      manifests.add(manifest);
    }
    return manifests;
  }

  private static void writeMask(Path output, int start) throws IOException {
    var mask = new BufferedImage(23, 13, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 3; y < 10; y++) {
      for (int x = start; x < start + 10; x++) {
        mask.getRaster().setSample(x, y, 0, 255);
      }
    }
    ImageIO.write(mask, "png", output.toFile());
  }

  private static int run(List<Path> inputs, Path output, int epochs, String... additional) {
    var args = new ArrayList<>(List.of("train-manifest", "--accept-experimental-non-commercial-use",
        "--train-manifest", inputs.getFirst().toString(), "--val-manifest", inputs.getLast().toString(),
        "--output-dir", output.toString(), "--image-size", "16", "--batch-size", "1", "--base-channels", "2",
        "--epochs", Integer.toString(epochs), "--strict-audit"));
    args.addAll(List.of(additional));
    return TrainingCli.run(args.toArray(String[]::new));
  }
}
