package br.org.redisus.heal.offline;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.util.function.DoubleUnaryOperator;

final class GrayResampling {
  private static final long MAX_INTERMEDIATE_PIXELS = 40_000_000;
  private static final int FRACTION_BITS = 22;
  private static final int SCALE = 1 << FRACTION_BITS;

  private GrayResampling() {}

  static long differenceHash(BufferedImage image) throws IOException {
    byte[] resized = separable(image, 9, 8, 3, x -> sinc(x) * sinc(x / 3));
    long hash = 0;
    for (int offset = 0; offset < resized.length; offset += 9) {
      for (int x = offset; x < offset + 8; x++) {
        boolean brighter = Byte.toUnsignedInt(resized[x + 1]) > Byte.toUnsignedInt(resized[x]);
        hash = (hash << 1) | (brighter ? 1 : 0);
      }
    }
    return hash;
  }

  static byte[] prediction(BufferedImage image, int width, int height) throws IOException {
    if (image.getColorModel() instanceof IndexColorModel) {
      byte[] resized = new byte[width * height];
      for (int y = 0; y < height; y++) {
        int sourceY = (int) ((y + 0.5) * image.getHeight() / height);
        for (int x = 0; x < width; x++) {
          int sourceX = (int) ((x + 0.5) * image.getWidth() / width);
          resized[y * width + x] = (byte) DatasetImages.luminance(image, sourceX, sourceY);
        }
      }
      return resized;
    }
    return separable(image, width, height, 2, GrayResampling::bicubic);
  }

  private static byte[] separable(BufferedImage image, int width, int height, int radius,
      DoubleUnaryOperator filter) throws IOException {
    int lostRows = image.getHeight() - height;
    int lostColumns = image.getWidth() - width;
    boolean verticalFirst = lostRows > 0 && lostRows > 2 * lostColumns;
    if (verticalFirst) {
      return resize(image.getHeight(), image.getWidth(), height, width, radius, filter,
          (x, y) -> DatasetImages.luminance(image, y, x), true);
    }
    return resize(image.getWidth(), image.getHeight(), width, height, radius, filter,
        (x, y) -> DatasetImages.luminance(image, x, y), false);
  }

  private static byte[] resize(int sourceWidth, int sourceHeight, int width, int height, int radius,
      DoubleUnaryOperator filter, GrayPixel sample, boolean transposed) throws IOException {
    if ((long) width * sourceHeight > MAX_INTERMEDIATE_PIXELS) {
      throw new IOException("image_limit");
    }
    var horizontal = taps(sourceWidth, width, radius, filter);
    var vertical = taps(sourceHeight, height, radius, filter);
    var intermediate = new byte[sourceHeight * width];
    for (int y = 0; y < sourceHeight; y++) {
      for (int x = 0; x < width; x++) {
        Taps taps = horizontal[x];
        long sum = SCALE / 2;
        for (int i = 0; i < taps.weights().length; i++) {
          sum += sample.value(taps.start() + i, y) * taps.weights()[i];
        }
        intermediate[y * width + x] = roundedByte(sum);
      }
    }
    if (!transposed && sourceHeight == height) {
      return intermediate;
    }
    var resized = new byte[height * width];
    for (int y = 0; y < height; y++) {
      Taps taps = vertical[y];
      for (int x = 0; x < width; x++) {
        long sum = SCALE / 2;
        for (int i = 0; i < taps.weights().length; i++) {
          sum += Byte.toUnsignedInt(intermediate[(taps.start() + i) * width + x]) * taps.weights()[i];
        }
        int index = transposed ? x * height + y : y * width + x;
        resized[index] = roundedByte(sum);
      }
    }
    return resized;
  }

  private static Taps[] taps(int from, int to, int radius, DoubleUnaryOperator filter) {
    var taps = new Taps[to];
    double scale = (double) from / to;
    double spread = Math.max(1, scale);
    double support = radius * spread;
    for (int target = 0; target < to; target++) {
      if (from == to) {
        taps[target] = new Taps(target, new int[] {SCALE});
        continue;
      }
      double center = (target + 0.5) * scale - 0.5;
      int first = Math.max(0, (int) Math.ceil(center - support));
      int end = Math.min(from - 1, (int) Math.floor(center + support));
      double[] weights = new double[end - first + 1];
      double total = 0;
      for (int i = 0; i < weights.length; i++) {
        weights[i] = filter.applyAsDouble((first + i - center) / spread);
        total += weights[i];
      }
      // Round the normalized coefficients before applying each pass, as in the original 8-bit filter.
      int[] fixed = new int[weights.length];
      for (int i = 0; i < weights.length; i++) {
        double normalized = weights[i] / total * SCALE;
        fixed[i] = (int) Math.copySign(Math.floor(Math.abs(normalized) + 0.5), normalized);
      }
      taps[target] = new Taps(first, fixed);
    }
    return taps;
  }

  private static double sinc(double x) {
    return x == 0 ? 1 : Math.sin(Math.PI * x) / (Math.PI * x);
  }

  private static double bicubic(double offset) {
    double x = Math.abs(offset);
    if (x < 1) {
      return ((1.5 * x - 2.5) * x) * x + 1;
    }
    return x < 2 ? ((-0.5 * x + 2.5) * x - 4) * x + 2 : 0;
  }

  private static byte roundedByte(long value) {
    return (byte) Math.clamp(value >> FRACTION_BITS, 0, 255);
  }

  private record Taps(int start, int[] weights) {}

  @FunctionalInterface
  private interface GrayPixel {
    int value(int x, int y);
  }
}
