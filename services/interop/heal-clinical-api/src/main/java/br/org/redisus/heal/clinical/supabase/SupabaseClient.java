package br.org.redisus.heal.clinical.supabase;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Supabase HTTP boundary, ported from {@code backend/supabase_client.py}. Every call carries the
 * caller's own access token, so PostgREST row level security decides what is visible. Redirects
 * are never followed and upstream bodies are read only on success.
 */
public class SupabaseClient {

  private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final URI base;
  private final String publishableKey;
  private final HttpClient http;

  public SupabaseClient(String url, String publishableKey) {
    this(url, publishableKey, HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build());
  }

  private SupabaseClient() {
    this.base = null;
    this.publishableKey = null;
    this.http = null;
  }

  /** Placeholder used when Supabase is not configured: every call fails and auth answers 503. */
  public static SupabaseClient unconfigured() {
    return new SupabaseClient();
  }

  public boolean configured() {
    return base != null;
  }

  SupabaseClient(String url, String publishableKey, HttpClient http) {
    this.base = validatedBase(url);
    if (publishableKey == null || publishableKey.isBlank()) {
      throw new SupabaseUnavailableException("Supabase configuration unavailable");
    }
    this.publishableKey = publishableKey.strip();
    this.http = http;
  }

  /** Same rules as the Python client: HTTPS (HTTP only on loopback), no credentials, query or fragment. */
  static URI validatedBase(String url) {
    if (url == null || url.isBlank()) {
      throw new SupabaseUnavailableException("Supabase configuration unavailable");
    }
    URI uri;
    try {
      uri = URI.create(url.strip().replaceAll("/+$", ""));
    } catch (IllegalArgumentException e) {
      throw new SupabaseUnavailableException("Supabase configuration unavailable");
    }
    boolean secure = "https".equals(uri.getScheme())
        || ("http".equals(uri.getScheme()) && uri.getHost() != null && LOOPBACK.contains(uri.getHost()));
    if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
        || uri.getRawFragment() != null || !secure) {
      throw new SupabaseUnavailableException("Supabase configuration unavailable");
    }
    return uri;
  }

  public JsonNode user(String token) {
    return send(token, "GET", "/auth/v1/user", Map.of(), null, Map.of());
  }

  public JsonNode rpc(String token, String name, Map<String, ?> payload) {
    return send(token, "POST", "/rest/v1/rpc/" + name, Map.of(), payload, Map.of());
  }

  public JsonNode select(String token, String table, Map<String, String> query) {
    JsonNode rows = send(token, "GET", "/rest/v1/" + table, query, null, Map.of());
    return rows == null ? JSON.createArrayNode() : rows;
  }

  /**
   * Inserts one row with the caller's token. With {@code onConflict} a row that collides with that
   * unique constraint is skipped and the answer is an empty array, which lets the caller tell a
   * concurrent duplicate from a failure.
   */
  public JsonNode insert(String token, String table, Map<String, ?> row, String onConflict) {
    Map<String, String> query = onConflict == null ? Map.of() : Map.of("on_conflict", onConflict);
    String prefer = onConflict == null ? "return=representation" : "return=representation,resolution=ignore-duplicates";
    JsonNode rows = send(token, "POST", "/rest/v1/" + table, query, row, Map.of("Prefer", prefer));
    return rows == null ? JSON.createArrayNode() : rows;
  }

  /** Deletes the rows RLS lets the caller delete and returns them. */
  public JsonNode delete(String token, String table, Map<String, String> query) {
    return send(token, "DELETE", "/rest/v1/" + table, query, null, Map.of("Prefer", "return=representation"));
  }

  /** Revokes every refresh token of the caller's own account. */
  public void logoutEverywhere(String token) {
    send(token, "POST", "/auth/v1/logout", Map.of("scope", "global"), null, Map.of());
  }

  private JsonNode send(
      String token, String method, String path, Map<String, String> query, Object body, Map<String, String> headers) {
    if (base == null) {
      throw new SupabaseUnavailableException("Supabase configuration unavailable");
    }
    String encodedQuery = query.entrySet().stream()
        .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
            + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
    URI uri = URI.create(base + path + (encodedQuery.isEmpty() ? "" : "?" + encodedQuery));
    HttpRequest.Builder request = HttpRequest.newBuilder(uri)
        .timeout(Duration.ofSeconds(20))
        .header("apikey", publishableKey)
        .header("Authorization", "Bearer " + token)
        .header("Accept", "application/json");
    headers.forEach(request::header);
    if (body == null) {
      request.method(method, HttpRequest.BodyPublishers.noBody());
    } else {
      request.header("Content-Type", "application/json")
          .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
    }
    try {
      HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        throw new SupabaseUnavailableException("Supabase request failed");
      }
      String text = response.body();
      return text == null || text.isBlank() ? null : JSON.readTree(text);
    } catch (IOException | JacksonException e) {
      throw new SupabaseUnavailableException("Supabase request failed");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SupabaseUnavailableException("Supabase request failed");
    }
  }
}
