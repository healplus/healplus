package br.org.redisus.heal.wound;

import java.util.ArrayList;
import java.util.List;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.MatOfDouble;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Rejects detections that look like fingers, devices or healthy skin, ported from
 * {@code false_positive_filter.py} with the thresholds the detector configures (biological 0.20,
 * perilesional 0.10, finger 0.65, device 0.55).
 */
final class FalsePositiveFilter {

  private static final double MIN_BIOLOGICAL = 0.20;
  private static final double MIN_PERILESIONAL = 0.10;
  private static final double MAX_FINGER = 0.65;
  private static final double MAX_DEVICE = 0.55;

  private FalsePositiveFilter() {}

  /** Keeps valid detections and scales their confidence, as {@code filter_detections}. */
  static List<WoundDetector.Detection> filter(Mat frame, List<WoundDetector.Detection> detections) {
    List<WoundDetector.Detection> kept = new ArrayList<>();
    for (WoundDetector.Detection detection : detections) {
      double adjustment = validate(frame, detection);
      if (adjustment > 0) {
        kept.add(detection.withConfidence(Math.min(1.0, detection.confidence() * adjustment)));
      }
    }
    return kept;
  }

  /** Confidence multiplier of a valid detection, or 0 when it is rejected. */
  static double validate(Mat frame, WoundDetector.Detection detection) {
    int x1 = Math.max(0, detection.x1());
    int y1 = Math.max(0, detection.y1());
    int x2 = Math.min(frame.cols(), detection.x2());
    int y2 = Math.min(frame.rows(), detection.y2());
    if (x2 - x1 < 2 || y2 - y1 < 2) {
      return 0;
    }
    Mat roi = Cv.crop(frame, x1, y1, x2, y2);
    // Python resizes the full-frame detection mask to the ROI size (not a crop); kept as is.
    Mat mask = new Mat();
    Imgproc.resize(detection.mask(), mask, new Size(roi.cols(), roi.rows()), 0, 0, Imgproc.INTER_NEAREST);

    boolean finger = false;
    double fingerScore = fingerScore(detection.contour(), roi);
    if (fingerScore >= 0.75 || fingerScore > MAX_FINGER) {
      finger = true;
    }
    double deviceScore = deviceScore(roi, detection.contour());
    boolean device = deviceScore >= 0.65 || deviceScore > MAX_DEVICE;
    boolean healthySkin = healthySkinRatio(roi, mask) >= 0.7;
    double biological = biologicalScore(roi, mask);
    double perilesional = perilesionalScore(frame, detection.x1(), detection.y1(), detection.x2(), detection.y2());

    int reasons = 0;
    double adjustment = 1.0;
    if (finger) {
      reasons++;
      adjustment *= 0.3;
    }
    if (device) {
      reasons++;
      adjustment *= 0.2;
    }
    if (healthySkin) {
      reasons++;
      adjustment *= 0.4;
    }
    if (biological < MIN_BIOLOGICAL) {
      reasons++;
      adjustment *= 0.5;
    }
    if (perilesional < MIN_PERILESIONAL) {
      reasons++;
      adjustment *= 0.7;
    }
    if (biological > 0.6) {
      adjustment *= 1.2;
    }
    if (perilesional > 0.5) {
      adjustment *= 1.1;
    }
    adjustment = Math.min(1.5, Math.max(0.1, adjustment));

    boolean critical = finger || device;
    boolean valid = (!critical || biological >= 0.45) && biological >= MIN_BIOLOGICAL && reasons <= 3;
    return valid ? adjustment : 0;
  }

