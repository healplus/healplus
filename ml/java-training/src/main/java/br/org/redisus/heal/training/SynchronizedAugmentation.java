package br.org.redisus.heal.training;

import java.awt.image.BufferedImage;
import java.util.random.RandomGenerator;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/** OpenCV transforms that keep multiclass labels synchronized with RGB pixels. */
public final class SynchronizedAugmentation {
  private SynchronizedAugmentation() {}

  public record Pair(BufferedImage image, byte[][] mask) {}

  public static Pair augment(
      BufferedImage source, byte[][] labels, RandomGenerator rng, boolean allowVerticalFlip) {
    validate(source, labels);
    if (rng == null) throw new IllegalArgumentException("A random source is required.");
    nu.pattern.OpenCV.loadLocally();
    Mat image = rgbMat(source), mask = maskMat(labels);
    try {
      if (rng.nextDouble() < 0.5) {
        flip(image, 1);
        flip(mask, 1);
      }
      if (allowVerticalFlip && rng.nextDouble() < 0.3) {
        flip(image, 0);
        flip(mask, 0);
      }
      if (rng.nextDouble() < 0.6) {
        double angle = rng.nextDouble() * 30.0 - 15.0;
        Mat matrix =
            Imgproc.getRotationMatrix2D(
                new Point(mask.cols() / 2.0, mask.rows() / 2.0), angle, 1.0);
        Mat rotatedImage = new Mat(), rotatedMask = new Mat();
        try {
          Imgproc.warpAffine(
              image,
              rotatedImage,
              matrix,
              image.size(),
              Imgproc.INTER_LINEAR,
              CoreBorder.REFLECT_101,
              new org.opencv.core.Scalar(0));
          Imgproc.warpAffine(
              mask,
              rotatedMask,
              matrix,
              mask.size(),
              Imgproc.INTER_NEAREST,
              CoreBorder.CONSTANT,
              new org.opencv.core.Scalar(0));
          image.release();
          mask.release();
          image = rotatedImage;
          mask = rotatedMask;
          rotatedImage = null;
          rotatedMask = null;
        } finally {
          matrix.release();
          if (rotatedImage != null) rotatedImage.release();
          if (rotatedMask != null) rotatedMask.release();
        }
      }
      if (rng.nextDouble() < 0.7) {
        float alpha = (float) rng.nextDouble(0.90, 1.10), beta = (float) rng.nextDouble(-8.0, 8.0);
        byte[] values = new byte[(int) (image.total() * image.channels())];
        image.get(0, 0, values);
        for (int i = 0; i < values.length; i++) {
          float multiplied = (values[i] & 255) * alpha;
          float value = multiplied + beta;
          values[i] = (byte) (value <= 0 ? 0 : value >= 255 ? 255 : (int) value);
        }
        image.put(0, 0, values);
      }
      if (rng.nextDouble() < 0.4) {
        float saturation = (float) rng.nextDouble(0.94, 1.06);
        Mat hsv = new Mat();
        try {
          Imgproc.cvtColor(image, hsv, Imgproc.COLOR_RGB2HSV);
          byte[] values = new byte[(int) (hsv.total() * hsv.channels())];
          hsv.get(0, 0, values);
          for (int i = 1; i < values.length; i += 3)
            values[i] = (byte) Math.min(255, Math.max(0, (int) ((values[i] & 255) * saturation)));
          hsv.put(0, 0, values);
          Imgproc.cvtColor(hsv, image, Imgproc.COLOR_HSV2RGB);
        } finally {
          hsv.release();
        }
      }
      return new Pair(toImage(image), toMask(mask));
    } finally {
      image.release();
      mask.release();
    }
  }

