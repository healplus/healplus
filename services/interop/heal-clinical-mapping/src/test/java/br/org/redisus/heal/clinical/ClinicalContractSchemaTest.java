package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The versioned contracts in contracts/clinical, validated as JSON Schema 2020-12 with format
 * assertions on. Each negative case is a value that must be refused rather than defaulted.
 */
class ClinicalContractSchemaTest {

  private static final Path ROOT = Path.of("..", "..", "..");
  private static final Path CONTRACTS = ROOT.resolve("contracts/clinical");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private static JsonNode read(Path path) {
    try {
      return JSON.readTree(Files.readString(path));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<Error> errors(Schema schema, JsonNode document) {
    return schema.validate(document, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
  }

  /** Copy of the example with one value replaced; path elements are field names or array indexes. */
  private static JsonNode with(JsonNode example, Object value, Object... path) {
    JsonNode copy = example.deepCopy();
    JsonNode target = copy;
    for (int i = 0; i < path.length - 1; i++) {
      target = path[i] instanceof Integer index ? target.get(index) : target.get((String) path[i]);
    }
    JsonNode node = JSON.valueToTree(value);
    Object last = path[path.length - 1];
    if (last instanceof Integer index) {
      ((ArrayNode) target).set(index, node);
    } else {
      ((ObjectNode) target).set((String) last, node);
    }
    return copy;
  }

  private static JsonNode without(JsonNode example, String section, String... fields) {
    ObjectNode copy = example.deepCopy();
    if (fields.length == 0) {
      copy.remove(section);
    } else {
      ((ObjectNode) copy.get(section)).remove(List.of(fields));
    }
    return copy;
  }

  @Nested
  class ClinicalCase {
    private final Schema schema = REGISTRY.getSchema(Files.readString(CONTRACTS.resolve("clinical-case.schema.json")));
    private final JsonNode example = read(CONTRACTS.resolve("examples/clinical-case.example.json"));

    ClinicalCase() throws IOException {}

    @Test
    void theExampleConforms() {
      assertThat(errors(schema, example)).isEmpty();
    }

    @Test
    void theExampleIsTheSyntheticCaseOfTheFhirMapper() {
      JsonNode fixture = read(Path.of("src/test/resources/fixtures/venous-ulcer-case.json"));
      assertThat(without(example, "contract_version")).isEqualTo(fixture);
    }

    static Stream<Arguments> invalidValues() {
      return Stream.of(
          Arguments.of(11, new Object[] {"evaluation", "pain_score"}),
          Arguments.of(-1, new Object[] {"evaluation", "pain_score"}),
          Arguments.of(5.5, new Object[] {"evaluation", "pain_score"}),
          Arguments.of("", new Object[] {"evaluation", "pain_score"}),
          Arguments.of(-0.1, new Object[] {"evaluation", "wound_area_cm2"}),
          Arguments.of("2,5", new Object[] {"evaluation", "depth_mm"}),
          Arguments.of(18, new Object[] {"evaluation", "push_score"}),
          Arguments.of(12, new Object[] {"evaluation", "bwat_score"}),
          Arguments.of(101, new Object[] {"evaluation", "health_score"}),
          Arguments.of("ulcera", new Object[] {"evaluation", "wound_type"}),
          Arguments.of("2026-04-19 14:30", new Object[] {"evaluation", "evaluation_date"}),
          Arguments.of("19/04/2026", new Object[] {"evaluation", "evaluation_date"}),
          Arguments.of("", new Object[] {"evaluation", "wound_location"}),
          Arguments.of(java.util.Map.of("granulation", 120), new Object[] {"evaluation", "tissue_composition"}),
          Arguments.of(List.of(java.util.Map.of("content_type", "image/gif")), new Object[] {"evaluation", "images"}),
          Arguments.of("", new Object[] {"patient", "birth_date"}),
          Arguments.of("14/08/1954", new Object[] {"patient", "birth_date"}),
          Arguments.of("123", new Object[] {"patient", "cpf"}),
          Arguments.of("", new Object[] {"patient", "name"}),
          Arguments.of("F", new Object[] {"patient", "gender"}),
          Arguments.of("2.0", new Object[] {"contract_version"}),
          Arguments.of("unknown", new Object[] {"care_plan", "status"}),
          Arguments.of("", new Object[] {"inference_result", "model_version"}),
          Arguments.of("Synthetic", new Object[] {"patient", "mother_name"}),
          Arguments.of("client supplied", new Object[] {"evaluation", "professional"}));
    }

    @ParameterizedTest
    @MethodSource("invalidValues")
    void invalidEmptyOrUnknownValuesAreRefusedNotDefaulted(Object value, Object[] path) {
      assertThat(errors(schema, with(example, value, path))).as(String.join(".", Stream.of(path).map(String::valueOf).toList())).isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"patient", "evaluation"})
    void requiredSectionsCannotBeMissing(String section) {
      assertThat(errors(schema, without(example, section))).isNotEmpty();
    }

    @Test
    void absentOptionalMeasurementsAreAcceptedWithoutDefaults() {
      JsonNode document = without(example, "evaluation", "wound_area_cm2", "depth_mm", "pain_score", "push_score", "bwat_score", "health_score");
      document = without(document, "patient", "cpf", "cns", "phone", "address", "birth_date");
      document = without(without(document, "care_plan"), "inference_result");
      assertThat(errors(schema, document)).isEmpty();
    }
  }

  @Nested
  class WoundAnalysisResult {
    private final JsonNode schemaNode = read(CONTRACTS.resolve("wound-analysis-result.schema.json"));
    private final Schema schema = REGISTRY.getSchema(schemaNode.toString());
    private final JsonNode example = read(CONTRACTS.resolve("examples/wound-analysis-result.example.json"));

    @Test
    void theExampleConforms() {
      assertThat(errors(schema, example)).isEmpty();
    }

    @Test
    void versionsHaveASingleValueAcrossTheSchemaAndTheJavaApi() throws IOException {
      String javaContract = Files.readString(ROOT.resolve(
          "services/interop/heal-clinical-api/src/main/java/br/org/redisus/heal/clinical/wound/WoundAnalysisContract.java"));
      assertThat(schemaNode.at("/properties/contract_version/const").asText()).isEqualTo(constant(javaContract, "CONTRACT_VERSION"));
      assertThat(example.get("model_version").asText()).isEqualTo(constant(javaContract, "MODEL_VERSION"));
    }

    private static String constant(String source, String name) {
      Matcher match = Pattern.compile(name + " = \"([^\"]+)\"").matcher(source);
      assertThat(match.find()).as(name).isTrue();
      return match.group(1);
    }

    static Stream<Arguments> resultsThatHideFallbackOrReview() {
      return Stream.of(
          Arguments.of(false, new Object[] {"safety", "decision_support_only"}),
          Arguments.of(false, new Object[] {"safety", "clinician_review_required"}),
          Arguments.of(false, new Object[] {"interpretation", "requires_expert_review"}),
          Arguments.of(false, new Object[] {"inference", "needs_expert_review"}),
          Arguments.of(false, new Object[] {"execution", "degraded"}),
          Arguments.of(List.of(), new Object[] {"execution", "fallback_reason_codes"}),
          Arguments.of("2.0", new Object[] {"contract_version"}),
          Arguments.of("analysis", new Object[] {"resource_type"}),
          Arguments.of(1.4, new Object[] {"inference", "confidence"}),
          Arguments.of(-1.0, new Object[] {"inference", "wound_area_cm2"}),
          Arguments.of("guessed", new Object[] {"inference", "wound_area_status"}),
          Arguments.of("unknown", new Object[] {"interpretation", "risk_level"}),
          Arguments.of(140, new Object[] {"tissues", 0, "percentage"}),
          Arguments.of("xyz", new Object[] {"metadata", "image_sha256"}),
          Arguments.of("http://example.test/image.png", new Object[] {"visuals", "detection", "data_url"}),
          Arguments.of("not empty for a valid wound", new Object[] {"rejection_reason"}));
    }

    @ParameterizedTest
    @MethodSource("resultsThatHideFallbackOrReview")
    void theContractRefusesResultsThatHideFallbackOrReview(Object value, Object[] path) {
      assertThat(errors(schema, with(example, value, path))).isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"execution", "safety", "inference", "interpretation", "visuals", "contract_version"})
    void aMissingRequiredFieldIsRefused(String field) {
      assertThat(errors(schema, without(example, field))).isNotEmpty();
    }

    @Test
    void aRejectedImageCarriesAReasonAndNoTissues() {
      ObjectNode document = example.deepCopy();
      document.put("is_valid_wound", false);
      document.put("rejection_reason", "Input Inválido — imagem vazia ou malformada.");
      document.putArray("tissues");
      document.putNull("border_analysis");
      for (String visual : List.of("detection", "segmentation", "combined")) {
        ((ObjectNode) document.get("visuals")).putNull(visual);
      }
      assertThat(errors(schema, document)).isEmpty();
      document.put("rejection_reason", "");
      assertThat(errors(schema, document)).isNotEmpty();
    }

    @Test
    void unknownAdditiveFieldsDoNotBreakConsumers() {
      ObjectNode document = example.deepCopy();
      document.putObject("future_optional_field").put("anything", true);
      assertThat(errors(schema, document)).isEmpty();
    }
  }
}
