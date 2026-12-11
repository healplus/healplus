package br.org.redisus.heal.training;

import java.awt.AlphaComposite;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.Random;

final class TrainingImages {
  private static final int PRECISION = 22;
  private static final int UNIT = 1 << PRECISION;

  private TrainingImages() {}

  static TrainingExperiment.Batch batch(List<ImageManifest.Sample> samples, int size, Random augment) throws IOException {
    int plane = size * size;
    float[] images = new float[samples.size() * plane * 3];
    float[] masks = new float[samples.size() * plane];

    for (int i = 0; i < samples.size(); i++) {
      var sample = samples.get(i);
      BufferedImage original = sample.imagePixels();
      int width = original.getWidth();
      int height = original.getHeight();
      BufferedImage rawMask = sample.maskPixels();
      if (width != rawMask.getWidth() || height != rawMask.getHeight()) {
        throw new IOException("A imagem e a máscara não têm o mesmo tamanho.");
      }
      BufferedImage image = rgb(original);
      BufferedImage mask = gray(rawMask);
      if (augment != null) {
        boolean horizontal = augment.nextDouble() < 0.5;
        boolean vertical = augment.nextDouble() < 0.5;
        if (horizontal || vertical) {
          var flip = new AffineTransform(horizontal ? -1 : 1, 0, 0, vertical ? -1 : 1,
              horizontal ? width : 0, vertical ? height : 0);
          image = transform(image, flip, false);
          mask = transform(mask, flip, false);
        }
        if (augment.nextDouble() < 0.6) {
          double angle = Math.toRadians(15 - 30 * augment.nextDouble());
          var rotation = AffineTransform.getRotateInstance(angle, width / 2.0, height / 2.0);
          image = transform(image, rotation, true);
          mask = transform(mask, rotation, false);
        }
        colorJitter(image, augment);
      }

      Frame frame = placeImage(image, size, images, i * 3 * plane);
      var raster = mask.getRaster();
      for (int y = 0; y < frame.height(); y++) {
        int sourceY = (int) ((y + 0.5) * height / frame.height());
        for (int x = 0; x < frame.width(); x++) {
          int sourceX = (int) ((x + 0.5) * width / frame.width());
          int target = (y + frame.top()) * size + x + frame.left();
          masks[i * plane + target] = raster.getSample(sourceX, sourceY, 0) > 0 ? 1 : 0;
        }
      }
    }
    return new TrainingExperiment.Batch(samples.size(), images, masks);
  }

  static Frame placeImage(BufferedImage image, int size, float[] target, int offset) {
    int width = image.getWidth();
    int height = image.getHeight();
    double scale = Math.min((double) size / width, (double) size / height);
    int outWidth = Math.clamp((int) Math.rint(width * scale), 1, size);
    int outHeight = Math.clamp((int) Math.rint(height * scale), 1, size);
    int left = (size - outWidth) / 2;
    int top = (size - outHeight) / 2;
    int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
    boolean verticalFirst = height - outHeight > 0 && height - outHeight > 2 * (width - outWidth);
    if (verticalFirst) {
      pixels = axis(axis(pixels, width, height, outHeight, false), width, outHeight, outWidth, true);
    } else {
      pixels = axis(axis(pixels, width, height, outWidth, true), outWidth, height, outHeight, false);
    }
    int plane = size * size;
    for (int y = 0; y < outHeight; y++) {
      for (int x = 0; x < outWidth; x++) {
        int index = offset + (y + top) * size + x + left;
        int pixel = pixels[y * outWidth + x];
        for (int c = 0; c < 3; c++) {
          target[c * plane + index] = ((pixel >>> ((2 - c) * 8)) & 255) / 255f;
        }
      }
    }
    return new Frame(outWidth, outHeight, left, top);
  }

  record Frame(int width, int height, int left, int top) {}

