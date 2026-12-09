package br.org.redisus.heal.clinical.ai;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gemini {@code generateContent} over HTTPS with the institutional keys. Like the Python
 * {@code _generate_best_response}, every key is tried and the most structured answer wins.
 *
 * <p>The key travels only in the {@code x-goog-api-key} header to the configured base, never in a
 * URL; failures are logged by type and HTTP status only, since provider messages can echo the
 * prompt.
 */
public class GeminiModel implements GenerativeModel {

  private static final Logger LOG = LoggerFactory.getLogger(GeminiModel.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final List<String> keys;
  private final URI endpoint;
  private final Duration timeout;
  private final HttpClient http;

  public GeminiModel(ClinicalApiProperties.Gemini settings, List<String> keys) {
    this(settings, keys, HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build());
  }

  GeminiModel(ClinicalApiProperties.Gemini settings, List<String> keys, HttpClient http) {
    this.keys = List.copyOf(keys);
    this.endpoint = URI.create(settings.baseUrl().replaceAll("/+$", "")
        + "/v1beta/models/" + settings.model() + ":generateContent");
    this.timeout = settings.timeout();
    this.http = http;
  }

  @Override
  public boolean configured() {
    return !keys.isEmpty();
  }

  @Override
  public Optional<String> generate(String prompt, String systemInstruction) {
    List<String> answers = new ArrayList<>();
    for (String key : keys) {
      call(key, prompt, systemInstruction).ifPresent(answers::add);
    }
    if (answers.size() <= 1) {
      return answers.stream().findFirst();
    }
    return answers.stream().max(Comparator.comparingDouble(ResponseScoring::chat));
  }

  private Optional<String> call(String key, String prompt, String systemInstruction) {
    Map<String, Object> body = Map.of(
        "systemInstruction", Map.of("parts", List.of(Map.of("text", systemInstruction))),
        "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))));
    HttpRequest request = HttpRequest.newBuilder(endpoint)
        .timeout(timeout)
        .header("x-goog-api-key", key)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
        .build();
    try {
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() != 200) {
        LOG.error("Gemini call failed: HTTP {}", response.statusCode());
        return Optional.empty();
      }
      return text(JSON.readTree(response.body()));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (IOException | RuntimeException e) {
      LOG.error("Gemini call failed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  static Optional<String> text(JsonNode response) {
    JsonNode parts = response.path("candidates").path(0).path("content").path("parts");
    StringBuilder text = new StringBuilder();
    for (JsonNode part : parts) {
      JsonNode value = part.get("text");
      if (value != null && value.isString()) {
        text.append(value.asString());
      }
    }
    return text.isEmpty() ? Optional.empty() : Optional.of(text.toString());
  }
}
