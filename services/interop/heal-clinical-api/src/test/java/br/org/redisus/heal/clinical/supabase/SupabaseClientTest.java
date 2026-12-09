package br.org.redisus.heal.clinical.supabase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SupabaseClientTest {

  private HttpServer server;
  private HttpServer elsewhere;
  private final List<String> seen = new CopyOnWriteArrayList<>();
  private final List<String> leaked = new CopyOnWriteArrayList<>();

  @BeforeEach
  void start() throws Exception {
    elsewhere = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    elsewhere.createContext("/", exchange -> {
      leaked.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
      exchange.sendResponseHeaders(200, -1);
      exchange.close();
    });
    elsewhere.start();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      seen.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " auth="
          + exchange.getRequestHeaders().getFirst("Authorization") + " apikey="
          + exchange.getRequestHeaders().getFirst("apikey"));
      String path = exchange.getRequestURI().getPath();
      if (path.equals("/redirect")) {
        exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + elsewhere.getAddress().getPort() + "/");
        exchange.sendResponseHeaders(302, -1);
      } else if (path.equals("/auth/v1/user")) {
        byte[] body = "{\"id\":\"user-1\"}".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      } else {
        byte[] body = "{\"message\":\"upstream detail with clinical text\"}".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(500, body.length);
        exchange.getResponseBody().write(body);
      }
      exchange.close();
    });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
    elsewhere.stop(0);
  }

  private String base() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "http://supabase.example.com", "https://user:pass@x.supabase.co", "https://x.supabase.co?a=1",
      "https://x.supabase.co#f", "ftp://x.supabase.co", "", "not a url"})
  void refusesUnsafeProjectUrls(String url) {
    assertThatThrownBy(() -> SupabaseClient.validatedBase(url)).isInstanceOf(SupabaseUnavailableException.class);
  }

  @Test
  void acceptsHttpsAndLoopbackDevelopmentStack() {
    assertThat(SupabaseClient.validatedBase("https://x.supabase.co/").toString()).isEqualTo("https://x.supabase.co");
    assertThat(SupabaseClient.validatedBase("http://127.0.0.1:54321").getPort()).isEqualTo(54321);
  }

  @Test
  void sendsCallerTokenAndPublishableKeyAndEncodesFilters() {
    SupabaseClient client = new SupabaseClient(base(), "sb_publishable_test");
    assertThat(client.user("tok-1").get("id").asString()).isEqualTo("user-1");
    assertThatThrownBy(() -> client.select("tok-1", "ai_messages", Map.of("conversation_id", "eq.a&b=c")))
        .isInstanceOf(SupabaseUnavailableException.class);
    assertThat(seen.get(0)).isEqualTo("GET /auth/v1/user auth=Bearer tok-1 apikey=sb_publishable_test");
    assertThat(seen.get(1)).contains("conversation_id=eq.a%26b%3Dc").doesNotContain("&b=c");
  }

  @Test
  void upstreamFailureDoesNotCarryTheResponseBody() {
    SupabaseClient client = new SupabaseClient(base(), "sb_publishable_test");
    assertThatThrownBy(() -> client.rpc("tok-1", "append_chat_turn", Map.of()))
        .isInstanceOf(SupabaseUnavailableException.class)
        .hasMessage("Supabase request failed")
        .hasNoCause();
  }

  @Test
  void neverFollowsRedirectsWithTheCallerToken() {
    SupabaseClient client = new SupabaseClient(base() + "/redirect", "sb_publishable_test");
    // The configured base is /redirect, so every call lands on the 302 handler.
    assertThatThrownBy(() -> client.user("tok-1")).isInstanceOf(SupabaseUnavailableException.class);
    assertThat(leaked).isEmpty();
  }
}
