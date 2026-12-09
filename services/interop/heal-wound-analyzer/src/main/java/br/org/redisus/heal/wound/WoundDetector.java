package br.org.redisus.heal.wound;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Rect;
import org.opencv.imgproc.Imgproc;

/**
 * Texture-priority wound detector, ported from {@code wound_detector_cv.py} with the settings the
 * clinical analyzer uses (min area 1200, confidence 0.40, false-positive filter on).
 *
 * <p>Deliberately stateless. The Python detector keeps the last five frames' detections and, from
 * the second call on, drops or boosts detections by their overlap with previous images. In a
 * shared worker that makes one patient's result depend on the image analyzed before it, so the
 * port behaves like the Python first call, where the history has no effect.
 */
final class WoundDetector {

  private static final double MIN_AREA = 1200;
  private static final double MAX_AREA = 500000;
  private static final double CONFIDENCE_THRESHOLD = 0.40;

  private static final int[][][] COLOR_RANGES = {
      {{0, 70, 50}, {10, 255, 255}},
      {{170, 70, 50}, {180, 255, 255}},
      {{12, 25, 70}, {60, 255, 255}},
      {{30, 12, 68}, {82, 135, 185}},
      {{0, 0, 0}, {180, 255, 85}},
      {{0, 30, 100}, {15, 150, 255}},
  };
  private static final int[][][] SKIN_RANGES = {{{0, 15, 30}, {30, 180, 255}}, {{0, 10, 25}, {25, 100, 110}}};
  private static final int[][][] DRAPE_RANGES = {
      {{92, 45, 20}, {130, 255, 255}}, {{55, 60, 35}, {95, 255, 255}}, {{0, 0, 40}, {180, 22, 170}}};

  /** One detected region; {@code x2}/{@code y2} are exclusive, {@code mask} is full-frame. */
  record Detection(int x1, int y1, int x2, int y2, double confidence, Mat mask, MatOfPoint contour) {
    Detection withConfidence(double value) {
      return new Detection(x1, y1, x2, y2, value, mask, contour);
    }
  }

  private WoundDetector() {}

  static List<Detection> detect(Mat frame) {
    if (frame.empty()) {
      return List.of();
    }
    Mat blurred = Cv.gaussian(frame, 5, 0);
    Mat hsv = Cv.cvt(blurred, Imgproc.COLOR_BGR2HSV);
    Mat gray = Cv.cvt(blurred, Imgproc.COLOR_BGR2GRAY);
    Mat mask = texturePriorityMask(gray, hsv);
    List<Detection> detections = new ArrayList<>();
    for (Detection d : extract(frame, mask)) {
      if (d.confidence() >= CONFIDENCE_THRESHOLD) {
        detections.add(d);
      }
    }
    if (!detections.isEmpty()) {
      detections = FalsePositiveFilter.filter(frame, detections);
    }
    return detections;
  }

