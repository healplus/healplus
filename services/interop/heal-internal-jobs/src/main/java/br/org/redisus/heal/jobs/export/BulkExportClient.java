package br.org.redisus.heal.jobs.export;

import br.org.redisus.heal.fhir.core.HealFhir;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * FHIR Bulk Data client for the internal store, authenticated with the data-export service token.
 * Every URL it follows must stay on the configured base, so a manipulated manifest cannot send the
 * token elsewhere.
 */
public class BulkExportClient {

  public record Poll(int status, Optional<String> manifest, Optional<Duration> retryAfter) {}

  private final URI base;
  private final String token;
  private final HttpClient http;

  public BulkExportClient(URI base, String token) {
    if (base == null || token == null || token.isBlank()) {
      throw new IllegalStateException("Export requires the internal FHIR base URL and the data-export token");
    }
    this.base = URI.create(base.toString().replaceAll("/+$", "") + "/");
    this.token = token;
    this.http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  /** System-level {@code $export}; returns the status URL from Content-Location. */
  public URI kickoff(List<String> types, String correlationId) throws IOException {
    String query = "_type=" + String.join(",", types);
    HttpResponse<String> response = send(
        request(base.resolve("$export?" + query), correlationId)
            .header("Accept", "application/fhir+json")
            .header("Prefer", "respond-async")
            .GET());
    if (response.statusCode() != 202) {
      throw new ExportException("kickoff_rejected", response.statusCode());
    }
    URI status = response.headers().firstValue("Content-Location")
        .map(URI::create)
        .orElseThrow(() -> new ExportException("kickoff_without_status", response.statusCode()));
    return requireInternal(status);
  }

  public Poll poll(URI status, String correlationId) throws IOException {
    HttpResponse<String> response = send(request(requireInternal(status), correlationId)
        .header("Accept", "application/json").GET());
    Optional<Duration> retryAfter = response.headers().firstValue("Retry-After")
        .flatMap(BulkExportClient::seconds);
    return switch (response.statusCode()) {
      case 200 -> new Poll(200, Optional.of(response.body()), Optional.empty());
      case 202 -> new Poll(202, Optional.empty(), retryAfter);
      default -> throw new ExportException("poll_failed", response.statusCode());
    };
  }

  /** Reads one output file as a Binary resource (base64 data), the representation HAPI always serves. */
  public HttpResponse<String> binary(URI output, String correlationId) throws IOException {
    HttpResponse<String> response = send(request(requireInternal(output), correlationId)
        .header("Accept", "application/fhir+json").GET());
    if (response.statusCode() != 200) {
      throw new ExportException("output_unavailable", response.statusCode());
    }
    return response;
  }

  /** Asks the server to discard the job and its files; failures are not fatal. */
  public void discard(URI status, String correlationId) {
    try {
      send(request(requireInternal(status), correlationId).DELETE());
    } catch (IOException | RuntimeException e) {
      // Best effort: HAPI also expires bulk export files on its own schedule.
    }
  }

  URI requireInternal(URI candidate) {
    URI absolute = base.resolve(candidate);
    boolean sameOrigin = base.getScheme().equalsIgnoreCase(absolute.getScheme())
        && base.getHost().equalsIgnoreCase(absolute.getHost())
        && base.getPort() == absolute.getPort()
        && absolute.getRawUserInfo() == null
        && absolute.getRawPath() != null
        && absolute.getRawPath().startsWith(base.getRawPath());
    if (!sameOrigin) {
      throw new ExportException("foreign_url", 0);
    }
    return absolute;
  }

  private HttpRequest.Builder request(URI uri, String correlationId) {
    return HttpRequest.newBuilder(uri)
        .timeout(Duration.ofMinutes(2))
        .header("Authorization", "Bearer " + token)
        .header(HealFhir.CORRELATION_HEADER, correlationId);
  }

  private HttpResponse<String> send(HttpRequest.Builder builder) throws IOException {
    try {
      return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted", e);
    }
  }

  private static Optional<Duration> seconds(String value) {
    try {
      long seconds = Long.parseLong(value.trim());
      return seconds > 0 && seconds <= 3600 ? Optional.of(Duration.ofSeconds(seconds)) : Optional.empty();
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }
}
