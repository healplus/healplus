package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.junit.jupiter.api.Test;

/** The example of the canonical clinical case (contracts/clinical) is what the FHIR export consumes. */
class CanonicalCaseContractTest {

  private static final Path EXAMPLE =
      Path.of("..", "..", "..", "contracts", "clinical", "examples", "clinical-case.example.json");

  @SuppressWarnings("unchecked")
  private static Map<String, Object> example() throws IOException {
    return (Map<String, Object>) JsonPath.parse(Files.readString(EXAMPLE)).json();
  }

  @Test
  void theSharedExampleMapsToABundleThatSatisfiesTheContract() throws IOException {
    Map<String, Object> example = example();
    assertThat(example.get("contract_version")).isEqualTo("1.0");

    Bundle bundle = new WoundCaseMapper(Fixtures.CLOCK).map(Fixtures.input(example), Bundle.BundleType.COLLECTION);

    assertThat(new WoundBundleContract(FhirContext.forR4Cached()).violations(bundle)).isEmpty();
    assertThat(bundle.getEntry()).isNotEmpty();
  }

  @Test
  void theExampleAndTheMapperFixtureAreTheSameSyntheticCase() throws IOException {
    Map<String, Object> shared = new java.util.LinkedHashMap<>(example());
    shared.remove("contract_version");
    assertThat(shared).isEqualTo(Fixtures.venousUlcerCase());
  }
}