  private static Mat texturePriorityMask(Mat grayMat, Mat hsv) {
    int h = grayMat.rows();
    int w = grayMat.cols();
    int n = h * w;

    // Float32 parts, as in NumPy.
    Mat grayF = Arrays2.toF32(grayMat);
    float[] mean = Arrays2.f32(Cv.blur(grayF, 9));
    Mat sq = new Mat();
    org.opencv.core.Core.multiply(grayF, grayF, sq);
    float[] sqMean = Arrays2.f32(Cv.blur(sq, 9));
    float[] var = new float[n];
    for (int i = 0; i < n; i++) {
      var[i] = Math.max(0f, sqMean[i] - mean[i] * mean[i]);
    }
    float p95 = Arrays2.percentile(var, 95);
    float denom = p95 + 1e-6f;
    float[] texture = new float[n];
    float[] entropy = new float[n];
    for (int i = 0; i < n; i++) {
      texture[i] = Math.clamp(var[i] / denom, 0f, 1f);
      entropy[i] = (float) (Math.log(var[i] + 1.0f) / Math.log(2));
    }
    float entropyDenom = Arrays2.max(entropy) + 1e-6f;

    // Float64 parts.
    Mat gx = new Mat();
    Mat gy = new Mat();
    Imgproc.Sobel(grayMat, gx, CvType.CV_64F, 1, 0, 3);
    Imgproc.Sobel(grayMat, gy, CvType.CV_64F, 0, 1, 3);
    double[] dx = Arrays2.f64(gx);
    double[] dy = Arrays2.f64(gy);
    double[] magnitude = new double[n];
    for (int i = 0; i < n; i++) {
      magnitude[i] = Math.sqrt(dx[i] * dx[i] + dy[i] * dy[i]);
    }
    double gradDenom = Arrays2.percentile(magnitude, 95) + 1e-6;
    double[] gradient = new double[n];
    double[] gradientSq = new double[n];
    for (int i = 0; i < n; i++) {
      gradient[i] = Math.clamp(magnitude[i] / gradDenom, 0.0, 1.0);
      gradientSq[i] = gradient[i] * gradient[i];
    }
    double[] gMean = Arrays2.f64(Cv.blur(Arrays2.matF64(gradient, h, w), 15));
    double[] gSqMean = Arrays2.f64(Cv.blur(Arrays2.matF64(gradientSq, h, w), 15));
    double[] gradVar = new double[n];
    for (int i = 0; i < n; i++) {
      gradVar[i] = gSqMean[i] - gMean[i] * gMean[i];
    }
    double gradVarDenom = Arrays2.max(gradVar) + 1e-6;

    float[] color = blurredScore(Cv.inRanges(hsv, COLOR_RANGES), 11);
    int[] skin = Arrays2.u8(Cv.inRanges(hsv, SKIN_RANGES));
    float[] smoothSkin = new float[n];
    for (int i = 0; i < n; i++) {
      smoothSkin[i] = texture[i] < 0.2f && skin[i] > 0 ? 1f : 0f;
    }
    float[] exclusionSkin = Arrays2.f32(Cv.gaussian(Arrays2.matF32(smoothSkin, h, w), 21, 0));
    float[] drape = blurredScore(Cv.inRanges(hsv, DRAPE_RANGES), 15);

    int[] binary = new int[n];
    for (int i = 0; i < n; i++) {
      float exclusion = Math.clamp(exclusionSkin[i] + drape[i] * 0.85f, 0f, 1f);
      float textureMask = texture[i] * 0.6f + entropy[i] / entropyDenom * 0.4f;
      double combined = textureMask * 0.45 + gradVar[i] / gradVarDenom * 0.2 + gradient[i] * 0.1 + color[i] * 0.25;
      combined = Math.clamp(combined * (1 - exclusion * 0.7), 0.0, 1.0);
      binary[i] = combined > 0.35 ? 255 : 0;
    }
    Mat out = Arrays2.matU8(binary, h, w);
    out = Cv.morph(out, Imgproc.MORPH_CLOSE, Cv.ellipse(21));
    out = Cv.morph(out, Imgproc.MORPH_OPEN, Cv.ellipse(11));
    return Cv.morph(out, Imgproc.MORPH_OPEN, Cv.ellipse(5));
  }

  private static float[] blurredScore(Mat mask, int ksize) {
    int[] values = Arrays2.u8(mask);
    float[] score = new float[values.length];
    for (int i = 0; i < values.length; i++) {
      score[i] = values[i] / 255.0f;
    }
    return Arrays2.f32(Cv.gaussian(Arrays2.matF32(score, mask.rows(), mask.cols()), ksize, 0));
  }

  private static List<Detection> extract(Mat frame, Mat mask) {
    List<Detection> detections = new ArrayList<>();
    for (MatOfPoint contour : Cv.externalContours(mask)) {
      double area = Imgproc.contourArea(contour);
      if (area < MIN_AREA || area > MAX_AREA) {
        continue;
      }
      Rect box = Imgproc.boundingRect(contour);
      Mat detMask = Cv.zeros(mask.rows(), mask.cols());
      Cv.fill(detMask, contour);
      double confidence = confidence(frame, contour, area, box);
      detections.add(new Detection(box.x, box.y, box.x + box.width, box.y + box.height, confidence, detMask, contour));
    }
    // Stable sort, like Python's list.sort.
    detections.sort(Comparator.comparingDouble(Detection::confidence).reversed());
    return detections;
  }

  private static double confidence(Mat frame, MatOfPoint contour, double area, Rect box) {
    double confidence = 0.5;
    double optimal = 10000;
    confidence += 0.15 * Math.min(area / optimal, optimal / Math.max(area, 1));
    double perimeter = Imgproc.arcLength(new MatOfPoint2f(contour.toArray()), true);
    confidence += 0.15 * Math.min(4 * Math.PI * area / (perimeter * perimeter + 1e-6), 1.0);
    Mat roi = Cv.crop(frame, box.x, box.y, box.x + box.width, box.y + box.height);
    if (roi.total() > 0) {
      Mat hsv = Cv.cvt(roi, Imgproc.COLOR_BGR2HSV);
      long red = (long) Cv.countNonZero(Cv.inRange(hsv, new double[] {0, 70, 50}, new double[] {10, 255, 255}))
          + Cv.countNonZero(Cv.inRange(hsv, new double[] {170, 70, 50}, new double[] {180, 255, 255}));
      // np.sum of the 0/255 masks over roi.size, which counts all three channels.
      double redRatio = red * 255.0 / (roi.total() * roi.channels() + 1);
      confidence += 0.2 * Math.min(redRatio * 10, 1.0);
    }
    return Math.min(confidence, 1.0);
  }
}
