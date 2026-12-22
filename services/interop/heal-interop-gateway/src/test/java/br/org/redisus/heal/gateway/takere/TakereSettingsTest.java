package br.org.redisus.heal.gateway.takere;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TakereSettingsTest {
  private static final String ISSUER = "https://id.test";
  private final String secret = UUID.randomUUID().toString();

  private Partner partner(String url) {
    return new Partner(ISSUER, "client-a", "requester-a", "heal", URI.create(url), secret);
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://plain.test/hook", "https://user@example.test/hook",
      "https://example.test/hook?key=value", "https://example.test/hook#fragment", "/no-host"})
  void rejectsUntrustedTargetsEvenInSimulation(String endpoint) {
    assertThatThrownBy(() -> new TakereSettings(List.of(partner(endpoint)), true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void internalHttpRequiresSimulationAndConfigurationDoesNotPrintSecrets() {
    var routes = List.of(partner("http://simulator:3000/hooks/a"));
    assertThatThrownBy(() -> new TakereSettings(routes, false)).isInstanceOf(IllegalArgumentException.class);
    assertThat(new TakereSettings(routes, true).toString()).doesNotContain(secret);
  }

  @Test
  void signingCredentialsCannotBeSharedAcrossOrganizations() {
    var second = new Partner(ISSUER, "client-b", "requester-b", "heal", URI.create("https://b.test"), secret);
    assertThatThrownBy(() -> new TakereSettings(List.of(partner("https://a.test"), second), false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsTheSameClientNameFromAnotherIssuerOrContext() {
    Partner partner = partner("https://a.test");
    TakereSettings settings = new TakereSettings(List.of(partner), false);
    assertThat(settings.partner(identity(ISSUER, "client-a", null))).contains(partner);
    for (var mismatch : List.of(identity("https://other.test", "client-a", null),
        identity(ISSUER, "other-subject", null), identity(ISSUER, "client-a", "p1"))) {
      assertThatThrownBy(() -> settings.partner(mismatch)).isInstanceOf(AccessDeniedProblem.class);
    }
  }

  private static SmartAccess identity(String issuer, String subject, String patient) {
    return new SmartAccess(subject, "client-a", "system", "system-client", List.of(), Optional.ofNullable(patient),
        Optional.empty(), false, issuer);
  }
}
