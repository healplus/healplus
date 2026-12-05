package br.org.redisus.heal.fhir.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ServiceTokenRegistryTest {

  private static final String ML_TOKEN = "ml-token-0123456789abcdefghijklmnopqrstuvwxyz";

  @Test
  void resolvesRoleFromTokenDigest() {
    ServiceTokenRegistry registry =
        ServiceTokenRegistry.parse("ml-platform:" + ServiceTokenRegistry.sha256Hex(ML_TOKEN));
    assertThat(registry.authenticate(ML_TOKEN)).contains(ServiceRole.ML_PLATFORM);
    assertThat(registry.authenticate(ML_TOKEN + "x")).isEmpty();
    assertThat(registry.authenticate("short")).isEmpty();
    assertThat(registry.authenticate(null)).isEmpty();
  }

  @Test
  void rejectsMalformedConfiguration() {
    assertThatThrownBy(() -> ServiceTokenRegistry.parse("ml-platform:abc")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ServiceTokenRegistry.parse("root:" + "a".repeat(64)))
        .isInstanceOf(IllegalArgumentException.class);
    String digest = "b".repeat(64);
    assertThatThrownBy(() -> ServiceTokenRegistry.parse("gateway:" + digest + ",gateway:" + digest))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void extractsBearerToken() {
    assertThat(ServiceTokenRegistry.bearerToken("Bearer abc.def")).contains("abc.def");
    assertThat(ServiceTokenRegistry.bearerToken("bearer abc")).contains("abc");
    assertThat(ServiceTokenRegistry.bearerToken("Basic abc")).isEmpty();
    assertThat(ServiceTokenRegistry.bearerToken(null)).isEmpty();
  }

  @Test
  void correlationIdsAreTechnicalAndBounded() {
    assertThat(CorrelationIds.acceptOrGenerate("req-12345678")).isEqualTo("req-12345678");
    assertThat(CorrelationIds.acceptOrGenerate("João da Silva")).isNotEqualTo("João da Silva");
    assertThat(CorrelationIds.isValid("x".repeat(129))).isFalse();
  }
}
