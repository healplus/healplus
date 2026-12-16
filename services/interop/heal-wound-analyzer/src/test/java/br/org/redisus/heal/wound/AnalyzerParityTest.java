package br.org.redisus.heal.wound;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Compares every stage of the Java analyzer with outputs recorded from the Python analyzer
 * ({@code generate_analyzer_parity.py}, removed with the Python runtime and kept in Git history, synthetic images only).
 *
 * <p>Decisions (validity, lighting corrections, detections, Fitzpatrick class) must match exactly.
 * Masks and percentages get small budgets: NumPy sums float32 arrays pairwise and the reference
 * used a newer OpenCV build, so a few pixels on a threshold may fall on the other side.
 */
class AnalyzerParityTest {

  private static final String DIR = "/analyzer-parity/";
  /** Share of pixels allowed to differ in a binary mask or in the segmentation map. */
  private static final double MASK_BUDGET = 0.005;
  private static final double MAP_BUDGET = 0.01;
  /** Percentage points allowed per tissue. */
  private static final double TISSUE_BUDGET = 0.75;

  @BeforeAll
  static void loadNatives() {
    OpenCv.load();
  }

  static Stream<JsonNode> cases() throws IOException {
    return section("cases");
  }

  static Stream<JsonNode> segmentationCases() throws IOException {
    return section("segmentation_cases");
  }

  private static Stream<JsonNode> section(String key) throws IOException {
    try (InputStream in = AnalyzerParityTest.class.getResourceAsStream(DIR + "cases.json")) {
      JsonNode root = new ObjectMapper().readTree(in);
      List<JsonNode> list = new ArrayList<>();
      root.get(key).forEach(list::add);
      return list.stream();
    }
  }

