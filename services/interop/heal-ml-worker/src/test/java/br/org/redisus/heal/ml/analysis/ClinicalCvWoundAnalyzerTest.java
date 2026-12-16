package br.org.redisus.heal.ml.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.ml.worker.SourceImage;
import br.org.redisus.heal.ml.worker.TaskFailure;
import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import br.org.redisus.heal.wound.OpenCv;
import org.hl7.fhir.r4.model.DateTimeType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/** Synthetic images only. */
class ClinicalCvWoundAnalyzerTest {

  private final ClinicalCvWoundAnalyzer analyzer = new ClinicalCvWoundAnalyzer();

  @BeforeAll
  static void natives() {
    OpenCv.load();
  }

  private static SourceImage jpeg(Mat bgr, String contentType) {
    MatOfByte buffer = new MatOfByte();
    Imgcodecs.imencode(".jpg", bgr, buffer, new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 92));
    return new SourceImage("media-1", buffer.toArray(), contentType, "0".repeat(64), new DateTimeType("2026-01-01"));
  }

  /** Skin background with an irregular lesion of red, yellow and dark bands plus noise. */
  private static Mat syntheticWound() {
    Mat image = new Mat(270, 360, CvType.CV_8UC3, new Scalar(120, 150, 200));
    Point[] outline = new Point[24];
    for (int i = 0; i < outline.length; i++) {
      double angle = 2 * Math.PI * i / outline.length;
      double radius = 78 * (1 + 0.18 * Math.sin(3 * angle));
      outline[i] = new Point(190 + radius * Math.cos(angle), 135 + radius * Math.sin(angle));
    }
    Mat lesion = Mat.zeros(image.size(), CvType.CV_8UC1);
    Imgproc.fillPoly(lesion, java.util.List.of(new MatOfPoint(outline)), new Scalar(255));
    Mat bands = new Mat(image.size(), CvType.CV_8UC3, new Scalar(60, 50, 190));
    Imgproc.rectangle(bands, new Point(190, 0), new Point(230, 270), new Scalar(90, 200, 220), -1);
    Imgproc.rectangle(bands, new Point(230, 0), new Point(360, 270), new Scalar(25, 25, 32), -1);
    bands.copyTo(image, lesion);
    Mat noise = new Mat(image.size(), CvType.CV_16SC3);
    Core.randn(noise, 0, 10);
    Mat noisy = new Mat();
    image.convertTo(noisy, CvType.CV_16SC3);
    Core.add(noisy, noise, noisy);
    noisy.convertTo(image, CvType.CV_8UC3);
    Imgproc.GaussianBlur(image, image, new org.opencv.core.Size(3, 3), 0.8);
    return image;
  }

  @Test
  void reportsTheFourTissuesWithTheirClinicalNamesAndAMap() {
    WoundAnalyzer.Result result = analyzer.analyze(jpeg(syntheticWound(), "image/jpeg"));

    assertThat(result.tissues()).extracting(WoundAnalyzer.TissueShare::name).containsExactly(
        "Necrose de Coagulação (Escara)", "Esfacelo (Fibrina)", "Tecido de Granulação", "Epitelização");
    assertThat(result.tissues()).allSatisfy(t -> assertThat(t.percentage()).isBetween(0.0, 100.0));
    assertThat(result.woundAreaPixels()).isPositive();
    Mat map = Imgcodecs.imdecode(new MatOfByte(result.maskPng()), Imgcodecs.IMREAD_COLOR);
    assertThat(map.cols()).isEqualTo(360);
    assertThat(analyzer.modelVersion()).isEqualTo(ClinicalWoundAnalyzer.VERSION);
  }

  @Test
  void missingAutomaticBoundaryRejectsTheTaskInsteadOfReportingTheEntireFrame() {
    Mat input = new Mat(32, 32, CvType.CV_8UC3, new Scalar(120, 150, 200));
    Imgproc.rectangle(input, new Point(16, 0), new Point(31, 31), new Scalar(45, 50, 160), -1);
    SourceImage image = jpeg(input, "image/jpeg");
    input.release();
    assertThatThrownBy(() -> analyzer.analyze(image))
        .isInstanceOfSatisfying(TaskFailure.class, f -> {
          assertThat(f.rejected()).isTrue();
          assertThat(f.reason()).isEqualTo(ClinicalWoundAnalyzer.REJECT_NO_ROI);
        });
  }

  @Test
  void imageWithoutWoundFeaturesRejectsTheTask() {
    SourceImage flat = jpeg(new Mat(240, 320, CvType.CV_8UC3, new Scalar(128, 128, 128)), "image/jpeg");

    assertThatThrownBy(() -> analyzer.analyze(flat))
        .isInstanceOfSatisfying(TaskFailure.class, f -> {
          assertThat(f.rejected()).isTrue();
          assertThat(f.reason()).isEqualTo(ClinicalWoundAnalyzer.REJECT_NOT_WOUND);
        });
  }

  @Test
  void unsupportedOrCorruptImagesAreRejectedWithTheDecoderCode() {
    assertThatThrownBy(() -> analyzer.analyze(jpeg(syntheticWound(), "image/png")))
        .isInstanceOfSatisfying(TaskFailure.class, f -> assertThat(f.reason()).isEqualTo("image_unsupported_type"));
    SourceImage corrupt = new SourceImage("media-1", new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, 3}, "image/jpeg",
        "0".repeat(64), new DateTimeType("2026-01-01"));
    assertThatThrownBy(() -> analyzer.analyze(corrupt))
        .isInstanceOfSatisfying(TaskFailure.class, f -> assertThat(f.rejected()).isTrue());
  }
}
