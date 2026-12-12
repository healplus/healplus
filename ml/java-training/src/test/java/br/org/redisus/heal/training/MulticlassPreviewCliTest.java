package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MulticlassPreviewCliTest {
  @TempDir Path temporary;

  @Test
  void consentIsRequiredBeforeDatasetReadOrOutputCreation() throws Exception {
    var fixture = fixture(false);
    Path output = temporary.resolve("preview.png");
    assertEquals(2, run(fixture, output, false));
    assertFalse(Files.exists(output));
  }

  @Test
  void previewHelpIsAvailableWithoutDatasetArguments() {
    assertEquals(
        0, MulticlassPreviewCli.run(new String[] {"preview-multiclass-augmentations", "--help"}));
  }

  @Test
  void rejectsUnknownMaskLabelsWithoutProducingPreview() throws Exception {
    var fixture = fixture(true);
    Path output = temporary.resolve("invalid-preview.png");
    assertEquals(2, run(fixture, output, true));
    assertFalse(Files.exists(output));
  }

  @Test
  void generatesTwentyVariantsUsesIgnoreColorAndSafelyReplacesOutput() throws Exception {
    var fixture = fixture(false);
    byte[] sourceImage = Files.readAllBytes(fixture.image());
    byte[] sourceMask = Files.readAllBytes(fixture.mask());
    Path output = temporary.resolve("preview.png");
    Files.write(output, new byte[] {1, 2, 3, 4});

    assertEquals(0, run(fixture, output, true));
    BufferedImage preview = ImageIO.read(output.toFile());
    assertNotNull(preview);
    assertEquals(1024, preview.getWidth());
    assertTrue(preview.getHeight() >= 4 * 256);
    assertTrue(containsIgnoreOverlay(preview), "Preview should blend the taxonomy ignore color.");
    assertEquals(0, run(fixture, output, true));
    assertTrue(ImageIO.read(output.toFile()) != null);
    assertTrue(java.util.Arrays.equals(sourceImage, Files.readAllBytes(fixture.image())));
    assertTrue(java.util.Arrays.equals(sourceMask, Files.readAllBytes(fixture.mask())));
  }

  @Test
  void refusesOutputThatAliasesASourceFile() throws Exception {
    var fixture = fixture(false);
    byte[] sourceImage = Files.readAllBytes(fixture.image());
    assertEquals(2, run(fixture, fixture.image(), true));
    assertTrue(java.util.Arrays.equals(sourceImage, Files.readAllBytes(fixture.image())));
  }

  @Test
  void refusesManifestAndUnselectedDatasetImageAsOutput() throws Exception {
    var fixture = fixture(false);
    byte[] manifestBefore = Files.readAllBytes(fixture.manifest());
    byte[] otherImageBefore = Files.readAllBytes(fixture.otherImage());
    assertEquals(2, run(fixture, fixture.manifest(), true));
    assertEquals(2, run(fixture, fixture.otherImage(), true));
    assertTrue(java.util.Arrays.equals(manifestBefore, Files.readAllBytes(fixture.manifest())));
    assertTrue(java.util.Arrays.equals(otherImageBefore, Files.readAllBytes(fixture.otherImage())));
  }

  private Fixture fixture(boolean unknownLabel) throws Exception {
    Path image = temporary.resolve("wound.png");
    Path mask = temporary.resolve("mask.png");
    Path otherImage = temporary.resolve("other.png");
    Path otherMask = temporary.resolve("other-mask.png");
    Path manifest = temporary.resolve("manifest.json");
    Path taxonomy = temporary.resolve("taxonomy.json");
    BufferedImage pixels = new BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB);
    BufferedImage labels = new BufferedImage(24, 24, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 0; y < 24; y++)
      for (int x = 0; x < 24; x++) {
        pixels.setRGB(x, y, 0);
        labels.getRaster().setSample(x, y, 0, unknownLabel ? 7 : 255);
      }
    ImageIO.write(pixels, "png", image.toFile());
    ImageIO.write(labels, "png", mask.toFile());
    ImageIO.write(pixels, "png", otherImage.toFile());
    ImageIO.write(labels, "png", otherMask.toFile());
    Files.writeString(
        manifest,
        "{\"samples\":[{\"image\":\""
            + image.toString().replace("\\", "/")
            + "\",\"mask\":\""
            + mask.toString().replace("\\", "/")
            + "\"},{\"image\":\""
            + otherImage.toString().replace("\\", "/")
            + "\",\"mask\":\""
            + otherMask.toString().replace("\\", "/")
            + "\"}]}\n");
    Files.writeString(
        taxonomy,
        """
{"schema_version":"1.0","taxonomy_version":"test-v1","status":"provisional",
 "clinically_validated":false,"ignore_index":255,"ignore_color_rgb":[200,10,40],
 "classes":[
  {"value":0,"key":"background","label_pt_br":"Fundo","trainable":true,"color_rgb":[0,0,0],"definition":"Fundo"},
  {"value":1,"key":"tissue","label_pt_br":"Tecido","trainable":true,"color_rgb":[20,100,30],"definition":"Tecido"}
 ]}
""");
    return new Fixture(image, mask, otherImage, manifest, taxonomy);
  }

  private int run(Fixture fixture, Path output, boolean consent) {
    var args =
        new java.util.ArrayList<String>(
            java.util.List.of(
                "preview-multiclass-augmentations",
                "--dataset-root",
                temporary.toString(),
                "--manifest",
                fixture.manifest().toString(),
                "--taxonomy",
                fixture.taxonomy().toString(),
                "--output",
                output.toString(),
                "--image-size",
                "32"));
    if (consent) args.add("--allow-local-clinical-previews");
    return MulticlassPreviewCli.run(args.toArray(String[]::new));
  }

  private static boolean containsIgnoreOverlay(BufferedImage image) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) {
        int pixel = image.getRGB(x, y);
        int red = (pixel >>> 16) & 255, green = (pixel >>> 8) & 255, blue = pixel & 255;
        if (red >= 88 && red <= 100 && green >= 2 && green <= 12 && blue >= 14 && blue <= 26)
          return true;
      }
    return false;
  }

  private record Fixture(Path image, Path mask, Path otherImage, Path manifest, Path taxonomy) {}
}
