package br.org.redisus.heal.ml.quality;

import br.org.redisus.heal.ml.quality.QualityAssessment.Finding;
import br.org.redisus.heal.ml.quality.QualityAssessment.Severity;
import br.org.redisus.heal.ml.quality.QualityAssessment.Status;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Port of {@code src/image_quality/assessment.py} ({@value #ALGORITHM_VERSION}).
 *
 * <p>The thresholds were tuned on OpenCV's operations, so the same OpenCV calls are used here and
 * NumPy's reductions (linear percentiles, {@code array_split} tiles, median) are reproduced
 * exactly. {@code QualityParityTest} checks metrics and decisions against fixtures produced by the
 * Python implementation. Thresholds still await external calibration.
 */
public final class ImageQualityAssessor {

  public static final String ALGORITHM_VERSION = "healplus-iqa-1.0.0";

  static final int MIN_SHORT_SIDE = 480;
  static final int MIN_LONG_SIDE = 640;
  static final int ANALYSIS_LONG_SIDE = 1024;
  static final double MIN_SHARPNESS = 45.0;
  static final double REVIEW_SHARPNESS = 90.0;
  static final double MIN_BRIGHTNESS = 35.0;
  static final double MAX_BRIGHTNESS = 220.0;
  static final double MAX_DARK_FRACTION = 0.35;
  static final double MAX_BRIGHT_FRACTION = 0.20;
  static final double MIN_CONTRAST = 25.0;
  static final double MAX_GLARE_FRACTION = 0.05;
  static final double MAX_LIGHTING_SPREAD = 0.35;
  static final double MAX_NOISE = 12.0;

  public QualityAssessment assess(JpegDecoder.DecodedImage image) {
    OpenCvRuntime.load();
    List<Mat> owned = new ArrayList<>();
    try {
      Mat bgr = image.bgr();
      double scale = Math.min(1.0, (double) ANALYSIS_LONG_SIDE / Math.max(image.width(), image.height()));
      if (scale < 1) {
        Mat resized = track(owned, new Mat());
        // Python's round() is half-to-even, as Math.rint.
        Size size = new Size(
            Math.max(1, Math.rint(image.width() * scale)), Math.max(1, Math.rint(image.height() * scale)));
        Imgproc.resize(bgr, resized, size, 0, 0, Imgproc.INTER_AREA);
        bgr = resized;
      }
      Mat gray = track(owned, new Mat());
      Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
      Mat smoothed = track(owned, new Mat());
      Imgproc.GaussianBlur(gray, smoothed, new Size(3, 3), 0.5);
      Mat hsv = track(owned, new Mat());
      Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV);
      Mat median = track(owned, new Mat());
      Imgproc.medianBlur(gray, median, 3);
      Mat residual = track(owned, new Mat());
      Core.absdiff(gray, median, residual);
      Mat gx = track(owned, new Mat());
      Mat gy = track(owned, new Mat());
      Imgproc.Sobel(smoothed, gx, CvType.CV_32F, 1, 0);
      Imgproc.Sobel(smoothed, gy, CvType.CV_32F, 0, 1);
      Mat gradient = track(owned, new Mat());
      Core.magnitude(gx, gy, gradient);
      Mat laplacian = track(owned, new Mat());
      Imgproc.Laplacian(smoothed, laplacian, CvType.CV_64F);

      int rows = gray.rows();
      int cols = gray.cols();
      int total = rows * cols;
      byte[] grayPixels = new byte[total];
      gray.get(0, 0, grayPixels);
      byte[] residualPixels = new byte[total];
      residual.get(0, 0, residualPixels);
      float[] gradientValues = new float[total];
      gradient.get(0, 0, gradientValues);
      byte[] hsvPixels = new byte[total * 3];
      hsv.get(0, 0, hsvPixels);

      long[] grayHistogram = new long[256];
      long dark = 0;
      long bright = 0;
      long glare = 0;
      double graySum = 0;
      for (int i = 0; i < total; i++) {
        int value = grayPixels[i] & 0xFF;
        grayHistogram[value]++;
        graySum += value;
        if (value <= 15) {
          dark++;
        }
        if (value >= 245) {
          bright++;
        }
        int saturation = hsvPixels[i * 3 + 1] & 0xFF;
        int brightness = hsvPixels[i * 3 + 2] & 0xFF;
        if (brightness >= 245 && saturation <= 30) {
          glare++;
        }
      }

      // Noise: median residual over the lower-gradient half, to keep edges out of the estimate.
      float[] sortedGradient = gradientValues.clone();
      Arrays.sort(sortedGradient);
      float gradientCut = (float) percentile(sortedGradient, 50);
      long[] residualHistogram = new long[256];
      long lowGradient = 0;
      for (int i = 0; i < total; i++) {
        if (gradientValues[i] <= gradientCut) {
          residualHistogram[residualPixels[i] & 0xFF]++;
          lowGradient++;
        }
      }

      MatOfDouble mean = new MatOfDouble();
      MatOfDouble deviation = new MatOfDouble();
      Core.meanStdDev(laplacian, mean, deviation);
      double sharpnessDeviation = deviation.get(0, 0)[0];
      mean.release();
      deviation.release();

      List<Double> tileMeans = tileMeans(grayPixels, rows, cols);
      double width = image.width();
      double height = image.height();

      Map<String, Double> metrics = new LinkedHashMap<>();
      metrics.put("width", width);
      metrics.put("height", height);
      metrics.put("analysis-width", (double) cols);
      metrics.put("analysis-height", (double) rows);
      metrics.put("sharpness", sharpnessDeviation * sharpnessDeviation);
      metrics.put("brightness", graySum / total);
      metrics.put("dark-fraction", (double) dark / total);
      metrics.put("bright-fraction", (double) bright / total);
      metrics.put("contrast", histogramPercentile(grayHistogram, total, 95) - histogramPercentile(grayHistogram, total, 5));
      metrics.put("glare-fraction", (double) glare / total);
      metrics.put("lighting-spread", (Collections.max(tileMeans) - Collections.min(tileMeans)) / 255.0);
      metrics.put("noise", histogramMedian(residualHistogram, lowGradient));

      List<Finding> findings = findings(image, metrics);
      Status status = findings.stream().anyMatch(f -> f.severity() == Severity.ERROR)
          ? Status.REJECTED
          : findings.isEmpty() ? Status.ACCEPTED : Status.INDETERMINATE;
      metrics.replaceAll((key, value) -> Math.round(value * 1e6) / 1e6);
      return new QualityAssessment(status, Collections.unmodifiableMap(metrics), List.copyOf(findings));
    } finally {
      owned.forEach(Mat::release);
    }
  }

  private static List<Finding> findings(JpegDecoder.DecodedImage image, Map<String, Double> m) {
    List<Finding> findings = new ArrayList<>();
    int shortSide = Math.min(image.width(), image.height());
    int longSide = Math.max(image.width(), image.height());
    double sharpness = m.get("sharpness");
    flag(findings, shortSide < MIN_SHORT_SIDE || longSide < MIN_LONG_SIDE, "low-resolution", Severity.ERROR,
        "Capture novamente com pelo menos 640 × 480 pixels, sem ampliar artificialmente.");
    flag(findings, sharpness < MIN_SHARPNESS, "blur", Severity.ERROR,
        "Estabilize a câmera e refaça o foco antes de capturar.");
    flag(findings, MIN_SHARPNESS <= sharpness && sharpness < REVIEW_SHARPNESS, "borderline-focus", Severity.WARNING,
        "Confira o foco na região de interesse e considere repetir a captura.");
    flag(findings, m.get("brightness") < MIN_BRIGHTNESS || m.get("dark-fraction") > MAX_DARK_FRACTION,
        "underexposure", Severity.ERROR,
        "Melhore a iluminação difusa e repita a captura, evitando sombras intensas.");
    flag(findings, m.get("brightness") > MAX_BRIGHTNESS || m.get("bright-fraction") > MAX_BRIGHT_FRACTION,
        "overexposure", Severity.ERROR, "Reduza a luz direta ou a exposição e repita a captura.");
    flag(findings, m.get("contrast") < MIN_CONTRAST, "low-contrast", Severity.ERROR,
        "Confira iluminação e lente; capture novamente preservando detalhes.");
    flag(findings, m.get("glare-fraction") > MAX_GLARE_FRACTION, "possible-glare", Severity.WARNING,
        "Confira áreas claras sem detalhes; ajuste o ângulo da luz se houver reflexos.");
    flag(findings, m.get("lighting-spread") > MAX_LIGHTING_SPREAD, "uneven-lighting", Severity.WARNING,
        "Confira sombras e distribuição da luz na região de interesse.");
    flag(findings, m.get("noise") > MAX_NOISE, "possible-noise", Severity.WARNING,
        "Confira granulação; aumente a luz difusa e evite zoom digital.");
    flag(findings, image.monochrome(), "monochrome", Severity.WARNING,
        "Envie a fotografia original em cores para permitir revisão profissional.");
    return findings;
  }

  private static void flag(List<Finding> findings, boolean condition, String code, Severity severity, String message) {
    if (condition) {
      findings.add(new Finding(code, severity, message));
    }
  }

  private static Mat track(List<Mat> owned, Mat mat) {
    owned.add(mat);
    return mat;
  }

  /** {@code numpy.array_split} into 3 × 3 tiles: the first {@code n % 3} parts get one extra. */
  static List<Double> tileMeans(byte[] gray, int rows, int cols) {
    int[] rowBounds = splitBounds(rows);
    int[] colBounds = splitBounds(cols);
    List<Double> means = new ArrayList<>(9);
    for (int r = 0; r < 3; r++) {
      for (int c = 0; c < 3; c++) {
        long sum = 0;
        long count = 0;
        for (int y = rowBounds[r]; y < rowBounds[r + 1]; y++) {
          for (int x = colBounds[c]; x < colBounds[c + 1]; x++) {
            sum += gray[y * cols + x] & 0xFF;
            count++;
          }
        }
        if (count > 0) {
          means.add((double) sum / count);
        }
      }
    }
    return means;
  }

  private static int[] splitBounds(int length) {
    int base = length / 3;
    int extra = length % 3;
    int[] bounds = new int[4];
    for (int i = 0; i < 3; i++) {
      bounds[i + 1] = bounds[i] + base + (i < extra ? 1 : 0);
    }
    return bounds;
  }

  /** NumPy's default ("linear") percentile over sorted values. */
  static double percentile(float[] sorted, double q) {
    double index = (sorted.length - 1) * q / 100.0;
    int lower = (int) Math.floor(index);
    int upper = Math.min(lower + 1, sorted.length - 1);
    double fraction = index - lower;
    return sorted[lower] + (sorted[upper] - (double) sorted[lower]) * fraction;
  }

  static double histogramPercentile(long[] histogram, long count, double q) {
    double index = (count - 1) * q / 100.0;
    long lower = (long) Math.floor(index);
    long upper = Math.min(lower + 1, count - 1);
    double low = valueAt(histogram, lower);
    return low + (valueAt(histogram, upper) - low) * (index - lower);
  }

  static double histogramMedian(long[] histogram, long count) {
    if (count == 0) {
      return Double.NaN;
    }
    if (count % 2 == 1) {
      return valueAt(histogram, count / 2);
    }
    return (valueAt(histogram, count / 2 - 1) + valueAt(histogram, count / 2)) / 2.0;
  }

  private static int valueAt(long[] histogram, long sortedIndex) {
    long seen = 0;
    for (int value = 0; value < histogram.length; value++) {
      seen += histogram[value];
      if (seen > sortedIndex) {
        return value;
      }
    }
    return histogram.length - 1;
  }
}
