package br.org.redisus.heal.wound;

import java.util.List;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Rect;
import org.opencv.imgproc.Imgproc;

/**
 * Image validation, lesion boundary and spatial zones of {@code clinical_wound_analyzer_core.py}
 * (automatic ROI only; the manual-ROI path is not used by the worker).
 */
final class WoundMasks {

  /** Ring of the lesion border, its core and the band just outside it. */
  record Zones(Mat peripheral, Mat core, Mat outerRing) {}

  private static final int[][][] VALIDATION_COLORS = {
      {{0, 30, 40}, {25, 255, 255}}, {{155, 30, 40}, {180, 255, 255}},
      {{0, 0, 0}, {180, 255, 60}}, {{15, 30, 100}, {40, 255, 255}}};
  private static final int[][][] ROI_COLORS = {
      {{0, 40, 40}, {15, 255, 255}}, {{155, 40, 40}, {180, 255, 255}}, {{10, 18, 70}, {55, 255, 255}},
      {{30, 12, 68}, {82, 130, 185}}, {{0, 0, 0}, {180, 255, 85}}, {{0, 8, 160}, {20, 80, 255}},
      {{150, 8, 160}, {180, 80, 255}}};
  private static final int[][][] ROI_BACKGROUND = {{{92, 45, 20}, {130, 255, 255}}, {{55, 60, 35}, {95, 255, 255}}};
  private static final int[][][] SURGICAL_DRAPE = {
      {{90, 30, 20}, {130, 255, 255}}, {{55, 60, 35}, {95, 255, 255}}, {{0, 0, 40}, {180, 25, 170}}};

  private WoundMasks() {}

