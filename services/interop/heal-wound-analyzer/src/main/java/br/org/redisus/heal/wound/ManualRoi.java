package br.org.redisus.heal.wound;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Regions of interest drawn by the professional. When present they are authoritative: the lesion
 * boundary is the union of the regions and the automatic detector is not consulted.
 *
 * @param masks one 8-bit, single-channel mask per region, at the resolution of the submitted image
 *     (any non-zero pixel is inside)
 * @param metadataList per-region metadata echoed in the report (tool, confirmation, geometry)
 * @param summary metadata of the whole selection, used when there is more than one region
 */
public record ManualRoi(List<Mat> masks, List<Map<String, Object>> metadataList, Map<String, Object> summary) {

  public ManualRoi {
    masks = List.copyOf(masks);
    metadataList = List.copyOf(metadataList);
    // Not Map.copyOf: the report carries JSON nulls (e.g. an absent bounding box), which it rejects.
    summary = summary == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(summary));
  }

  public static final ManualRoi NONE = new ManualRoi(List.of(), List.of(), Map.of());

  /** A region as the analysis sees it: bounding box, confidence and 1-based region number. */
  record Box(int x1, int y1, int x2, int y2, double confidence, int roiIndex) {}

  /** Resizes to the target shape when needed, binarises and removes specks; null when empty. */
  static Mat normalize(Mat mask, int rows, int cols) {
    if (mask == null || mask.empty()) {
      return null;
    }
    Mat work = mask.channels() > 1 ? firstChannel(mask) : mask.clone();
    if (work.rows() != rows || work.cols() != cols) {
      Mat resized = new Mat();
      Imgproc.resize(work, resized, new Size(cols, rows), 0, 0, Imgproc.INTER_NEAREST);
      work = resized;
    }
    Mat binary = new Mat();
    Imgproc.threshold(work, binary, 0, 255, Imgproc.THRESH_BINARY);
    binary.convertTo(binary, CvType.CV_8U);
    Mat kernel = Cv.ellipse(3);
    Mat cleaned = Cv.morph(Cv.morph(binary, Imgproc.MORPH_CLOSE, kernel), Imgproc.MORPH_OPEN, kernel);
    return Cv.countNonZero(cleaned) > 0 ? cleaned : null;
  }

  private static Mat firstChannel(Mat mask) {
    List<Mat> planes = new ArrayList<>();
    Core.split(mask, planes);
    return planes.get(0);
  }

  static List<Mat> normalizeAll(List<Mat> masks, int rows, int cols) {
    List<Mat> out = new ArrayList<>();
    for (Mat mask : masks) {
      Mat normalized = normalize(mask, rows, cols);
      if (normalized != null) {
        out.add(normalized);
      }
    }
    return out;
  }

  /** Union of the regions; null when there is none. */
  static Mat combine(List<Mat> masks) {
    if (masks.isEmpty()) {
      return null;
    }
    Mat combined = Cv.zeros(masks.get(0).rows(), masks.get(0).cols());
    for (Mat mask : masks) {
      combined = Cv.or(combined, mask);
    }
    return Cv.countNonZero(combined) > 0 ? combined : null;
  }

  /**
   * Blurs and darkens everything outside the region so that the "is this a wound" check looks only
   * at what the professional delimited.
   */
  static Mat focus(Mat image, Mat mask) {
    Mat blurred = new Mat();
    Imgproc.GaussianBlur(image, blurred, new Size(0, 0), 7, 7);
    int[] src = Arrays2.u8Interleaved(image);
    int[] soft = Arrays2.u8Interleaved(blurred);
    int[] inside = Arrays2.u8(mask);
    int[] out = new int[src.length];
    for (int i = 0; i < inside.length; i++) {
      for (int c = 0; c < 3; c++) {
        int k = i * 3 + c;
        // NumPy: float32 product, clipped, truncated to uint8.
        float darkened = Math.max(0f, Math.min(255f, soft[k] * 0.18f));
        out[k] = inside[i] > 0 ? src[k] : (int) darkened;
      }
    }
    return Arrays2.matU8Interleaved(out, image.rows(), image.cols(), 3);
  }

  static Box boxOf(Mat mask, int roiIndex) {
    Mat points = new Mat();
    Core.findNonZero(mask, points);
    if (points.empty()) {
      return null;
    }
    Rect r = Imgproc.boundingRect(points);
    return new Box(r.x, r.y, r.x + r.width, r.y + r.height, 1.0, roiIndex);
  }

  static List<Box> boxes(List<Mat> masks) {
    List<Box> boxes = new ArrayList<>();
    for (int i = 0; i < masks.size(); i++) {
      Box box = boxOf(masks.get(i), i + 1);
      if (box != null) {
        boxes.add(box);
      }
    }
    return boxes;
  }
}
