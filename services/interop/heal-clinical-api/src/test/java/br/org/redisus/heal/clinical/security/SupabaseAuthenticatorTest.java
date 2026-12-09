package br.org.redisus.heal.clinical.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SupabaseAuthenticatorTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final SupabaseClient supabase = mock(SupabaseClient.class);
  private final SupabaseAuthenticator authenticator = new SupabaseAuthenticator(supabase);

  private static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  @Test
  void rolesComeOnlyFromAppMetadata() {
    when(supabase.user("t")).thenReturn(json("""
        {"id":"u1","app_metadata":{"roles":["Nurse"],"redisus_role":"doctor"},
         "user_metadata":{"roles":["admin"],"role":"superadmin"}}"""));
    when(supabase.rpc("t", "current_session_is_active", java.util.Map.of())).thenReturn(json("true"));

    ClinicalUser user = authenticator.authenticate("t");

    assertThat(user.uid()).isEqualTo("u1");
    assertThat(user.roles()).containsExactlyInAnyOrder("nurse", "doctor");
    assertThat(user.canWriteClinicalData()).isTrue();
    assertThat(user.toString()).doesNotContain("t]").doesNotContain("token");
  }

  @Test
  void commaSeparatedRolesAreSplit() {
    assertThat(SupabaseAuthenticator.roles(json("{\"roles\":\"nurse, clinician\"}")))
        .containsExactlyInAnyOrder("nurse", "clinician");
  }

  @Test
  void userWithoutClinicalRoleCannotWrite() {
    assertThat(new ClinicalUser("u", java.util.Set.of("patient"), "t").canWriteClinicalData()).isFalse();
  }

  @Test
  void revokedSessionIsRejected() {
    when(supabase.user("t")).thenReturn(json("{\"id\":\"u1\"}"));
    when(supabase.rpc("t", "current_session_is_active", java.util.Map.of())).thenReturn(json("false"));
    assertThatThrownBy(() -> authenticator.authenticate("t")).isInstanceOf(SupabaseUnavailableException.class);
  }

  @Test
  void tokenWithoutIdentityIsRejectedBeforeTheSessionCheck() {
    when(supabase.user("t")).thenReturn(json("{\"id\":\"\"}"));
    assertThatThrownBy(() -> authenticator.authenticate("t")).isInstanceOf(SupabaseUnavailableException.class);
    verify(supabase, never()).rpc(org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.eq("current_session_is_active"), anyMap());
  }

  @Test
  void logoutRefusesATokenOfAnotherAccount() {
    when(supabase.user("t")).thenReturn(json("{\"id\":\"someone-else\"}"));
    ClinicalUser caller = new ClinicalUser("u1", java.util.Set.of(), "t");
    assertThatThrownBy(() -> authenticator.revokeSessions(caller)).isInstanceOf(SupabaseUnavailableException.class);
    verify(supabase, never()).logoutEverywhere("t");
  }
}
