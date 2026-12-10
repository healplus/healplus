package br.org.redisus.heal.clinical;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import br.org.redisus.heal.clinical.ai.GenerativeModel;
import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Replays the answers recorded from the Flask API ({@code generate_api_parity.py}, removed with the Python runtime and kept in Git history) against the
 * Java API: same status, media type, cache policy and JSON body (request ids and timestamps vary).
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unused",
    "heal.clinical-api.supabase-url=https://supabase.test",
    "heal.clinical-api.supabase-publishable-key=sb_publishable_test"})
@AutoConfigureMockMvc
class ApiParityTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Map<String, String> ROLES = Map.of("user-clinician", "nurse");

  @Autowired MockMvc mvc;
  @MockitoBean SupabaseClient supabase;
  @MockitoBean GenerativeModel model;
  @MockitoBean AuditTrail auditTrail;

  static Stream<JsonNode> cases() throws Exception {
    try (InputStream in = ApiParityTest.class.getResourceAsStream("/api-parity/cases.json")) {
      List<JsonNode> cases = new ArrayList<>();
      JSON.readTree(in).forEach(cases::add);
      return cases.stream();
    }
  }

  @ParameterizedTest(name = "{index}: {0}")
  @MethodSource("cases")
  void matchesFlask(JsonNode item) throws Exception {
    JsonNode scenario = item.get("scenario");
    arrange(scenario);

    MockHttpServletRequestBuilder call = request(HttpMethod.valueOf(item.get("method").asString()), item.get("path").asString());
    if (!scenario.get("user").isNull()) {
      call.header("Authorization", "Bearer synthetic-token");
    }
    if (!item.get("content_type").isNull()) {
      call.contentType(item.get("content_type").asString());
    }
    if (!item.get("body").isNull()) {
      call.content(item.get("body").asString().getBytes(StandardCharsets.UTF_8));
    }
    MockHttpServletResponse response = mvc.perform(call).andReturn().getResponse();
    JsonNode expected = item.get("expected");

    assertThat(response.getStatus()).as(item.get("name").asString()).isEqualTo(expected.get("status").asInt());
    assertThat(response.getHeader("Cache-Control")).isEqualTo(expected.get("cache_control").asString());
    assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    if (response.getStatus() == 204) {
      assertThat(response.getContentAsByteArray()).isEmpty();
      return;
    }
    assertThat(MediaType.parseMediaType(response.getContentType()).getSubtype())
        .isEqualTo(MediaType.parseMediaType(expected.get("content_type").asString()).getSubtype());
    if (!expected.get("retry_after").isNull()) {
      assertThat(response.getHeader("Retry-After")).isEqualTo(expected.get("retry_after").asString());
    }
    JsonNode actual = JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    assertThat(stable(actual)).isEqualTo(stable(expected.get("json")));
  }

  private void arrange(JsonNode scenario) {
    reset(supabase, model);
    when(supabase.configured()).thenReturn(true);
    String user = scenario.get("user").isNull() ? null : scenario.get("user").asString();
    boolean fail = scenario.get("supabase_fail").asBoolean();

    if ("invalid".equals(user)) {
      when(supabase.user(anyString())).thenThrow(new SupabaseUnavailableException("rejected"));
    } else if (user != null) {
      ObjectNode profile = JSON.createObjectNode().put("id", "user-" + user);
      String role = ROLES.get("user-" + user);
      if (role != null) {
        profile.putObject("app_metadata").putArray("roles").add(role);
      }
      when(supabase.user(anyString())).thenReturn(profile);
    }
    when(supabase.rpc(anyString(), eq("current_session_is_active"), anyMap()))
        .thenReturn(JSON.getNodeFactory().booleanNode(true));
    if (fail) {
      SupabaseUnavailableException down = new SupabaseUnavailableException("down");
      when(supabase.rpc(anyString(), eq("append_chat_turn"), anyMap())).thenThrow(down);
      when(supabase.select(anyString(), anyString(), anyMap())).thenThrow(down);
      when(supabase.delete(anyString(), anyString(), anyMap())).thenThrow(down);
    } else {
      doAnswer(invocation -> select(scenario, invocation.getArgument(1), invocation.getArgument(2)))
          .when(supabase).select(anyString(), anyString(), anyMap());
      when(supabase.delete(anyString(), anyString(), anyMap())).thenReturn(scenario.get("deleted"));
    }

    when(model.configured()).thenReturn(scenario.get("model_configured").asBoolean());
    JsonNode answer = scenario.get("model_answer");
    when(model.generate(anyString(), any()))
        .thenReturn(answer.isNull() ? Optional.empty() : Optional.of(answer.asString()));
  }

  private static JsonNode select(JsonNode scenario, String table, Map<String, String> query) {
    return switch (table) {
      case "ai_conversations" -> query.containsKey("id")
          ? (scenario.get("conversation_exists").asBoolean()
              ? JSON.createArrayNode().add(JSON.createObjectNode().put("id", query.get("id").substring(3)))
              : JSON.createArrayNode())
          : scenario.get("conversations");
      case "ai_messages" -> scenario.get("history");
      default -> JSON.createArrayNode();
    };
  }

  /** Drops the fields that differ on every call, after checking their shape. */
  private static JsonNode stable(JsonNode body) {
    if (body == null || !body.isObject()) {
      return body;
    }
    ObjectNode copy = ((ObjectNode) body).deepCopy();
    if (copy.has("request_id")) {
      assertThat(copy.remove("request_id").asString()).matches("[A-Za-z0-9._:-]{8,128}");
    }
    if (copy.has("timestamp")) {
      assertThat(copy.remove("timestamp").asString())
          .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{6}\\+00:00");
    }
    return copy;
  }
}