  /** {@code _validate_wound_image}: rejects flat, noisy or wound-colourless images. */
  static boolean looksLikeWound(Mat bgr) {
    Mat hsv = Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV);
    int[] values = Arrays2.u8Interleaved(hsv);
    if (Arrays2.std(Arrays2.channel(values, 3, 2)) < 8) {
      return false;
    }
    if (Arrays2.std(Arrays2.channel(values, 3, 0)) < 3 && Arrays2.std(Arrays2.channel(values, 3, 1)) < 10) {
      return false;
    }
    Mat edges = new Mat();
    Imgproc.Canny(Cv.cvt(bgr, Imgproc.COLOR_BGR2GRAY), edges, 50, 150);
    double total = bgr.total();
    if (Cv.countNonZero(edges) / total > 0.35) {
      return false;
    }
    return Cv.countNonZero(Cv.inRanges(hsv, VALIDATION_COLORS)) / total >= 0.05;
  }

  /** {@code _create_wound_roi_mask}: lesion outline inside each detection, or the whole frame. */
  static Mat roiMask(Mat bgr, List<WoundDetector.Detection> detections) {
    int h = bgr.rows();
    int w = bgr.cols();
    Mat mask = Cv.zeros(h, w);
    if (detections.isEmpty()) {
      mask.setTo(new org.opencv.core.Scalar(255));
      return mask;
    }
    Mat hsv = Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV);
    for (WoundDetector.Detection d : detections) {
      int marginX = (int) ((d.x2() - d.x1()) * 0.05);
      int marginY = (int) ((d.y2() - d.y1()) * 0.05);
      int rx1 = Math.max(0, d.x1() - marginX);
      int ry1 = Math.max(0, d.y1() - marginY);
      int rx2 = Math.min(w, d.x2() + marginX);
      int ry2 = Math.min(h, d.y2() + marginY);
      Mat filled = colourOutline(hsv, rx1, ry1, rx2, ry2);
      int bboxArea = (rx2 - rx1) * (ry2 - ry1);
      if (Cv.countNonZero(filled) < bboxArea * 0.10) {
        Cv.fillRect(mask, d.x1(), d.y1(), d.x2(), d.y2(), 255);
      } else {
        Cv.orInto(mask, rx1, ry1, rx2, ry2, filled);
      }
    }
    if (detections.size() >= 2) {
      int x1 = Math.max(0, detections.stream().mapToInt(WoundDetector.Detection::x1).min().orElseThrow());
      int y1 = Math.max(0, detections.stream().mapToInt(WoundDetector.Detection::y1).min().orElseThrow());
      int x2 = Math.min(w, detections.stream().mapToInt(WoundDetector.Detection::x2).max().orElseThrow());
      int y2 = Math.min(h, detections.stream().mapToInt(WoundDetector.Detection::y2).max().orElseThrow());
      Mat merged = colourOutline(hsv, x1, y1, x2, y2);
      int mergedArea = Cv.countNonZero(merged);
      int current = Cv.countNonZero(mask);
      int mergedBox = Math.max((x2 - x1) * (y2 - y1), 1);
      if (mergedArea > Math.max((int) (current * 1.15), 1200) && mergedArea < (int) (mergedBox * 0.92)) {
        Cv.orInto(mask, x1, y1, x2, y2, merged);
      }
    }
    return mask;
  }

  private static Mat colourOutline(Mat hsv, int x1, int y1, int x2, int y2) {
    Mat roi = Cv.crop(hsv, x1, y1, x2, y2);
    Mat colours = Cv.and(Cv.inRanges(roi, ROI_COLORS), Cv.not(Cv.inRanges(roi, ROI_BACKGROUND)));
    Mat kernel = Cv.ellipse(7);
    colours = Cv.morph(colours, Imgproc.MORPH_CLOSE, kernel, 2);
    colours = Cv.morph(colours, Imgproc.MORPH_OPEN, kernel, 1);
    Mat filled = Cv.zeros(roi.rows(), roi.cols());
    double minArea = (x2 - x1) * (y2 - y1) * 0.02;
    for (MatOfPoint contour : Cv.externalContours(colours)) {
      if (Imgproc.contourArea(contour) >= minArea) {
        Cv.fill(filled, contour);
      }
    }
    return filled;
  }

  /** {@code _exclude_surgical_background}: removes blue/green drapes and grey stretchers. */
  static Mat excludeSurgicalBackground(Mat bgr, Mat woundMask) {
    Mat drape = Cv.inRanges(Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV), SURGICAL_DRAPE);
    if (Cv.countNonZero(drape) / (double) Math.max(drape.total(), 1) < 0.05) {
      return woundMask;
    }
    Mat cleaned = Cv.and(woundMask, Cv.not(Cv.dilate(drape, Cv.ellipse(7))));
    return Cv.countNonZero(cleaned) < 0.02 * woundMask.total() ? woundMask : cleaned;
  }

  /** {@code _create_background_mask_spatial}: flat, achromatic black regions (camera background). */
  static Mat backgroundMask(Mat bgr, Mat woundMask) {
    int h = bgr.rows();
    int w = bgr.cols();
    Mat background = Cv.zeros(h, w);
    Mat grayMat = Cv.cvt(bgr, Imgproc.COLOR_BGR2GRAY);
    int[] gray = Arrays2.u8(grayMat);
    int[] wound = Arrays2.u8(woundMask);
    int n = h * w;
    int[] dark = new int[n];
    int darkCount = 0;
    int roiCount = 0;
    for (int i = 0; i < n; i++) {
      if (wound[i] != 0) {
        roiCount++;
        if (gray[i] < 20) {
          dark[i] = 255;
          darkCount++;
        }
      }
    }
    roiCount = Math.max(roiCount, 1);
    if (darkCount < roiCount * 0.02) {
      return background;
    }
    float[] localVar = localVariance(grayMat, 5, false);
    int[] lab = Arrays2.u8Interleaved(Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab));
    int[] candidate = new int[n];
    for (int i = 0; i < n; i++) {
      float a = lab[i * 3 + 1] - 128.0f;
      float b = lab[i * 3 + 2] - 128.0f;
      float chroma = (float) Math.sqrt(a * a + b * b);
      candidate[i] = dark[i] != 0 && localVar[i] < 8.0f && chroma < 5.0f ? 255 : 0;
    }
    int margin = 3;
    boolean any = false;
    for (MatOfPoint contour : Cv.externalContours(Arrays2.matU8(candidate, h, w))) {
      double area = Imgproc.contourArea(contour);
      if (area > roiCount * 0.15) {
        Cv.fill(background, contour);
        any = true;
        continue;
      }
      Rect r = Imgproc.boundingRect(contour);
      boolean touchesBorder = r.x <= margin || r.y <= margin || r.x + r.width >= w - margin || r.y + r.height >= h - margin;
      if (touchesBorder && area > 50) {
        Cv.fill(background, contour);
        any = true;
        continue;
      }
      Mat region = Cv.zeros(h, w);
      Cv.fill(region, contour);
      float[] values = Arrays2.select(localVar, Arrays2.u8(region));
      if (values.length > 10 && meanF32(values) < 2.0f) {
        Cv.fill(background, contour);
        any = true;
      }
    }
    if (any && Cv.countNonZero(background) > 0) {
      background = Cv.and(Cv.dilate(background, Cv.ellipse(3)), woundMask);
    }
    return background;
  }

  /** {@code _create_zone_masks}: border width adapts to ~15% of the equivalent radius (3..15 px). */
  static Zones zones(Mat woundMask) {
    int area = Cv.countNonZero(woundMask);
    double radius = area > 0 ? Math.sqrt(area / Math.PI) : 0;
    int width = (int) Math.clamp(radius * 0.15, 3.0, 15.0);
    Mat kernel = Cv.ellipse(2 * width + 1);
    Mat core = Cv.erode(woundMask, kernel);
    Mat peripheral = Cv.and(woundMask, Cv.not(core));
    Mat outer = Cv.and(Cv.dilate(woundMask, kernel), Cv.not(woundMask));
    return new Zones(peripheral, core, outer);
  }

  /**
   * {@code blur(g²) − blur(g)²} clipped at 0, in float32. {@code gaussian} selects GaussianBlur
   * (sigma from the kernel size) instead of a box blur.
   */
  static float[] localVariance(Mat grayU8, int ksize, boolean gaussian) {
    Mat g = Arrays2.toF32(grayU8);
    Mat sq = new Mat();
    org.opencv.core.Core.multiply(g, g, sq);
    float[] mean = Arrays2.f32(gaussian ? Cv.gaussian(g, ksize, 0) : Cv.blur(g, ksize));
    float[] sqMean = Arrays2.f32(gaussian ? Cv.gaussian(sq, ksize, 0) : Cv.blur(sq, ksize));
    float[] out = new float[mean.length];
    for (int i = 0; i < out.length; i++) {
      out[i] = Math.max(0f, sqMean[i] - mean[i] * mean[i]);
    }
    return out;
  }

  /**
   * Mean of float32 values the way NumPy sums them (pairwise, in float32), so a mean that sits on a
   * threshold is compared like in Python.
   */
  static float meanF32(float[] values) {
    return pairwiseSum(values, 0, values.length) / values.length;
  }

  private static float pairwiseSum(float[] a, int from, int n) {
    if (n < 8) {
      float s = 0f;
      for (int i = from; i < from + n; i++) {
        s += a[i];
      }
      return s;
    }
    if (n <= 128) {
      float[] r = new float[8];
      for (int j = 0; j < 8; j++) {
        r[j] = a[from + j];
      }
      int i;
      for (i = 8; i < n - (n % 8); i += 8) {
        for (int j = 0; j < 8; j++) {
          r[j] += a[from + i + j];
        }
      }
      float res = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]));
      for (; i < n; i++) {
        res += a[from + i];
      }
      return res;
    }
    int n2 = (n / 2) - ((n / 2) % 8);
    return pairwiseSum(a, from, n2) + pairwiseSum(a, from + n2, n - n2);
  }
}
