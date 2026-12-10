package br.org.redisus.heal.clinical.wound;

import java.util.ArrayList;
import java.util.List;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Rasterises regions of interest like the Python {@code _build_manual_roi_mask}. */
final class RoiMasks {

  private RoiMasks() {}

  /** One 8-bit mask per region at the given resolution; callers release them with the analysis. */
  static List<Mat> build(List<RoiPayload> regions, int width, int height) {
    List<Mat> masks = new ArrayList<>(regions.size());
    for (RoiPayload region : regions) {
      masks.add(build(region, width, height));
    }
    return masks;
  }

  static Mat build(RoiPayload region, int width, int height) {
    Mat mask = Mat.zeros(height, width, CvType.CV_8UC1);
    int maxX = Math.max(width - 1, 0);
    int maxY = Math.max(height - 1, 0);
    Point[] polygon = new Point[region.points().size()];
    for (int i = 0; i < polygon.length; i++) {
      RoiPayload.Point p = region.points().get(i);
      // Python's round() is half-to-even, like Math.rint.
      polygon[i] = new Point((int) Math.rint(Math.min(Math.max(p.x(), 0.0), 1.0) * maxX),
          (int) Math.rint(Math.min(Math.max(p.y(), 0.0), 1.0) * maxY));
    }
    Imgproc.fillPoly(mask, List.of(new MatOfPoint(polygon)), new Scalar(255));
    Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new org.opencv.core.Size(3, 3));
    Mat closed = new Mat();
    Imgproc.morphologyEx(mask, closed, Imgproc.MORPH_CLOSE, kernel);
    Mat opened = new Mat();
    Imgproc.morphologyEx(closed, opened, Imgproc.MORPH_OPEN, kernel);
    mask.release();
    closed.release();
    return opened;
  }
}
