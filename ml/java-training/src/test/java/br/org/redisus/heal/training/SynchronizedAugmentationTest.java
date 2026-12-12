package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class SynchronizedAugmentationTest {
  @Test
  void usesSharedGeometryAndRetainsOnlyValidUnsignedLabels() {
    var image = new BufferedImage(13, 9, BufferedImage.TYPE_INT_RGB);
    byte[][] mask = new byte[9][13];
    for (int y = 0; y < 9; y++)
      for (int x = 0; x < 13; x++) {
        int value = (x * 19 + y * 7) & 255;
        image.setRGB(x, y, value << 16 | value << 8 | value);
        mask[y][x] = (byte) (value % 4 == 0 ? 255 : value % 3);
      }
    var result = SynchronizedAugmentation.augment(image, mask, new SplittableRandom(91), true);
    assertEquals(13, result.image().getWidth());
    assertEquals(9, result.image().getHeight());
    assertNotSame(mask, result.mask());
    for (byte[] row : result.mask())
      for (byte label : row) {
        int value = label & 255;
        assertEquals(true, value == 0 || value == 1 || value == 2 || value == 255);
      }
    var again = SynchronizedAugmentation.augment(image, mask, new SplittableRandom(91), true);
    assertArrayEquals(
        result.image().getRGB(0, 0, 13, 9, null, 0, 13),
        again.image().getRGB(0, 0, 13, 9, null, 0, 13));
    for (int y = 0; y < 9; y++) assertArrayEquals(result.mask()[y], again.mask()[y]);
  }

  @Test
  void appliesAnExactHorizontalFlipToImageAndMaskTogether() {
    var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
    byte[][] mask = new byte[2][3];
    for (int y = 0; y < 2; y++)
      for (int x = 0; x < 3; x++) {
        int value = x + 10 * y;
        image.setRGB(x, y, value << 16 | value << 8 | value);
        mask[y][x] = (byte) value;
      }
    var sequence = new java.util.ArrayDeque<>(java.util.List.of(0.1, 0.9, 0.9, 0.9));
    java.util.random.RandomGenerator rng =
        new java.util.random.RandomGenerator() {
          @Override
          public long nextLong() {
            return 0;
          }

          @Override
          public double nextDouble() {
            return sequence.removeFirst();
          }
        };
    var flipped = SynchronizedAugmentation.augment(image, mask, rng, false);
    for (int y = 0; y < 2; y++)
      for (int x = 0; x < 3; x++) {
        assertEquals(mask[y][2 - x] & 255, flipped.mask()[y][x] & 255);
        assertEquals((flipped.image().getRGB(x, y) >>> 16) & 255, flipped.mask()[y][x] & 255);
      }
  }

  @Test
  void brightnessMatchesPythonFloat32TruncationInsteadOfRounding() {
    var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
    image.setRGB(0, 0, 100 << 16 | 100 << 8 | 100);
    byte[][] mask = {{1}};
    var sequence = new java.util.ArrayDeque<>(java.util.List.of(0.9, 0.9, 0.1, 0.35, 0.60625, 0.9));
    java.util.random.RandomGenerator rng =
        new java.util.random.RandomGenerator() {
          @Override
          public long nextLong() {
            return 0;
          }

          @Override
          public double nextDouble() {
            return sequence.removeFirst();
          }
        };
    var result = SynchronizedAugmentation.augment(image, mask, rng, false);
    assertEquals(98, (result.image().getRGB(0, 0) >>> 16) & 255);
  }

  @Test
  void letterboxKeepsNearestNeighborLabelsAndIgnoreIndex() {
    var image = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
    byte[][] labels = {{0, 1, 2, (byte) 255}, {2, 1, 0, (byte) 255}};
    var boxed = SynchronizedAugmentation.letterbox(image, labels, 8);
    assertEquals(8, boxed.image().getWidth());
    assertEquals(8, boxed.mask().length);
    for (int x = 0; x < 8; x++) assertEquals(0, boxed.mask()[0][x] & 255);
    boolean retainedIgnore = false;
    for (byte[] row : boxed.mask())
      for (byte label : row) {
        int value = label & 255;
        assertEquals(true, value == 0 || value == 1 || value == 2 || value == 255);
        retainedIgnore |= value == 255;
      }
    assertEquals(true, retainedIgnore);
    assertThrows(
        IllegalArgumentException.class, () -> SynchronizedAugmentation.letterbox(image, labels, 0));
  }

  @Test
  void matchesIndependentOpenCvGoldenForAugmentationAndBothResizeDirections() throws Exception {
    var golden =
        TrainingCli.JSON.readTree(
            getClass().getResourceAsStream("/multiclass-augmentation-golden.json"));
    assertEquals(
        "src/training/multiclass_baseline.py, OpenCV 4.9.0", golden.path("reference").asString());
    var draws = doubles(golden.path("draws"));
    var rng =
        new java.util.random.RandomGenerator() {
          @Override
          public long nextLong() {
            return 0;
          }

          @Override
          public double nextDouble() {
            return draws.removeFirst();
          }
        };
    var image = new BufferedImage(7, 5, BufferedImage.TYPE_INT_RGB);
    byte[][] mask = new byte[5][7];
    for (int i = 0; i < 35; i++) {
      int red = (i * 3 * 17) & 255,
          green = ((i * 3 + 1) * 17) & 255,
          blue = ((i * 3 + 2) * 17) & 255;
      image.setRGB(i % 7, i / 7, red << 16 | green << 8 | blue);
      mask[i / 7][i % 7] = (byte) (i == 0 ? 255 : i % 4);
    }
    var augmented = SynchronizedAugmentation.augment(image, mask, rng, true);
    assertPixelsClose(golden.path("image"), augmented.image(), 1);
    assertArrayEquals(ints(golden.path("mask")), flatten(augmented.mask()));
    for (int size : new int[] {3, 8}) {
      var boxed = SynchronizedAugmentation.letterbox(augmented.image(), augmented.mask(), size);
      var expected = golden.path("letterbox").path(Integer.toString(size));
      assertPixelsClose(expected.path("image"), boxed.image(), 1);
      assertArrayEquals(ints(expected.path("mask")), flatten(boxed.mask()));
    }
  }

  private static java.util.ArrayDeque<Double> doubles(tools.jackson.databind.JsonNode node) {
    var values = new java.util.ArrayDeque<Double>();
    for (var value : node) values.add(value.asDouble());
    return values;
  }

  private static int[] ints(tools.jackson.databind.JsonNode node) {
    int[] result = new int[node.size()];
    for (int i = 0; i < result.length; i++) result[i] = node.get(i).asInt();
    return result;
  }

  private static void assertPixelsClose(
      tools.jackson.databind.JsonNode expected, BufferedImage actual, int tolerance) {
    assertEquals(actual.getWidth() * actual.getHeight() * 3, expected.size());
    int index = 0, maximumDifference = 0, differences = 0;
    var examples = new java.util.ArrayList<String>();
    for (int y = 0; y < actual.getHeight(); y++)
      for (int x = 0; x < actual.getWidth(); x++) {
        int rgb = actual.getRGB(x, y);
        int[] channels = {(rgb >>> 16) & 255, (rgb >>> 8) & 255, rgb & 255};
        for (int value : channels) {
          int expectedValue = expected.get(index++).asInt();
          int difference = Math.abs(expectedValue - value);
          maximumDifference = Math.max(maximumDifference, difference);
          if (difference > tolerance) {
            differences++;
            if (examples.size() < 8)
              examples.add(
                  "channel " + (index - 1) + " expected " + expectedValue + " got " + value);
          }
        }
      }
    org.junit.jupiter.api.Assertions.assertTrue(
        differences == 0,
        "RGB max diff="
            + maximumDifference
            + ", outside tolerance="
            + differences
            + "; "
            + examples);
  }

  private static int[] flatten(byte[][] values) {
    int[] result = new int[values.length * values[0].length];
    for (int y = 0; y < values.length; y++)
      for (int x = 0; x < values[y].length; x++)
        result[y * values[y].length + x] = values[y][x] & 255;
    return result;
  }
}
