package br.org.redisus.heal.wound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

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
 * Compares the complete report (justification, health score, borders, trace, regions of interest,
 * overlays) with the one recorded from the Python analyzer
 * ({@code generate_report_parity.py}, removed with the Python runtime and kept in Git history, synthetic images only), with automatic and
 * manual regions of interest.
 */
class ReportParityTest {

  private static final String DIR = "/report-parity/";
  private static final ObjectMapper JSON = new ObjectMapper();
  /** Percentage points allowed per tissue, as in {@link AnalyzerParityTest}. */
  private static final double TISSUE_BUDGET = 0.75;

  @BeforeAll
  static void loadNatives() {
    OpenCv.load();
  }

  static Stream<JsonNode> cases() throws IOException {
    try (InputStream in = ReportParityTest.class.getResourceAsStream(DIR + "cases.json")) {
      List<JsonNode> list = new ArrayList<>();
      JSON.readTree(in).get("cases").forEach(list::add);
      return list.stream();
    }
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void reportMatchesPython(JsonNode c) throws IOException {
    String name = c.get("name").asString();
    JsonNode expected = c.get("expected");
    Mat image = fixture(c.get("fixture").asString());

    ManualRoi manual = ManualRoi.NONE;
    if (c.has("manual_masks")) {
      List<Mat> masks = new ArrayList<>();
      c.get("manual_masks").forEach(n -> masks.add(read(DIR, n.asString(), Imgcodecs.IMREAD_GRAYSCALE)));
      List<java.util.Map<String, Object>> metadata = new ArrayList<>();
      c.get("roi_metadata_list").forEach(n -> metadata.add(JSON.convertValue(n, java.util.Map.class)));
      java.util.Map<String, Object> summary = c.get("roi_summary").isNull()
          ? java.util.Map.of() : JSON.convertValue(c.get("roi_summary"), java.util.Map.class);
      manual = new ManualRoi(masks, metadata, summary);
    }

    ClinicalWoundAnalyzer.Analysis a = new ClinicalWoundAnalyzer().analyzeDetailed(image, manual);

    // The legacy analyzer labelled the entire frame when it found no candidates.
    if (name.equals("full_frame_close_up")) {
      assertThat(a.valid()).isFalse();
      assertThat(a.rejection()).isEqualTo(ClinicalWoundAnalyzer.REJECT_NO_ROI);
      assertThat(a.roi()).isNull();
      assertThat(a.primaryTissue()).isNull();
      assertThat(a.tissues()).isEmpty();
      assertThat(a.detectionJpeg()).isNull();
      return;
    }
    assertThat(a.valid()).as(name + " valid").isEqualTo(expected.get("valid").asBoolean());
    if (!a.valid()) {
      return;
    }
    assertThat(a.woundAreaPixels()).as(name + " area").isEqualTo(expected.get("wound_area_px").asLong());
    assertThat(a.primaryTissue().displayName()).as(name + " primary").isEqualTo(expected.get("primary_tissue").asString());
    assertThat(a.healthScore()).as(name + " health").isCloseTo(expected.get("health_score").asDouble(), within(1.0));

    JsonNode tissues = expected.get("tissues");
    for (int i = 0; i < 4; i++) {
      ClinicalWoundAnalyzer.Tissue t = a.tissues().get(i).tissue();
      JsonNode e = tissues.get(i);
      assertThat(t.displayName()).isEqualTo(e.get("name").asString());
      assertThat(t.nameEn()).isEqualTo(e.get("name_en").asString());
      assertThat(t.colorHex()).isEqualTo(e.get("color_hex").asString());
      assertThat(t.description()).isEqualTo(e.get("description").asString());
      assertThat(t.clinicalAction()).isEqualTo(e.get("clinical_action").asString());
      assertThat(a.tissues().get(i).percentage()).as(name + " " + t.key())
          .isCloseTo(e.get("percentage").asDouble(), within(TISSUE_BUDGET));
    }

    JsonNode border = expected.get("border_analysis");
    assertThat(a.border().maceration()).as(name + " maceration").isEqualTo(border.get("maceration").asBoolean());
    assertThat(a.border().inflammation()).as(name + " inflammation").isEqualTo(border.get("inflammation").asBoolean());
    assertThat(a.border().regularBorders()).as(name + " regular").isEqualTo(border.get("regular_borders").asBoolean());
    assertThat(a.border().description()).isEqualTo(border.get("description").asString());

    assertThat(a.primaryJustification()).as(name + " justification")
        .isEqualTo(expected.get("primary_justification").asString());

    JsonNode trace = expected.get("tissue_analysis_trace");
    assertThat(a.tissueTrace().get("criteria")).isEqualTo(JSON.convertValue(trace.get("criteria"), java.util.List.class));
    assertThat((double) a.tissueTrace().get("coverage_pct")).isCloseTo(trace.get("coverage_pct").asDouble(), within(TISSUE_BUDGET * 4));
    assertThat(a.tissueTrace().keySet()).as(name + " trace keys")
        .containsExactlyElementsOf(JSON.convertValue(trace, java.util.Map.class).keySet());

    assertThat(a.woundSegmentation()).isEqualTo(JSON.convertValue(expected.get("wound_segmentation"), java.util.Map.class));
    assertRegion(name, a.roi(), expected.get("roi"));
    assertThat(a.rois()).as(name + " rois").hasSize(expected.get("rois").size());
    for (int i = 0; i < a.rois().size(); i++) {
      assertRegion(name + " roi " + i, a.rois().get(i), expected.get("rois").get(i));
    }
    assertThat(a.manualRoi()).isEqualTo(c.has("manual_masks") && c.get("manual_masks").size() > 0);

    if (ReportParityTest.class.getResource(DIR + name + ".detection.jpg") != null) {
      assertImage(name + " detection", a.detectionJpeg(), read(DIR, name + ".detection.jpg", Imgcodecs.IMREAD_COLOR));
      assertImage(name + " combined", a.combinedJpeg(), read(DIR, name + ".combined.jpg", Imgcodecs.IMREAD_COLOR));
    }
    assertThat(a.segmentationPng()).isNotEmpty();
  }

  private static void assertRegion(String label, java.util.Map<String, Object> actual, JsonNode expected) {
    assertThat(actual).as(label).isNotNull();
    assertThat(actual.get("source")).as(label + " source").isEqualTo(expected.get("source").asString());
    assertThat(actual.get("confirmed")).as(label + " confirmed").isEqualTo(expected.get("confirmed").asBoolean());
    assertThat(actual.get("analysis_width")).isEqualTo(expected.get("analysis_width").asInt());
    assertThat(actual.get("analysis_height")).isEqualTo(expected.get("analysis_height").asInt());
    assertThat(((Number) actual.get("area_px")).doubleValue()).as(label + " area")
        .isCloseTo(expected.get("area_px").asDouble(), within(expected.get("area_px").asDouble() * 0.005 + 1));
    if (expected.has("selection_count")) {
      assertThat(actual.get("selection_count")).isEqualTo(expected.get("selection_count").asInt());
      assertThat(actual.get("tools")).isEqualTo(JSON.convertValue(expected.get("tools"), java.util.List.class));
    }
    if (expected.has("tool")) {
      assertThat(actual.get("tool")).isEqualTo(expected.get("tool").asString());
    }
    assertThat(actual.keySet()).as(label + " keys").containsExactlyInAnyOrderElementsOf(
        JSON.convertValue(expected, java.util.Map.class).keySet());
  }

  /** Mean absolute difference over all channels; JPEG decoders may differ by a rounding step. */
  private static void assertImage(String label, byte[] actualJpeg, Mat expected) {
    Mat actual = Imgcodecs.imdecode(new MatOfByte(actualJpeg), Imgcodecs.IMREAD_COLOR);
    assertThat(actual.size()).as(label + " size").isEqualTo(expected.size());
    Mat diff = new Mat();
    Core.absdiff(actual, expected, diff);
    double mean = Core.mean(diff).val[0] + Core.mean(diff).val[1] + Core.mean(diff).val[2];
    if (Boolean.getBoolean("parity.verbose")) {
      System.out.printf("PARITY %-34s mean abs diff %.4f%n", label, mean / 3);
    }
    assertThat(mean / 3).as(label + " mean absolute difference").isLessThan(1.5);
  }

  /** The image the Python API hands to the analyzer for this fixture. */
  private static Mat fixture(String fixture) throws IOException {
    JsonNode meta = null;
    try (InputStream in = ReportParityTest.class.getResourceAsStream("/analyzer-parity/cases.json")) {
      for (JsonNode n : JSON.readTree(in).get("cases")) {
        if (n.get("name").asString().equals(fixture)) {
          meta = n;
        }
      }
    }
    assertThat(meta).as(fixture).isNotNull();
    Mat image = read("/analyzer-parity/", meta.get("input").asString(), Imgcodecs.IMREAD_COLOR);
    if (meta.has("upscale_nearest")) {
      Mat resized = new Mat();
      Imgproc.resize(image, resized,
          new Size(meta.get("upscale_nearest").get(0).asInt(), meta.get("upscale_nearest").get(1).asInt()), 0, 0,
          Imgproc.INTER_NEAREST);
      image = resized;
    }
    return image;
  }

  private static Mat read(String dir, String file, int flags) {
    try (InputStream in = ReportParityTest.class.getResourceAsStream(dir + file)) {
      assertThat(in).as(file).isNotNull();
      return Imgcodecs.imdecode(new MatOfByte(in.readAllBytes()), flags);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
