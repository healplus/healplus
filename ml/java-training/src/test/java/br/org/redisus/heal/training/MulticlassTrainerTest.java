package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MulticlassTrainerTest {
  @TempDir Path temp;

  @Test
  void nativeTrainingWritesMetricsCheckpointAndResumesAdamWAndHistory() throws Exception {
    Path root = Files.createDirectory(temp.resolve("dataset"));
    Path images = Files.createDirectory(root.resolve("images"));
    Path masks = Files.createDirectory(root.resolve("masks"));
    Path manifest = root.resolve("manifest.csv");
    var records = new ArrayList<String>(List.of("id,image_path,mask_path,patient_id,lesion_id"));
    for (int sample = 0; sample < 4; sample++) {
      var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
      var mask = new BufferedImage(32, 32, BufferedImage.TYPE_BYTE_GRAY);
      var random = new Random(8901L + sample);
      for (int y = 0; y < 32; y++)
        for (int x = 0; x < 32; x++) {
          image.setRGB(x, y, random.nextInt(1 << 24));
          mask.getRaster().setSample(x, y, 0, (x + y + sample) % 4);
        }
      String name = "sample-" + sample + ".png";
      ImageIO.write(image, "png", images.resolve(name).toFile());
      ImageIO.write(mask, "png", masks.resolve(name).toFile());
      records.add(
          "sample-"
              + sample
              + ",images/"
              + name
              + ",masks/"
              + name
              + ",patient-"
              + sample
              + ",lesion-"
              + sample);
    }
    Files.write(manifest, records);
    Path taxonomy = temp.resolve("taxonomy.json");
    String taxonomyJson =
        Files.readString(Path.of("../configs/tissue_taxonomy_v0.json"))
            .replace("\"clinically_validated\": false", "\"clinically_validated\": true");
    Files.writeString(taxonomy, taxonomyJson);
    List<MulticlassDatasetAccess.Sample> samples = MulticlassDatasetAccess.discover(root, manifest);
    Path folds = root.resolve("folds.csv");
    var foldRows = new ArrayList<String>(List.of("sample_id,fold"));
    for (int i = 0; i < samples.size(); i++)
      foldRows.add(samples.get(i).sampleId() + "," + (i < 2 ? 0 : 1));
    Files.write(folds, foldRows);

    Path output = temp.resolve("output");
    MulticlassOptions options = options(root, manifest, folds, taxonomy, output, false);
    var first = MulticlassTrainer.run(options, 1);
    assertEquals("paused", first.get("status"));
    var checkpoint = TorchCheckpointFile.read(output.resolve("last_multiclass_unet.pt"));
    assertEquals(0, checkpoint.get("epoch"));
    assertTrue(checkpoint.containsKey("optimizer_state_dict"));
    assertTrue(Files.isRegularFile(output.resolve("history.json")));
    assertFalse(Files.readString(output.resolve("training_metadata.json")).contains("patient-"));

    var resumed = MulticlassTrainer.run(options(root, manifest, folds, taxonomy, output, true));
    assertEquals(3, resumed.get("epochs_completed"));
    assertEquals("completed", resumed.get("status"));
    var finalCheckpoint = TorchCheckpointFile.read(output.resolve("last_multiclass_unet.pt"));
    assertEquals(2, finalCheckpoint.get("epoch"));
    assertEquals(3, ((List<?>) finalCheckpoint.get("history")).size());
    assertTrue(Files.isRegularFile(output.resolve("best_multiclass_unet.pt")));
    assertThrows(
        IOException.class,
        () -> MulticlassTrainer.run(options(root, manifest, folds, taxonomy, output, false)));
    assertThrows(
        IOException.class,
        () -> MulticlassTrainer.run(options(root, manifest, folds, taxonomy, root, false)));

    Path uninterruptedOutput = temp.resolve("uninterrupted");
    MulticlassTrainer.run(options(root, manifest, folds, taxonomy, uninterruptedOutput, false));
    var uninterrupted =
        TorchCheckpointFile.read(uninterruptedOutput.resolve("last_multiclass_unet.pt"));
    compareTensors(
        (Map<?, ?>) finalCheckpoint.get("model_state_dict"),
        (Map<?, ?>) uninterrupted.get("model_state_dict"));
    compareOptimizer(
        (Map<?, ?>) finalCheckpoint.get("optimizer_state_dict"),
        (Map<?, ?>) uninterrupted.get("optimizer_state_dict"));
  }

  @Test
  void provisionalTaxonomyAndInvalidFoldCoverageBlockBeforeTraining() throws Exception {
    Path root = Files.createDirectory(temp.resolve("empty"));
    Path manifest =
        Files.writeString(
            root.resolve("manifest.csv"), "id,image_path,mask_path,patient_id,lesion_id\n");
    Path folds = Files.writeString(root.resolve("folds.csv"), "sample_id,fold\n");
    var options =
        options(
            root,
            manifest,
            folds,
            Path.of("../configs/tissue_taxonomy_v0.json"),
            temp.resolve("blocked"),
            false);
    IOException failure = assertThrows(IOException.class, () -> MulticlassTrainer.run(options));
    assertTrue(failure.getMessage().contains("validação clínica"));
    assertFalse(Files.exists(options.output().resolve("last_multiclass_unet.pt")));
  }

  private MulticlassOptions options(
      Path root, Path manifest, Path folds, Path taxonomy, Path output, boolean resume) {
    return new MulticlassOptions(
        root,
        manifest,
        folds,
        taxonomy,
        output,
        0,
        32,
        4,
        2,
        3,
        3e-4,
        1e-4,
        "cross_entropy_dice",
        .5,
        1,
        1,
        0,
        42,
        "cpu",
        resume,
        false,
        true);
  }

  private static void compareTensors(Map<?, ?> expected, Map<?, ?> actual) {
    assertEquals(expected.keySet(), actual.keySet());
    for (Object key : expected.keySet()) {
      var left = (TorchPickle.Tensor) expected.get(key);
      var right = (TorchPickle.Tensor) actual.get(key);
      assertEquals(
          java.util.Arrays.toString(left.shape()), java.util.Arrays.toString(right.shape()));
      assertEquals(left.values().length, right.values().length);
      for (int i = 0; i < left.values().length; i++)
        assertEquals(left.values()[i], right.values()[i], 0f, "tensor " + key + " index " + i);
    }
  }

  private static void compareOptimizer(Map<?, ?> expected, Map<?, ?> actual) {
    Map<?, ?> expectedState = (Map<?, ?>) expected.get("state"),
        actualState = (Map<?, ?>) actual.get("state");
    assertEquals(expectedState.keySet(), actualState.keySet());
    for (Object key : expectedState.keySet()) {
      Map<?, ?> left = (Map<?, ?>) expectedState.get(key), right = (Map<?, ?>) actualState.get(key);
      assertEquals(
          ((TorchPickle.Tensor) left.get("step")).values()[0],
          ((TorchPickle.Tensor) right.get("step")).values()[0]);
      compareTensors(
          Map.of("first", left.get("exp_avg"), "second", left.get("exp_avg_sq")),
          Map.of("first", right.get("exp_avg"), "second", right.get("exp_avg_sq")));
    }
  }
}
