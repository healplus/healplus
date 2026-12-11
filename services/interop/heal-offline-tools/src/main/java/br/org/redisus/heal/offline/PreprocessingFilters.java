package br.org.redisus.heal.offline;

import java.util.function.Consumer;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

enum PreprocessingFilters {
  ORIGINAL("original"), MEDIAN("median"), GAUSSIAN("gaussian"), EQUALIZED_GRAY("equalized_gray"),
  EQUALIZED_COLOR("equalized_color"), CLAHE_COLOR("clahe_color"), MEDIAN_EQUALIZED("median_equalized"),
  GAUSSIAN_EQUALIZED("gaussian_equalized"), MEDIAN_CLAHE("median_clahe"), GAUSSIAN_CLAHE("gaussian_clahe");

  private final String key;

  PreprocessingFilters(String key) {
    this.key = key;
  }

  String key() {
    return key;
  }

  void apply(Mat source, Mat target) {
    switch (this) {
      case ORIGINAL -> source.copyTo(target);
      case MEDIAN -> Imgproc.medianBlur(source, target, 5);
      case GAUSSIAN -> Imgproc.GaussianBlur(source, target, new Size(5, 5), 0);
      case EQUALIZED_GRAY -> {
        Imgproc.cvtColor(source, target, Imgproc.COLOR_BGR2GRAY);
        Imgproc.equalizeHist(target, target);
      }
      case EQUALIZED_COLOR -> luminance(source, target, false);
      case CLAHE_COLOR -> luminance(source, target, true);
      case MEDIAN_EQUALIZED, GAUSSIAN_EQUALIZED, MEDIAN_CLAHE, GAUSSIAN_CLAHE -> {
        var blurred = new Mat();
        try {
          var method = this == MEDIAN_EQUALIZED || this == MEDIAN_CLAHE ? MEDIAN : GAUSSIAN;
          method.apply(source, blurred);
          luminance(blurred, target, this == MEDIAN_CLAHE || this == GAUSSIAN_CLAHE);
        } finally {
          blurred.release();
        }
      }
    }
  }

  private static void luminance(Mat source, Mat target, boolean adaptive) {
    if (adaptive) {
      var algorithm = Imgproc.createCLAHE(2, new Size(8, 8));
      try {
        channel(source, target, Imgproc.COLOR_BGR2Lab, Imgproc.COLOR_Lab2BGR,
            luminance -> algorithm.apply(luminance, luminance));
      } finally {
        algorithm.collectGarbage();
        algorithm.clear();
      }
    } else {
      channel(source, target, Imgproc.COLOR_BGR2YCrCb, Imgproc.COLOR_YCrCb2BGR,
          luminance -> Imgproc.equalizeHist(luminance, luminance));
    }
  }

  private static void channel(Mat source, Mat target, int forward, int reverse, Consumer<Mat> filter) {
    var color = new Mat();
    var luminance = new Mat();
    try {
      Imgproc.cvtColor(source, color, forward);
      Core.extractChannel(color, luminance, 0);
      filter.accept(luminance);
      Core.insertChannel(luminance, color, 0);
      Imgproc.cvtColor(color, target, reverse);
    } finally {
      luminance.release();
      color.release();
    }
  }
}
