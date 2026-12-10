package br.org.redisus.heal.clinical.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * RFC 9457 problem bodies with the legacy {@code code}/{@code error} fields the web client reads,
 * byte-compatible in shape with the Flask API ({@code type}, {@code title}, {@code status},
 * {@code detail}, {@code instance}, {@code code}, {@code error}, {@code request_id}).
 */
public final class Problems {

  public static final String CONTENT_TYPE = "application/problem+json";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Map<Integer, String> TITLES = Map.ofEntries(
      Map.entry(400, "Bad Request"),
      Map.entry(401, "Unauthorized"),
      Map.entry(403, "Forbidden"),
      Map.entry(404, "Not Found"),
      Map.entry(405, "Method Not Allowed"),
      Map.entry(409, "Conflict"),
      Map.entry(406, "Not Acceptable"),
      Map.entry(413, "Request Entity Too Large"),
      Map.entry(415, "Unsupported Media Type"),
      Map.entry(422, "Unprocessable Entity"),
      Map.entry(429, "Too Many Requests"),
      Map.entry(500, "Internal Server Error"),
      Map.entry(503, "Service Unavailable"),
      Map.entry(504, "Gateway Timeout"));

  private Problems() {}

  public static String standardTitle(int status) {
    return TITLES.getOrDefault(status, "Error");
  }

  /** Werkzeug's naming: the title in lower case with underscores. */
  public static String standardCode(int status) {
    return standardTitle(status).toLowerCase(java.util.Locale.ROOT).replace(' ', '_');
  }

  public static Map<String, Object> body(ApiException problem, String path, String requestId) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("type", "https://heal-plus.local/problems/" + problem.code());
    body.put("title", problem.title());
    body.put("status", problem.status());
    body.put("detail", problem.detail());
    body.put("instance", path);
    body.put("code", problem.code());
    body.put("error", problem.code());
    body.put("request_id", requestId);
    return body;
  }

  /** Used by servlet filters, which run outside Spring MVC's exception handling. */
  public static void write(HttpServletRequest request, HttpServletResponse response, ApiException problem)
      throws IOException {
    response.setStatus(problem.status());
    response.setContentType(CONTENT_TYPE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.getWriter().write(JSON.writeValueAsString(body(problem, request.getRequestURI(), RequestIds.current(request))));
  }
}
