package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LutsegMaskAdapterTest {
  @TempDir Path temp;

  @Test
  void convertsSourceIdsInBothGrayAndPalettePngWithoutUsingDisplayColors() throws Exception {
    byte[] reverse = new byte[256];
    for (int i = 0; i < reverse.length; i++) {
      reverse[i] = (byte) (255 - i);
    }
    var indexed = new BufferedImage(3, 2, BufferedImage.TYPE_BYTE_INDEXED,
        new IndexColorModel(8, 256, reverse, new byte[256], reverse));
    for (BufferedImage source : new BufferedImage[] {
        new BufferedImage(3, 2, BufferedImage.TYPE_BYTE_GRAY), indexed}) {
      var input = write("input-" + source.getType() + ".png", source, 0, 1, 2, 3, 4, 5);
      byte[] before = Files.readAllBytes(input);
      Path output = temp.resolve("adapted-" + source.getType() + ".png");
      var result = command(input, output, true);
      assertEquals(0, result.code(), result.error());
      var mask = IndexedMask.read(output);
      assertEquals(3, mask.width());
      assertEquals(2, mask.height());
      assertArrayEquals(new byte[] {0, (byte) 255, 2, 1, 3, (byte) 255}, mask.values());
      assertArrayEquals(before, Files.readAllBytes(input));
      var summary = OfflineTools.JSON.readTree(result.output());
      assertEquals(2, summary.path("ignored_pixels").asInt());
      assertTrue(summary.path("research_only").asBoolean());
      assertFalse(result.output().contains(temp.toString()));
    }
  }

  @Test
  void keepsEpitheliumAndOtherOutsideTheAgreementDenominator() throws Exception {
    Path first = write("first.png", new BufferedImage(6, 1, BufferedImage.TYPE_BYTE_GRAY), 0, 1, 2, 3, 4, 5);
    Path second = write("second.png", new BufferedImage(6, 1, BufferedImage.TYPE_BYTE_GRAY), 0, 4, 2, 3, 4, 3);
    assertEquals(0, command(first, temp.resolve("mapped-first.png"), true).code());
    assertEquals(0, command(second, temp.resolve("mapped-second.png"), true).code());
    Path manifest = Files.writeString(temp.resolve("pairs.csv"),
        "sample_id,mask_a,mask_b\nsynthetic,mapped-first.png,mapped-second.png\n");
    var taxonomy = MaskTaxonomy.load(Path.of("..", "..", "..", "ml", "configs", "tissue_taxonomy_v0.json"));
    var result = AnnotationAgreement.evaluate(temp, manifest, taxonomy);
    assertEquals(4, result.summary().validPixels());
    assertEquals(1.0, result.summary().cohenKappa());
    assertFalse(taxonomy.clinicallyValidated());
  }

  @Test
  void requiresOptInAndNeverOverwritesAnExistingPath() throws Exception {
    Path input = write("indexed.png", new BufferedImage(3, 1, BufferedImage.TYPE_BYTE_GRAY), 1, 3, 4);
    Path output = temp.resolve("existing.png");
    var denied = command(input, output, false);
    assertEquals(1, denied.code());
    assertTrue(denied.error().contains("--accept-research-only"));
    assertFalse(Files.exists(output));

    byte[] before = {42};
    Files.write(output, before);
    assertEquals(1, command(input, output, true).code());
    assertArrayEquals(before, Files.readAllBytes(output));
    byte[] original = Files.readAllBytes(input);
    assertEquals(1, command(input, input, true).code());
    assertArrayEquals(original, Files.readAllBytes(input));
  }

  @Test
  void rejectsUnknownBinaryAndRgbMasksWithoutLeavingOutputs() throws Exception {
    Path output = temp.resolve("output.png");
    for (int invalid : new int[] {6, 255}) {
      Path mask = write("invalid-" + invalid + ".png", new BufferedImage(2, 1, BufferedImage.TYPE_BYTE_GRAY),
          0, invalid);
      assertEquals(1, command(mask, output, true).code());
      assertFalse(Files.exists(output));
    }

    var rgb = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
    // Even equal red, green and blue components do not certify an indexed label mask.
    rgb.setRGB(1, 0, 0x030303);
    Path rgbPath = temp.resolve("rgb.png");
    assertTrue(ImageIO.write(rgb, "png", rgbPath.toFile()));
    assertEquals(1, command(rgbPath, output, true).code());
    assertFalse(Files.exists(output));
  }

  @Test
  void rejectsANonPngEvenWithTheExpectedExtension() throws Exception {
    var notPng = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
    Path path = temp.resolve("wrong-image-format.png");
    assertTrue(ImageIO.write(notPng, "jpeg", path.toFile()));
    Path output = temp.resolve("output.png");
    assertEquals(1, command(path, output, true).code());
    assertFalse(Files.exists(output));
  }

  private Path write(String name, BufferedImage image, int... pixels) throws Exception {
    image.getRaster().setSamples(0, 0, image.getWidth(), image.getHeight(), 0, pixels);
    Path path = temp.resolve(name);
    assertTrue(ImageIO.write(image, "png", path.toFile()));
    return path;
  }

  private static Result command(Path input, Path output, boolean accept) {
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    var args = new java.util.ArrayList<>(java.util.List.of(
        "convert-lutseg-mask", "--input", input.toString(), "--output", output.toString()));
    if (accept) {
      args.add("--accept-research-only");
    }
    int exit = OfflineTools.run(args.toArray(String[]::new), new PrintStream(stdout, true, StandardCharsets.UTF_8),
        new PrintStream(stderr, true, StandardCharsets.UTF_8));
    return new Result(exit, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }

  private record Result(int code, String output, String error) {}
}
