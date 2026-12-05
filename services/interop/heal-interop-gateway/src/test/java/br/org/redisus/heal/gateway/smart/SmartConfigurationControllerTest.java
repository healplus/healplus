package br.org.redisus.heal.gateway.smart;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.gateway.config.GatewayProperties;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Deployments without an authorization server must start and simply not offer SMART App Launch. */
class SmartConfigurationControllerTest {

  @Test
  void returnsNotFoundWhenTheAuthorizationServerIsNotConfigured() {
    var controller = new SmartConfigurationController(properties(new GatewayProperties.Smart(null, null, null, null, null, null, null)));

    assertThat(controller.configuration().getStatusCode().value()).isEqualTo(404);
  }

  @Test
  void publishesDiscoveryWhenConfigured() {
    var controller = new SmartConfigurationController(properties(new GatewayProperties.Smart(
        URI.create("https://idp.test"), URI.create("https://idp.test/authorize"), URI.create("https://idp.test/token"),
        null, null, null, null)));

    var response = controller.configuration();

    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getBody()).containsEntry("token_endpoint", "https://idp.test/token")
        .doesNotContainKey("jwks_uri");
  }

  private static GatewayProperties properties(GatewayProperties.Smart smart) {
    return new GatewayProperties(URI.create("https://interop.test/fhir"), null, smart, List.of(), null, null, null, null);
  }
}