  static Mat skinMask(Mat bgr) {
    Mat ycrcb = Cv.inRange(Cv.cvt(bgr, Imgproc.COLOR_BGR2YCrCb), new double[] {0, 133, 77}, new double[] {255, 173, 127});
    Mat hsv = Cv.inRange(Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV), new double[] {0, 15, 60}, new double[] {25, 170, 255});
    Mat kernel = Cv.ellipse(7);
    Mat mask = Cv.morph(Cv.and(ycrcb, hsv), Imgproc.MORPH_CLOSE, kernel);
    return Cv.morph(mask, Imgproc.MORPH_OPEN, kernel);
  }

  private static double fingerScore(MatOfPoint contour, Mat roi) {
    if (contour == null || contour.rows() < 5) {
      return 0;
    }
    double area = Imgproc.contourArea(contour);
    if (area < 100) {
      return 0;
    }
    Rect box = Imgproc.boundingRect(contour);
    double aspect = Math.max(box.width, box.height) / (Math.min(box.width, box.height) + 1e-6);
    double hullArea = Imgproc.contourArea(hull(contour));
    double solidity = area / (hullArea + 1e-6);
    double perimeter = Imgproc.arcLength(new MatOfPoint2f(contour.toArray()), true);
    double circularity = 4 * Math.PI * area / (perimeter * perimeter + 1e-6);

    Mat lines = houghLines(roi, 20, 10);
    int parallel = 0;
    if (lines.rows() > 1) {
      double[] angles = new double[lines.rows()];
      for (int i = 0; i < lines.rows(); i++) {
        double[] l = lines.get(i, 0);
        double angle = Math.atan2(l[3] - l[1], l[2] - l[0]) * 180 / Math.PI;
        angles[i] = ((angle % 180) + 180) % 180;
      }
      for (int i = 0; i < angles.length; i++) {
        for (int j = i + 1; j < angles.length; j++) {
          if (Math.abs(angles[i] - angles[j]) < 15 || Math.abs(angles[i] - angles[j] - 180) < 15) {
            parallel++;
          }
        }
      }
    }

    int[] hsv = Arrays2.u8Interleaved(Cv.cvt(roi, Imgproc.COLOR_BGR2HSV));
    double hueStd = Arrays2.std(Arrays2.channel(hsv, 3, 0));
    double satStd = Arrays2.std(Arrays2.channel(hsv, 3, 1));
    double uniformity = 1.0 / (1 + hueStd / 30 + satStd / 30);

    return (aspect > 2.5 ? 0.25 : 0) + (solidity > 0.85 ? 0.15 : 0) + (circularity < 0.5 ? 0.15 : 0)
        + (parallel >= 2 ? 0.20 : 0) + (uniformity > 0.5 ? 0.25 : 0);
  }

  private static double deviceScore(Mat roi, MatOfPoint contour) {
    double[][][] artificial = {
        {{0, 0, 0}, {50, 50, 50}}, {{200, 200, 200}, {255, 255, 255}}, {{100, 100, 100}, {160, 160, 160}}};
    double artificialRatio = 0;
    for (double[][] range : artificial) {
      double ratio = Cv.countNonZero(Cv.inRange(roi, range[0], range[1])) / (double) (roi.rows() * roi.cols());
      artificialRatio = Math.max(artificialRatio, ratio);
    }
    Mat lines = houghLines(roi, 30, 5);
    int straight = 0;
    for (int i = 0; i < lines.rows(); i++) {
      double[] l = lines.get(i, 0);
      if (Math.sqrt((l[2] - l[0]) * (l[2] - l[0]) + (l[3] - l[1]) * (l[3] - l[1])) > 30) {
        straight++;
      }
    }
    int rightAngles = 0;
    if (contour != null && contour.rows() > 4) {
      MatOfPoint2f curve = new MatOfPoint2f(contour.toArray());
      MatOfPoint2f approx = new MatOfPoint2f();
      Imgproc.approxPolyDP(curve, approx, 0.02 * Imgproc.arcLength(curve, true), true);
      if (approx.rows() == 4) {
        rightAngles = 4;
      }
    }
    Mat laplacian = new Mat();
    Imgproc.Laplacian(Cv.cvt(roi, Imgproc.COLOR_BGR2GRAY), laplacian, CvType.CV_64F);
    MatOfDouble mean = new MatOfDouble();
    MatOfDouble std = new MatOfDouble();
    Core.meanStdDev(laplacian, mean, std);
    double variance = std.get(0, 0)[0] * std.get(0, 0)[0];

    return (artificialRatio > 0.4 ? 0.3 : artificialRatio * 0.7) + (straight >= 6 ? 0.25 : straight * 0.03)
        + (rightAngles >= 4 ? 0.25 : 0) + (variance < 30 ? 0.2 : 0);
  }

  private static double healthySkinRatio(Mat roi, Mat mask) {
    int skin = Cv.countNonZero(Cv.and(skinMask(roi), mask));
    int total = Cv.countNonZero(mask);
    return total == 0 ? 1.0 : skin / (double) total;
  }

  private static double biologicalScore(Mat roi, Mat mask) {
    Mat gray = Cv.cvt(roi, Imgproc.COLOR_BGR2GRAY);
    Mat histMask = Cv.countNonZero(mask) == 0 ? new Mat() : mask;

    Mat grayF = Arrays2.toF32(gray);
    float[] mean = Arrays2.f32(Cv.blur(grayF, 7));
    Mat sq = new Mat();
    Core.multiply(grayF, grayF, sq);
    float[] sqMean = Arrays2.f32(Cv.blur(sq, 7));
    float[] var = new float[mean.length];
    for (int i = 0; i < var.length; i++) {
      var[i] = Math.max(0f, sqMean[i] - mean[i] * mean[i]);
    }
    double meanVar = Arrays2.mean(var);
    double stdVar = Arrays2.std(var);
    double irregularity = Math.min(1.0, (meanVar / 500) * (1 + stdVar / 200));

    Mat hist = new Mat();
    Imgproc.calcHist(List.of(gray), new MatOfInt(0), histMask, hist, new MatOfInt(64), new MatOfFloat(0, 256));
    float[] bins = Arrays2.f32(hist);
    float total = 0;
    for (float v : bins) {
      total += v;
    }
    double entropy = 0;
    for (float v : bins) {
      float p = v / (total + 1e-6f);
      entropy -= p * (Math.log(p + 1e-6f) / Math.log(2));
    }
    double entropyScore = Math.min(1.0, entropy / 5.0);

    Mat gx = new Mat();
    Mat gy = new Mat();
    Imgproc.Sobel(gray, gx, CvType.CV_64F, 1, 0, 3);
    Imgproc.Sobel(gray, gy, CvType.CV_64F, 0, 1, 3);
    double[] dx = Arrays2.f64(gx);
    double[] dy = Arrays2.f64(gy);
    double gradientSum = 0;
    for (int i = 0; i < dx.length; i++) {
      gradientSum += Math.sqrt(dx[i] * dx[i] + dy[i] * dy[i]);
    }
    double gradientScore = Math.min(1.0, gradientSum / dx.length / 50);

    int[] hsv = Arrays2.u8Interleaved(Cv.cvt(roi, Imgproc.COLOR_BGR2HSV));
    int biological = 0;
    for (int i = 0; i < hsv.length; i += 3) {
      if ((hsv[i] < 30 || hsv[i] > 160) && hsv[i + 1] > 30) {
        biological++;
      }
    }
    double biologicalRatio = biological / (double) (hsv.length / 3);
    return irregularity * 0.25 + entropyScore * 0.2 + gradientScore * 0.2 + biologicalRatio * 0.35;
  }

  private static double perilesionalScore(Mat frame, int x1, int y1, int x2, int y2) {
    int h = frame.rows();
    int w = frame.cols();
    int boxW = x2 - x1;
    int boxH = y2 - y1;
    int expandW = (int) (boxW * 0.5);
    int expandH = (int) (boxH * 0.5);
    int ox1 = Math.max(0, x1 - expandW);
    int oy1 = Math.max(0, y1 - expandH);
    int ox2 = Math.min(w, x2 + expandW);
    int oy2 = Math.min(h, y2 + expandH);
    Mat outer = Cv.crop(frame, ox1, oy1, ox2, oy2);
    Mat mask = Mat.ones(outer.rows(), outer.cols(), CvType.CV_8UC1);
    Core.multiply(mask, new org.opencv.core.Scalar(255), mask);
    int ix1 = x1 - ox1;
    int iy1 = y1 - oy1;
    Cv.fillRect(mask, ix1, iy1, Math.min(outer.cols(), ix1 + boxW), Math.min(outer.rows(), iy1 + boxH), 0);

    Mat perilesional = Cv.and(skinMask(outer), mask);
    int periPixels = Cv.countNonZero(perilesional);
    int outerPixels = Cv.countNonZero(mask);
    if (outerPixels == 0) {
      return 0;
    }
    double skinRatio = periPixels / (double) outerPixels;

    double colorScore = 0;
    Mat inner = Cv.crop(frame, x1, y1, x2, y2);
    if (inner.total() > 0 && outer.total() > 0) {
      double[] innerMean = channelMeans(inner, null);
      double[] outerMean = periPixels > 0 ? channelMeans(outer, perilesional) : channelMeans(outer, null);
      double diff = Math.sqrt(sq(innerMean[0] - outerMean[0]) + sq(innerMean[1] - outerMean[1]) + sq(innerMean[2] - outerMean[2]));
      colorScore = Math.min(1.0, diff / 100);
    }
    return skinRatio * 0.6 + colorScore * 0.4;
  }

  private static double[] channelMeans(Mat bgr, Mat mask) {
    int[] values = Arrays2.u8Interleaved(bgr);
    int[] m = mask == null ? null : Arrays2.u8(mask);
    double[] sums = new double[3];
    int n = 0;
    for (int i = 0; i < values.length / 3; i++) {
      if (m == null || m[i] != 0) {
        sums[0] += values[i * 3];
        sums[1] += values[i * 3 + 1];
        sums[2] += values[i * 3 + 2];
        n++;
      }
    }
    return new double[] {sums[0] / n, sums[1] / n, sums[2] / n};
  }

  private static double sq(double v) {
    return v * v;
  }

  private static Mat houghLines(Mat roi, double minLength, double maxGap) {
    Mat edges = new Mat();
    Imgproc.Canny(Cv.cvt(roi, Imgproc.COLOR_BGR2GRAY), edges, 50, 150);
    Mat lines = new Mat();
    Imgproc.HoughLinesP(edges, lines, 1, Math.PI / 180, 30, minLength, maxGap);
    return lines;
  }

  static MatOfPoint hull(MatOfPoint contour) {
    MatOfInt indices = new MatOfInt();
    Imgproc.convexHull(contour, indices);
    Point[] points = contour.toArray();
    int[] idx = indices.toArray();
    Point[] hull = new Point[idx.length];
    for (int i = 0; i < idx.length; i++) {
      hull[i] = points[idx[i]];
    }
    return new MatOfPoint(hull);
  }
}