  private static int[] axis(int[] source, int width, int height, int target, boolean horizontal) {
    int original = horizontal ? width : height;
    if (original == target) {
      return source;
    }
    int other = horizontal ? height : width;
    int[] result = new int[other * target];
    double stride = (double) original / target;
    double support = Math.max(1, stride);
    for (int pos = 0; pos < target; pos++) {
      double center = (pos + 0.5) * stride - 0.5;
      int start = Math.max(0, (int) Math.ceil(center - support));
      int end = Math.min(original - 1, (int) Math.floor(center + support));
      double[] weights = new double[end - start + 1];
      double sum = 0;
      for (int i = 0; i < weights.length; i++) {
        weights[i] = Math.max(0, 1 - Math.abs((i + start - center) / support));
        sum += weights[i];
      }
      int[] fixed = new int[weights.length];
      for (int i = 0; i < fixed.length; i++) {
        fixed[i] = (int) Math.round(weights[i] * UNIT / sum);
      }
      for (int row = 0; row < other; row++) {
        int red = UNIT / 2;
        int green = UNIT / 2;
        int blue = UNIT / 2;
        for (int i = 0; i < fixed.length; i++) {
          int from = horizontal ? row * width + start + i : (start + i) * width + row;
          int pixel = source[from];
          red += ((pixel >>> 16) & 255) * fixed[i];
          green += ((pixel >>> 8) & 255) * fixed[i];
          blue += (pixel & 255) * fixed[i];
        }
        int to = horizontal ? row * target + pos : pos * width + row;
        result[to] = (Math.min(255, red >> PRECISION) << 16)
            | (Math.min(255, green >> PRECISION) << 8) | Math.min(255, blue >> PRECISION);
      }
    }
    return result;
  }

  private static BufferedImage transform(BufferedImage original, AffineTransform transform, boolean bilinear) {
    var target = new BufferedImage(original.getWidth(), original.getHeight(), original.getType());
    var surface = target.createGraphics();
    try {
      surface.setComposite(AlphaComposite.Src);
      surface.setRenderingHint(RenderingHints.KEY_INTERPOLATION, bilinear
          ? RenderingHints.VALUE_INTERPOLATION_BILINEAR : RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
      surface.drawImage(original, transform, null);
    } finally {
      surface.dispose();
    }
    return target;
  }

  private static BufferedImage rgb(BufferedImage original) {
    if (original.getType() == BufferedImage.TYPE_INT_RGB) {
      return original;
    }
    int width = original.getWidth();
    int height = original.getHeight();
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < height; y++) {
      int[] row = original.getRGB(0, y, width, 1, null, 0, width);
      image.setRGB(0, y, width, 1, row, 0, width);
    }
    return image;
  }

  private static BufferedImage gray(BufferedImage original) {
    var image = new BufferedImage(original.getWidth(), original.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
    var target = image.getRaster();
    for (int y = 0; y < original.getHeight(); y++) {
      for (int x = 0; x < original.getWidth(); x++) {
        target.setSample(x, y, 0, ImageManifest.maskValue(original, x, y));
      }
    }
    return image;
  }

  private static void colorJitter(BufferedImage image, Random random) {
    double brightness = 0.88 + 0.24 * random.nextDouble();
    double contrast = 0.88 + 0.24 * random.nextDouble();
    double saturation = 0.94 + 0.12 * random.nextDouble();
    int[] pixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
    long sum = 0;
    for (int i = 0; i < pixels.length; i++) {
      int pixel = pixels[i];
      pixels[i] = blend(pixel, 0, brightness);
      sum += ImageManifest.luminance(pixels[i]);
    }
    int mean = (int) Math.round((double) sum / pixels.length);
    for (int i = 0; i < pixels.length; i++) {
      int contrasted = blend(pixels[i], mean, contrast);
      pixels[i] = blend(contrasted, ImageManifest.luminance(contrasted), saturation);
    }
  }

  private static int blend(int value, int gray, double factor) {
    int red = Math.clamp((int) (gray + factor * (((value >>> 16) & 255) - gray)), 0, 255);
    int green = Math.clamp((int) (gray + factor * (((value >>> 8) & 255) - gray)), 0, 255);
    int blue = Math.clamp((int) (gray + factor * ((value & 255) - gray)), 0, 255);
    return (red << 16) | (green << 8) | blue;
  }
}
