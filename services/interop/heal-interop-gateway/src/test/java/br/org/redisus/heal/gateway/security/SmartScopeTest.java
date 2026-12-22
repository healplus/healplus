package br.org.redisus.heal.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SmartScopeTest {

  @Test
  void parsesV2ScopesWithInteractionLetters() {
    List<SmartScope> scopes = SmartScope.parse(List.of("patient/Observation.rs", "openid", "launch/patient"));

    assertThat(scopes).hasSize(1);
    assertThat(scopes.get(0).context()).isEqualTo(Context.PATIENT);
    assertThat(scopes.get(0).grants("Observation", Interaction.READ)).isTrue();
    assertThat(scopes.get(0).grants("Observation", Interaction.SEARCH)).isTrue();
    assertThat(scopes.get(0).grants("Observation", Interaction.CREATE)).isFalse();
  }

  @Test
  void mapsV1ReadAndWriteScopes() {
    SmartScope read = SmartScope.parse(List.of("user/Patient.read")).get(0);
    SmartScope write = SmartScope.parse(List.of("system/*.write")).get(0);

    assertThat(read.grants("Patient", Interaction.SEARCH)).isTrue();
    assertThat(read.grants("Patient", Interaction.UPDATE)).isFalse();
    assertThat(write.grants("Encounter", Interaction.CREATE)).isTrue();
    assertThat(write.grants("Encounter", Interaction.READ)).isFalse();
  }

  @Test
  void ignoresGranularAndMalformedScopes() {
    assertThat(SmartScope.parse(List.of("patient/Observation.rs?category=laboratory", "user/Patient", "x/y.z")))
        .isEmpty();
  }

  @Test
  void accessPrefersTheBroadestContext() {
    SmartAccess access =
        new SmartAccess("sub", "client", "human", "smart-app",
            SmartScope.parse(List.of("patient/Observation.r", "user/Observation.r")), Optional.of("p1"),
            Optional.of("Practitioner/1"), false, "https://idp.test");

    assertThat(access.grantFor("Observation", Interaction.READ)).contains(Context.USER);
    assertThat(access.grantFor("Observation", Interaction.CREATE)).isEmpty();
  }

  @Test
  void normalizesAbsoluteFhirUser() {
    assertThat(SmartAccessResolver.normalizeFhirUser("https://ehr.example/fhir/Practitioner/abc-1"))
        .contains("Practitioner/abc-1");
    assertThat(SmartAccessResolver.normalizeFhirUser("Device/1")).isEmpty();
  }
}
