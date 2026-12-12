package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MulticlassDatasetAccessTest {
  @TempDir Path temporary;

  @Test
  void preparesAuditedFoldsAndPreservesIndexedIgnorePixels() throws Exception {
    var input = fixture();
    var data =
        MulticlassDatasetAccess.prepare(
            temporary, input.manifest(), input.taxonomy(), input.folds(), 0);
    assertEquals(1, data.training().size());
    assertEquals(1, data.validation().size());
    assertEquals(4, data.classes());
    var pixels = MulticlassDatasetAccess.load(data.training().getFirst());
    assertEquals(255, pixels.mask()[0][0] & 255);
    assertEquals(40, pixels.image().getWidth());
    assertFalse(data.audit().toString().contains("sensitive-patient"));
  }

  @Test
  void blocksProvisionalTaxonomyAndIncompleteOrDuplicateFoldCoverage() throws Exception {
    var input = fixture();
    String approved = Files.readString(input.taxonomy());
    Files.writeString(
        input.taxonomy(), approved.replace("true", "false").replace("approved", "provisional"));
    assertThrows(IOException.class, () -> prepare(input));
    Files.writeString(input.taxonomy(), approved);
    String complete = Files.readString(input.folds());
    Files.writeString(input.folds(), complete.lines().limit(2).reduce("", (a, b) -> a + b + "\n"));
    assertThrows(IOException.class, () -> prepare(input));
    Files.writeString(
        input.folds(), complete + complete.lines().skip(1).findFirst().orElseThrow() + "\n");
    assertThrows(IOException.class, () -> prepare(input));
  }

  @Test
  void blocksPatientLesionAndImageLeakageAcrossFolds() throws Exception {
    var input = fixture();
    String manifest = Files.readString(input.manifest());
    Files.writeString(
        input.manifest(), manifest.replace("sensitive-patient-1", "sensitive-patient-0"));
    assertThrows(IOException.class, () -> prepare(input));
    Files.writeString(
        input.manifest(), manifest.replace("sensitive-lesion-1", "sensitive-lesion-0"));
    assertThrows(IOException.class, () -> prepare(input));
    Files.writeString(input.manifest(), manifest);
    Files.copy(
        temporary.resolve("image0.png"),
        temporary.resolve("image1.png"),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    assertThrows(IOException.class, () -> prepare(input));
  }

  private void prepare(Input input) throws Exception {
    MulticlassDatasetAccess.prepare(
        temporary, input.manifest(), input.taxonomy(), input.folds(), 0);
  }

  private Input fixture() throws Exception {
    Path taxonomy = temporary.resolve("taxonomy.json");
    var classes = new StringBuilder();
    for (int i = 0; i < 4; i++) {
      if (i > 0) classes.append(',');
      classes
          .append("{\"value\":")
          .append(i)
          .append(",\"key\":\"")
          .append(i == 0 ? "background" : "class" + i)
          .append(
              "\",\"label_pt_br\":\"Synthetic\",\"definition\":\"Synthetic"
                  + " only\",\"color_rgb\":[0,0,0]}");
    }
    Files.writeString(
        taxonomy,
        "{\"schema_version\":\"1.0\",\"taxonomy_version\":\"synthetic\",\"status\":\"approved\",\"clinically_validated\":true,\"ignore_index\":255,\"classes\":["
            + classes
            + "]}");
    for (int index = 0; index < 2; index++) {
      var image = new BufferedImage(40, 32, BufferedImage.TYPE_INT_RGB);
      var mask = new BufferedImage(40, 32, BufferedImage.TYPE_BYTE_GRAY);
      var random = new Random(429L + index);
      for (int y = 0; y < 32; y++)
        for (int x = 0; x < 40; x++) {
          image.setRGB(x, y, random.nextInt(1 << 24));
          mask.getRaster().setSample(x, y, 0, x == 0 && y == 0 ? 255 : x % 4);
        }
      ImageIO.write(image, "png", temporary.resolve("image" + index + ".png").toFile());
      ImageIO.write(mask, "png", temporary.resolve("mask" + index + ".png").toFile());
    }
    Path manifest = temporary.resolve("manifest.csv");
    Files.writeString(
        manifest,
        "id,image,mask,patient_id,lesion_id\n"
            + "a,image0.png,mask0.png,sensitive-patient-0,sensitive-lesion-0\n"
            + "b,image1.png,mask1.png,sensitive-patient-1,sensitive-lesion-1\n");
    var samples = MulticlassDatasetAccess.discover(temporary, manifest);
    Path folds = temporary.resolve("folds.csv");
    Files.writeString(
        folds,
        "sample_id,fold\n"
            + samples.get(0).sampleId()
            + ",0\n"
            + samples.get(1).sampleId()
            + ",1\n");
    return new Input(manifest, taxonomy, folds);
  }

  private record Input(Path manifest, Path taxonomy, Path folds) {}
}
