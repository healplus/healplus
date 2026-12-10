package br.org.redisus.heal.ml.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import br.org.redisus.heal.ml.quality.QualityAssessment.Finding;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The Java gate must take the same decisions as {@code src/image_quality} on the synthetic fixtures
 * produced by {@code generate_quality_parity.py}, removed with the Python runtime and kept in Git history, including the near-threshold one.
 */
class QualityParityTest {

  private static final String FIXTURES = "/quality-parity/";

  /** Absolute tolerance per metric; decoding and float reductions may differ in the last digits. */
  private static final Map<String, Double> TOLERANCE = Map.ofEntries(
      Map.entry("width", 0.0),
      Map.entry("height", 0.0),
      Map.entry("analysis-width", 0.0),
      Map.entry("analysis-height", 0.0),
      Map.entry("sharpness", 0.5),
      Map.entry("brightness", 0.05),
      Map.entry("dark-fraction", 0.001),
      Map.entry("bright-fraction", 0.001),
      Map.entry("contrast", 1.0),
      Map.entry("glare-fraction", 0.001),
      Map.entry("lighting-spread", 0.001),
      Map.entry("noise", 0.5));

  static Stream<Arguments> fixtures() throws IOException {
    JsonNode expected = expected();
    List<Arguments> cases = new ArrayList<>();
    for (String name : expected.propertyNames()) {
      cases.add(Arguments.of(name, expected.get(name)));
    }
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fixtures")
  void matchesPythonDecisionAndMetrics(String name, JsonNode expected) throws IOException {
    byte[] jpeg;
    try (InputStream in = QualityParityTest.class.getResourceAsStream(FIXTURES + name + ".jpg")) {
      jpeg = in.readAllBytes();
    }
    JpegDecoder.DecodedImage image = JpegDecoder.decode(jpeg, "image/jpeg");
    QualityAssessment assessment;
    try {
      assessment = new ImageQualityAssessor().assess(image);
    } finally {
      image.bgr().release();
    }

    assertThat(assessment.status().name().toLowerCase()).isEqualTo(expected.get("status").asString());
    List<String> codes = assessment.findings().stream().map(Finding::code).sorted().toList();
    List<String> expectedCodes = new ArrayList<>();
    expected.get("findings").forEach(code -> expectedCodes.add(code.asString()));
    assertThat(codes).isEqualTo(expectedCodes);
    for (Map.Entry<String, Double> tolerance : TOLERANCE.entrySet()) {
      double python = expected.get("metrics").get(tolerance.getKey()).asDouble();
      assertThat(assessment.metrics().get(tolerance.getKey()))
          .as(tolerance.getKey())
          .isCloseTo(python, within(tolerance.getValue()));
    }
  }

  private static JsonNode expected() throws IOException {
    try (InputStream in = QualityParityTest.class.getResourceAsStream(FIXTURES + "expected.json")) {
      return new ObjectMapper().readTree(in);
    }
  }
}
