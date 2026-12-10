package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.org.redisus.heal.clinical.ai.GenerativeModel;
import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unused",
    "heal.clinical-api.supabase-url=https://supabase.test",
    "heal.clinical-api.supabase-publishable-key=sb_publishable_test",
    "heal.clinical-api.allowed-origin=https://app.heal.test"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class SecurityBoundaryTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TOKEN = "synthetic-access-token-123";

  @Autowired MockMvc mvc;
  @MockitoBean SupabaseClient supabase;
  @MockitoBean GenerativeModel model;
  @MockitoBean AuditTrail auditTrail;

  @BeforeEach
  void signedIn() {
    when(supabase.configured()).thenReturn(true);
    when(supabase.user(TOKEN)).thenReturn(JSON.readTree("{\"id\":\"user-1\",\"app_metadata\":{\"roles\":[\"nurse\"]}}"));
    when(supabase.rpc(eq(TOKEN), eq("current_session_is_active"), anyMap()))
        .thenReturn(JSON.getNodeFactory().booleanNode(true));
    when(supabase.select(anyString(), anyString(), anyMap())).thenReturn(JSON.createArrayNode());
  }

  @Test
  void healthIsPublicAndCarriesHardeningHeaders() throws Exception {
    mvc.perform(get("/api/v1/health"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Frame-Options", "DENY"))
        .andExpect(header().string("Referrer-Policy", "no-referrer"))
        .andExpect(header().string("Cache-Control", "no-store"));
  }

  @Test
  void denialIsAuditedWithoutTheToken(CapturedOutput output) throws Exception {
    when(supabase.user("bad-token-xyz")).thenThrow(new br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException("x"));
    mvc.perform(post("/api/v1/ai-analysis").header("Authorization", "Bearer bad-token-xyz")
            .contentType(MediaType.APPLICATION_JSON).content("{\"prompt\":\"Dor sintética\"}"))
        .andExpect(status().isUnauthorized());

    ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
    verify(auditTrail).record(event.capture());
    assertThat(event.getValue().action()).isEqualTo("authorization_denied");
    assertThat(event.getValue().targetId()).isEqualTo("/api/v1/ai-analysis");
    assertThat(event.getValue().toString()).doesNotContain("bad-token-xyz").doesNotContain("Dor sintética");
    assertThat(output.getAll()).doesNotContain("bad-token-xyz").doesNotContain("Dor sintética");
  }

  @Test
  void auditFailureDoesNotChangeTheAnswer() throws Exception {
    org.mockito.Mockito.doThrow(new IllegalStateException("db down")).when(auditTrail).record(any());
    mvc.perform(post("/api/v1/ai-analysis")).andExpect(status().isUnauthorized());
  }

  @Test
  void unsafeRequestIdIsReplaced() throws Exception {
    String id = mvc.perform(get("/api/v1/health").header("X-Request-ID", "abc\r\nSet-Cookie: x=1"))
        .andReturn().getResponse().getHeader("X-Request-ID");
    assertThat(id).matches("[0-9a-f-]{36}");
    mvc.perform(get("/api/v1/health").header("X-Request-ID", "trace-12345678"))
        .andExpect(header().string("X-Request-ID", "trace-12345678"));
  }

  @Test
  void corsAllowsOnlyTheConfiguredOrigin() throws Exception {
    mvc.perform(options("/api/v1/ai-chat").header("Origin", "https://app.heal.test")
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", "authorization,content-type"))
        .andExpect(status().isOk())
        .andExpect(header().string("Access-Control-Allow-Origin", "https://app.heal.test"))
        .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
    mvc.perform(options("/api/v1/ai-chat").header("Origin", "https://evil.test")
            .header("Access-Control-Request-Method", "POST"))
        .andExpect(status().isForbidden());
  }

  @Test
  void chatWithPatientContextRequiresAVisiblePatient() throws Exception {
    mvc.perform(post("/api/v1/ai-chat").header("Authorization", "Bearer " + TOKEN)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"Oi\",\"context\":{\"patient_id\":\"pac-sintetico-9\"}}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("patient not found"));
    verify(supabase).select(TOKEN, "patients",
        Map.of("id", "eq.pac-sintetico-9", "archived", "is.false", "select", "id", "limit", "1"));
    verify(model, never()).generate(anyString(), anyString());
    verify(supabase, never()).rpc(anyString(), eq("append_chat_turn"), anyMap());
  }

  @Test
  void identifiersOutsideTheSafeAlphabetNeverReachPostgrest() throws Exception {
    mvc.perform(post("/api/v1/ai-chat").header("Authorization", "Bearer " + TOKEN)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"Oi\",\"conversation_id\":\"x,id.neq.0\"}"))
        .andExpect(status().isBadRequest());
    mvc.perform(get("/api/v1/ai-chat/history/a,b").header("Authorization", "Bearer " + TOKEN))
        .andExpect(status().isNotFound());
    verify(supabase, never()).select(anyString(), eq("ai_messages"), anyMap());
  }

  @Test
  void chatHistoryIsReadWithTheCallerToken() throws Exception {
    when(model.configured()).thenReturn(true);
    when(model.generate(anyString(), anyString())).thenReturn(Optional.of("ok"));
    mvc.perform(post("/api/v1/ai-chat").header("Authorization", "Bearer " + TOKEN)
            .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"Oi\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.conversation_id").isString());
    verify(supabase).rpc(eq(TOKEN), eq("append_chat_turn"), anyMap());
  }

  @Test
  void logoutRevokesAndAudits() throws Exception {
    mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + TOKEN))
        .andExpect(status().isNoContent());
    verify(supabase).logoutEverywhere(TOKEN);
    ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
    verify(auditTrail).record(event.capture());
    assertThat(event.getValue().action()).isEqualTo("session_revoked");
    assertThat(event.getValue().metadata()).containsEntry("reason_code", "user_logout");
  }
}
