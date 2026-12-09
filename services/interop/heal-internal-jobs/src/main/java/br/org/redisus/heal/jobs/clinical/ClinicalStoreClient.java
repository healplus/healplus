package br.org.redisus.heal.jobs.clinical;

import br.org.redisus.heal.fhir.core.HealFhir;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Posts transaction bundles to the internal clinical FHIR store with the clinical-core service
 * token. Redirects are not followed, so the token never leaves the configured base.
 */
public class ClinicalStoreClient {

  /** Store answer; the body is returned only on success (an OperationOutcome can quote input). */
  public record Response(int status, String body) {}

  private final URI base;
  private final String token;
  private final HttpClient http;

  public ClinicalStoreClient(URI base, String token) {
    if (base == null || token == null || token.isBlank()) {
      throw new IllegalStateException("Clinical publication requires the internal FHIR base URL and the clinical-core token");
    }
    this.base = URI.create(base.toString().replaceAll("/+$", ""));
    this.token = token;
    this.http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }

  public Response transaction(String bundleJson, String correlationId) throws IOException {
    HttpRequest request = HttpRequest.newBuilder(base)
        .timeout(Duration.ofSeconds(60))
        .header("Authorization", "Bearer " + token)
        .header("Content-Type", "application/fhir+json")
        .header("Accept", "application/fhir+json")
        .header(HealFhir.CORRELATION_HEADER, correlationId)
        .POST(HttpRequest.BodyPublishers.ofString(bundleJson))
        .build();
    try {
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      return new Response(response.statusCode(), response.statusCode() == 200 ? response.body() : null);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    }
  }
}
