package br.org.redisus.heal.wound;

import java.util.ArrayList;
import java.util.List;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/** Short forms of the OpenCV calls used by the analyzer, with Python's default arguments. */
final class Cv {

  private Cv() {}

  static Mat cvt(Mat src, int code) {
    Mat dst = new Mat();
    Imgproc.cvtColor(src, dst, code);
    return dst;
  }

  static Mat inRange(Mat src, double[] lower, double[] upper) {
    Mat dst = new Mat();
    Core.inRange(src, new Scalar(lower), new Scalar(upper), dst);
    return dst;
  }

  /** OR of {@code inRange} over several {@code {lower, upper}} pairs. */
  static Mat inRanges(Mat src, int[][][] ranges) {
    Mat acc = Mat.zeros(src.rows(), src.cols(), CvType.CV_8UC1);
    for (int[][] range : ranges) {
      acc = or(acc, inRange(src, toDouble(range[0]), toDouble(range[1])));
    }
    return acc;
  }

  static double[] toDouble(int[] values) {
    double[] out = new double[values.length];
    for (int i = 0; i < values.length; i++) {
      out[i] = values[i];
    }
    return out;
  }

  static Mat or(Mat a, Mat b) {
    Mat dst = new Mat();
    Core.bitwise_or(a, b, dst);
    return dst;
  }

  static Mat and(Mat a, Mat b) {
    Mat dst = new Mat();
    Core.bitwise_and(a, b, dst);
    return dst;
  }

  static Mat not(Mat a) {
    Mat dst = new Mat();
    Core.bitwise_not(a, dst);
    return dst;
  }

  /** {@code cv2.bitwise_and(img, img, mask=mask)}. */
  static Mat masked(Mat image, Mat mask) {
    Mat dst = new Mat();
    Core.bitwise_and(image, image, dst, mask);
    return dst;
  }

  static Mat ellipse(int size) {
    return Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(size, size));
  }

  static Mat morph(Mat src, int op, Mat kernel) {
    return morph(src, op, kernel, 1);
  }

  static Mat morph(Mat src, int op, Mat kernel, int iterations) {
    Mat dst = new Mat();
    Imgproc.morphologyEx(src, dst, op, kernel, new Point(-1, -1), iterations);
    return dst;
  }

  static Mat dilate(Mat src, Mat kernel) {
    Mat dst = new Mat();
    Imgproc.dilate(src, dst, kernel);
    return dst;
  }

  static Mat erode(Mat src, Mat kernel) {
    Mat dst = new Mat();
    Imgproc.erode(src, dst, kernel);
    return dst;
  }

  static Mat gaussian(Mat src, int ksize, double sigma) {
    Mat dst = new Mat();
    Imgproc.GaussianBlur(src, dst, new Size(ksize, ksize), sigma);
    return dst;
  }

  static Mat blur(Mat src, int ksize) {
    Mat dst = new Mat();
    Imgproc.blur(src, dst, new Size(ksize, ksize));
    return dst;
  }

  static List<MatOfPoint> externalContours(Mat binary) {
    List<MatOfPoint> contours = new ArrayList<>();
    Imgproc.findContours(binary.clone(), contours, new Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
    return contours;
  }

  static void fill(Mat target, MatOfPoint contour) {
    Imgproc.drawContours(target, List.of(contour), -1, new Scalar(255), Imgproc.FILLED);
  }

  static int countNonZero(Mat mask) {
    return Core.countNonZero(mask);
  }

  static Mat zeros(int rows, int cols) {
    return Mat.zeros(rows, cols, CvType.CV_8UC1);
  }

  /** {@code mat[y1:y2, x1:x2]} as an independent copy. */
  static Mat crop(Mat mat, int x1, int y1, int x2, int y2) {
    return mat.submat(y1, y2, x1, x2).clone();
  }

  /** {@code target[y1:y2, x1:x2] = value}. */
  static void fillRect(Mat target, int x1, int y1, int x2, int y2, double value) {
    if (x2 > x1 && y2 > y1) {
      target.submat(y1, y2, x1, x2).setTo(new Scalar(value));
    }
  }

  /** {@code target[y1:y2, x1:x2] = cv2.bitwise_or(target[y1:y2, x1:x2], patch)}. */
  static void orInto(Mat target, int x1, int y1, int x2, int y2, Mat patch) {
    Mat region = target.submat(y1, y2, x1, x2);
    Core.bitwise_or(region, patch, region);
  }
}
