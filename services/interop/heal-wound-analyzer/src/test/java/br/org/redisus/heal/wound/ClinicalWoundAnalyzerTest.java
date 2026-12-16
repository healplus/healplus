package br.org.redisus.heal.wound;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

class ClinicalWoundAnalyzerTest {

  private final ClinicalWoundAnalyzer analyzer = new ClinicalWoundAnalyzer();

  private static Mat fixture(String name) throws IOException {
    try (InputStream in = ClinicalWoundAnalyzerTest.class.getResourceAsStream("/analyzer-parity/" + name + ".png")) {
      return Imgcodecs.imdecode(new MatOfByte(in.readAllBytes()), Imgcodecs.IMREAD_COLOR);
    }
  }

  @Test
  void rejectsMalformedInputWithStableCode() {
    assertThat(analyzer.analyze(null).rejection()).isEqualTo(ClinicalWoundAnalyzer.REJECT_INPUT);
    assertThat(analyzer.analyze(new Mat()).rejection()).isEqualTo(ClinicalWoundAnalyzer.REJECT_INPUT);
    assertThat(analyzer.analyze(new Mat(15, 200, CvType.CV_8UC3, new Scalar(40, 60, 180))).rejection())
        .isEqualTo(ClinicalWoundAnalyzer.REJECT_INPUT);
    assertThat(analyzer.analyze(new Mat(64, 64, CvType.CV_8UC1, new Scalar(90))).rejection())
        .isEqualTo(ClinicalWoundAnalyzer.REJECT_INPUT);
    assertThat(analyzer.analyze(new Mat(64, 64, CvType.CV_16UC3, new Scalar(900, 900, 900))).rejection())
        .isEqualTo(ClinicalWoundAnalyzer.REJECT_INPUT);
  }

  @Test
  void aCloseUpWithNoDetectedBoundaryIsNotAFullFrameWound() throws IOException {
    Mat input = fixture("full_frame_close_up");
    try {
      ClinicalWoundAnalyzer.Report report = analyzer.analyze(input);
      assertThat(report.valid()).isFalse();
      assertThat(report.rejection()).isEqualTo("automatic_roi_unavailable");
      assertThat(report.woundAreaPixels()).isZero();
      assertThat(report.tissues()).isEmpty();
      assertThat(report.segmentationPng()).isNull();
    } finally {
      input.release();
    }
  }

  @Test
  void anEmptyManualMaskDoesNotSilentlyReenableAutomaticDetection() throws IOException {
    Mat image = fixture("mixed_light_skin");
    Mat empty = Mat.zeros(image.rows(), image.cols(), CvType.CV_8UC1);
    try {
      ManualRoi manual = new ManualRoi(java.util.List.of(empty), java.util.List.of(), java.util.Map.of());
      var result = analyzer.analyzeDetailed(image, manual);
      assertThat(result.valid()).isFalse();
      assertThat(result.rejection()).isEqualTo(ClinicalWoundAnalyzer.REJECT_EMPTY_AREA);
      assertThat(result.primaryTissue()).isNull();
      assertThat(result.detectionJpeg()).isNull();
    } finally {
      empty.release();
      image.release();
    }
  }

  @Test
  void rejectsImagesWithoutWoundFeatures() {
    ClinicalWoundAnalyzer.Report report = analyzer.analyze(new Mat(240, 320, CvType.CV_8UC3, new Scalar(128, 128, 128)));
    assertThat(report.valid()).isFalse();
    assertThat(report.rejection()).isEqualTo(ClinicalWoundAnalyzer.REJECT_NOT_WOUND);
    assertThat(report.tissues()).isEmpty();
    assertThat(report.segmentationPng()).isNull();
  }

  @Test
  void reportsTissuesInClinicalOrderWithAMapOfTheAnalyzedSize() throws IOException {
    ClinicalWoundAnalyzer.Report report = analyzer.analyze(fixture("mixed_light_skin"));
    assertThat(report.valid()).isTrue();
    assertThat(report.tissues()).extracting(ClinicalWoundAnalyzer.TissueShare::tissue)
        .containsExactly(ClinicalWoundAnalyzer.Tissue.values());
    double sum = report.tissues().stream().mapToDouble(ClinicalWoundAnalyzer.TissueShare::percentage).sum();
    assertThat(sum).isBetween(0.0, 100.0 + 1e-9);
    assertThat(report.tissues()).allSatisfy(t -> assertThat(t.percentage()).isBetween(0.0, 100.0));
    assertThat(report.woundAreaPixels()).isPositive();
    Mat map = Imgcodecs.imdecode(new MatOfByte(report.segmentationPng()), Imgcodecs.IMREAD_COLOR);
    assertThat(map.cols()).isEqualTo(360);
    assertThat(map.rows()).isEqualTo(270);
  }

  @Test
  void largeImagesAreAnalyzedAtMostAt1024Pixels() throws IOException {
    Mat big = new Mat();
    Imgproc.resize(fixture("large_resized"), big, new org.opencv.core.Size(1200, 900), 0, 0, Imgproc.INTER_NEAREST);
    Mat map = Imgcodecs.imdecode(new MatOfByte(analyzer.analyze(big).segmentationPng()), Imgcodecs.IMREAD_COLOR);
    assertThat(Math.max(map.cols(), map.rows())).isEqualTo(1024);
  }

  @Test
  void acceptsBgraLikeBgr() throws IOException {
    Mat bgr = fixture("granulation_dominant");
    Mat bgra = new Mat();
    Imgproc.cvtColor(bgr, bgra, Imgproc.COLOR_BGR2BGRA);
    assertThat(analyzer.analyze(bgra).tissues()).isEqualTo(analyzer.analyze(bgr).tissues());
  }

  @Test
  void resultDoesNotDependOnPreviouslyAnalyzedImages() throws IOException {
    Mat first = fixture("necrosis_dark_skin");
    ClinicalWoundAnalyzer.Report alone = new ClinicalWoundAnalyzer().analyze(first);
    analyzer.analyze(fixture("underexposed"));
    analyzer.analyze(fixture("specular_highlights"));
    ClinicalWoundAnalyzer.Report after = analyzer.analyze(first);
    assertThat(after.tissues()).isEqualTo(alone.tissues());
    assertThat(after.woundAreaPixels()).isEqualTo(alone.woundAreaPixels());
    assertThat(after.segmentationPng()).isEqualTo(alone.segmentationPng());
  }

  @Test
  void doesNotModifyTheInput() throws IOException {
    Mat input = fixture("warm_light");
    Mat copy = input.clone();
    analyzer.analyze(input);
    Mat diff = new Mat();
    Core.absdiff(input, copy, diff);
    assertThat(Core.countNonZero(diff.reshape(1))).isZero();
  }
}