  /** Segmentation fed with a known wound mask, to exercise epithelialization directly. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("segmentationCases")
  void segmentationMatchesPython(JsonNode c) throws IOException {
    String name = c.get("name").asString();
    Mat image = read(c.get("image").asString(), Imgcodecs.IMREAD_COLOR);
    Mat wound = read(c.get("wound").asString(), Imgcodecs.IMREAD_GRAYSCALE);
    TissueSegmenter.Segmentation segmentation = TissueSegmenter.segment(image, wound, WoundMasks.zones(wound), false);
    assertPercentages(name, segmentation, c.get("tissue_percentages"));
    assertThat(segmentation.percentages()[TissueSegmenter.EPITHELIALIZATION]).as(name).isGreaterThan(1.0);
    assertMask(name, "segmentation", segmentation.segmentationMap(),
        read(name + ".segmentation.png", Imgcodecs.IMREAD_COLOR), MAP_BUDGET);
  }

  private static void assertPercentages(String name, TissueSegmenter.Segmentation segmentation, JsonNode pcts) {
    String[] keys = {"necrosis", "slough", "granulation", "epithelialization"};
    for (int t = 0; t < 4; t++) {
      double expected = pcts.get(keys[t]).asDouble();
      double actual = segmentation.percentages()[t];
      report(name, keys[t], Math.abs(actual - expected));
      assertThat(actual).as(name + " " + keys[t]).isCloseTo(expected, org.assertj.core.data.Offset.offset(TISSUE_BUDGET));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void matchesPythonStages(JsonNode c) throws IOException {
    String name = c.get("name").asString();
    Mat input = read(c.get("input").asString(), Imgcodecs.IMREAD_COLOR);
    if (c.has("upscale_nearest")) {
      Mat big = new Mat();
      Imgproc.resize(input, big, new Size(c.get("upscale_nearest").get(0).asInt(), c.get("upscale_nearest").get(1).asInt()),
          0, 0, Imgproc.INTER_NEAREST);
      input = big;
    }
    ClinicalWoundAnalyzer.Stages s = ClinicalWoundAnalyzer.run(input);
    if (!c.get("valid").asBoolean()) {
      assertThat(s.rejection).as(name).isEqualTo(ClinicalWoundAnalyzer.REJECT_NOT_WOUND);
      return;
    }
    // Intentional safety difference from the recorded Python result: no full-frame fallback.
    if (name.equals("full_frame_close_up")) {
      assertThat(c.get("detections").size()).isZero();
      assertThat(s.detections).isEmpty();
      assertThat(s.rejection).isEqualTo(ClinicalWoundAnalyzer.REJECT_NO_ROI);
      assertThat(s.woundMask).isNull();
      assertThat(s.segmentation).isNull();
      return;
    }
    assertThat(s.rejection).as(name).isNull();

    JsonNode size = c.get("analysis_size");
    assertThat(new int[] {s.analysisImage.cols(), s.analysisImage.rows()}).as(name + " size")
        .containsExactly(size.get(0).asInt(), size.get(1).asInt());

    JsonNode lighting = c.get("lighting");
    List<String> corrections = new ArrayList<>();
    lighting.get("corrections").forEach(n -> corrections.add(n.asString()));
    assertThat(s.lighting.corrections()).as(name + " corrections").isEqualTo(corrections);
    assertThat(s.lighting.meanBrightness()).as(name + " brightness")
        .isCloseTo(lighting.get("mean_brightness").asDouble(), org.assertj.core.data.Offset.offset(0.05));
    assertThat(s.lighting.colorTemperatureK()).isEqualTo(lighting.get("color_temperature_k").asInt());

    JsonNode means = c.get("enhanced_channel_means");
    double[] javaMeans = Core.mean(s.enhanced).val;
    for (int i = 0; i < 3; i++) {
      report(name, "enhanced mean " + i, Math.abs(javaMeans[i] - means.get(i).asDouble()));
      assertThat(javaMeans[i]).as(name + " enhanced mean " + i).isCloseTo(means.get(i).asDouble(),
          org.assertj.core.data.Offset.offset(0.5));
    }

    JsonNode detections = c.get("detections");
    assertThat(s.detections).as(name + " detections").hasSize(detections.size());
    for (int i = 0; i < detections.size(); i++) {
      JsonNode bbox = detections.get(i).get("bbox");
      WoundDetector.Detection d = s.detections.get(i);
      assertThat(new int[] {d.x1(), d.y1(), d.x2(), d.y2()}).as(name + " bbox " + i)
          .containsExactly(bbox.get(0).asInt(), bbox.get(1).asInt(), bbox.get(2).asInt(), bbox.get(3).asInt());
      assertThat(d.confidence()).as(name + " confidence " + i)
          .isCloseTo(detections.get(i).get("confidence").asDouble(), org.assertj.core.data.Offset.offset(0.02));
    }

    assertMask(name, "roi", s.roiMask, read(name + ".roi.png", Imgcodecs.IMREAD_GRAYSCALE), MASK_BUDGET);
    assertMask(name, "wound", s.woundMask, read(name + ".wound.png", Imgcodecs.IMREAD_GRAYSCALE), MASK_BUDGET);

    JsonNode skin = c.get("skin_tone");
    assertThat(s.segmentation.fitzpatrick()).as(name + " fitzpatrick").isEqualTo(skin.get("fitzpatrick").asString());

    assertPercentages(name, s.segmentation, c.get("tissue_percentages"));
    assertMask(name, "segmentation", s.segmentation.segmentationMap(),
        read(name + ".segmentation.png", Imgcodecs.IMREAD_COLOR), MAP_BUDGET);
  }

  private static void assertMask(String name, String stage, Mat actual, Mat expected, double budget) {
    assertThat(actual.size()).as(name + " " + stage + " size").isEqualTo(expected.size());
    Mat diff = new Mat();
    Core.absdiff(actual, expected, diff);
    if (diff.channels() > 1) {
      Mat gray = new Mat();
      Imgproc.cvtColor(diff, gray, Imgproc.COLOR_BGR2GRAY);
      Imgproc.threshold(gray, gray, 0, 255, Imgproc.THRESH_BINARY);
      diff = gray;
    }
    double share = Core.countNonZero(diff) / (double) diff.total();
    report(name, stage, share);
    assertThat(share).as(name + " " + stage + " differing pixels").isLessThanOrEqualTo(budget);
  }

  private static void report(String name, String stage, double value) {
    if (Boolean.getBoolean("parity.verbose")) {
      System.out.printf("PARITY %-28s %-16s %.6f%n", name, stage, value);
    }
  }

  private static Mat read(String file, int flags) throws IOException {
    try (InputStream in = AnalyzerParityTest.class.getResourceAsStream(DIR + file)) {
      assertThat(in).as(file).isNotNull();
      return Imgcodecs.imdecode(new MatOfByte(in.readAllBytes()), flags);
    }
  }
}
