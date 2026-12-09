package br.org.redisus.heal.clinical.ai;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class GeminiModelTest {

  private static final String SYNTHETIC_PROMPT = "Paciente sintético com dor 7/10";

  private HttpServer server;
  private final List<String> requests = new CopyOnWriteArrayList<>();

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      String key = exchange.getRequestHeaders().getFirst("x-goog-api-key");
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      requests.add(exchange.getRequestURI() + " key=" + key + " body=" + body);
      String answer = switch (key) {
        case "key-plain" -> "Resposta simples sem estrutura.";
        case "key-structured" -> "## Avaliação\\n- item um\\n- item dois **importante**";
        default -> null;
      };
      byte[] out = answer == null
          ? ("{\"error\":{\"message\":\"echo: " + SYNTHETIC_PROMPT + "\"}}").getBytes(StandardCharsets.UTF_8)
          : ("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + answer + "\"}]}}]}").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(answer == null ? 400 : 200, out.length);
      exchange.getResponseBody().write(out);
      exchange.close();
    });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private GeminiModel model(List<String> keys) {
    return new GeminiModel(new ClinicalApiProperties.Gemini(
        keys, "gemini-2.5-flash", "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5)), keys);
  }

  @Test
  void keyTravelsOnlyInTheHeaderAndTheMostStructuredAnswerWins() {
    String answer = model(List.of("key-plain", "key-structured")).generate(SYNTHETIC_PROMPT, "sistema").orElseThrow();

    assertThat(answer).startsWith("## Avaliação");
    assertThat(requests).hasSize(2).allSatisfy(request -> {
      assertThat(request).startsWith("/v1beta/models/gemini-2.5-flash:generateContent key=");
      assertThat(request.substring(0, request.indexOf(" key="))).doesNotContain("key-");
      assertThat(request).contains("\"systemInstruction\"").contains("sistema");
    });
  }

  @Test
  void providerFailureIsLoggedWithoutKeyOrContent(CapturedOutput output) {
    assertThat(model(List.of("key-broken")).generate(SYNTHETIC_PROMPT, "sistema")).isEmpty();
    assertThat(output.getAll()).contains("Gemini call failed: HTTP 400")
        .doesNotContain("key-broken").doesNotContain("Paciente sintético");
  }

  @Test
  void noKeysMeansNotConfigured() {
    assertThat(model(List.of()).configured()).isFalse();
    assertThat(model(List.of()).generate("x", "y")).isEmpty();
    assertThat(requests).isEmpty();
  }

  @Test
  void scoringMatchesPython() {
    assertThat(ResponseScoring.chat("")).isEqualTo(-1.0);
    assertThat(ResponseScoring.chat("curta")).isEqualTo(0.0);
    assertThat(ResponseScoring.chat("## T\n- a\n**b**")).isEqualTo(1.0 + 2.0 + 1.5 + 1.0 + 14 / 500.0);
  }
}