  public static Pair letterbox(BufferedImage source, byte[][] labels, int size) {
    validate(source, labels);
    if (size <= 0) throw new IllegalArgumentException("Target size must be positive.");
    nu.pattern.OpenCV.loadLocally();
    int h = source.getHeight(), w = source.getWidth();
    double scale = Math.min((double) size / w, (double) size / h);
    int rw = Math.max(1, Math.min(size, (int) Math.rint(w * scale)));
    int rh = Math.max(1, Math.min(size, (int) Math.rint(h * scale)));
    int left = (size - rw) / 2, top = (size - rh) / 2;
    Mat image = rgbMat(source),
        mask = maskMat(labels),
        resizedImage = new Mat(),
        resizedMask = new Mat();
    Mat canvasImage = Mat.zeros(size, size, CvType.CV_8UC3),
        canvasMask = Mat.zeros(size, size, CvType.CV_8UC1);
    try {
      Imgproc.resize(
          image,
          resizedImage,
          new Size(rw, rh),
          0,
          0,
          scale < 1.0 ? Imgproc.INTER_AREA : Imgproc.INTER_LINEAR);
      Imgproc.resize(mask, resizedMask, new Size(rw, rh), 0, 0, Imgproc.INTER_NEAREST);
      Mat imageRegion = canvasImage.submat(top, top + rh, left, left + rw);
      Mat maskRegion = canvasMask.submat(top, top + rh, left, left + rw);
      try {
        resizedImage.copyTo(imageRegion);
        resizedMask.copyTo(maskRegion);
      } finally {
        imageRegion.release();
        maskRegion.release();
      }
      return new Pair(toImage(canvasImage), toMask(canvasMask));
    } finally {
      image.release();
      mask.release();
      resizedImage.release();
      resizedMask.release();
      canvasImage.release();
      canvasMask.release();
    }
  }

  private static final class CoreBorder {
    static final int CONSTANT = org.opencv.core.Core.BORDER_CONSTANT;
    static final int REFLECT_101 = org.opencv.core.Core.BORDER_REFLECT_101;
  }

  private static void flip(Mat mat, int code) {
    Mat out = new Mat();
    org.opencv.core.Core.flip(mat, out, code);
    out.copyTo(mat);
    out.release();
  }

  private static Mat rgbMat(BufferedImage image) {
    int w = image.getWidth(), h = image.getHeight();
    byte[] data = new byte[w * h * 3];
    for (int y = 0, i = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        int p = image.getRGB(x, y);
        data[i++] = (byte) (p >>> 16);
        data[i++] = (byte) (p >>> 8);
        data[i++] = (byte) p;
      }
    Mat mat = new Mat(h, w, CvType.CV_8UC3);
    mat.put(0, 0, data);
    return mat;
  }

  private static Mat maskMat(byte[][] labels) {
    int h = labels.length, w = labels[0].length;
    byte[] data = new byte[h * w];
    for (int y = 0; y < h; y++) System.arraycopy(labels[y], 0, data, y * w, w);
    Mat mat = new Mat(h, w, CvType.CV_8UC1);
    mat.put(0, 0, data);
    return mat;
  }

  private static BufferedImage toImage(Mat mat) {
    int w = mat.cols(), h = mat.rows();
    byte[] data = new byte[w * h * 3];
    mat.get(0, 0, data);
    BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    for (int y = 0, i = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        int r = data[i++] & 255, g = data[i++] & 255, b = data[i++] & 255;
        out.setRGB(x, y, r << 16 | g << 8 | b);
      }
    return out;
  }

  private static byte[][] toMask(Mat mat) {
    int w = mat.cols(), h = mat.rows();
    byte[] data = new byte[w * h];
    mat.get(0, 0, data);
    byte[][] out = new byte[h][w];
    for (int y = 0; y < h; y++) System.arraycopy(data, y * w, out[y], 0, w);
    return out;
  }

  private static void validate(BufferedImage image, byte[][] mask) {
    if (image == null || mask == null || mask.length != image.getHeight() || mask.length == 0)
      throw new IllegalArgumentException("Image and mask dimensions must match.");
    for (byte[] row : mask)
      if (row == null || row.length != image.getWidth())
        throw new IllegalArgumentException("Image and mask dimensions must match.");
  }
}
