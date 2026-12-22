package br.org.redisus.heal.gateway.fhir;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Transport to the internal clinical FHIR store with the gateway service token. Status codes are
 * returned, not thrown, so the gateway decides what reaches the caller.
 */
@Component
public class InternalFhirClient {

  public static final MediaType FHIR_JSON = MediaType.parseMediaType("application/fhir+json");

  public record Response(int status, HttpHeaders headers, byte[] body) {
    public boolean ok() {
      return status >= 200 && status < 300;
    }
  }

  private final RestClient client;
  private final URI base;
  private final String serviceToken;

  public InternalFhirClient(RestClient internalFhirRestClient, GatewayProperties properties) {
    this.client = internalFhirRestClient;
    this.base = properties.internal().fhirBaseUrl();
    this.serviceToken = properties.internal().serviceToken();
  }

  public URI base() {
    return base;
  }

  public Response get(String path, MultiValueMap<String, String> query, String correlationId) {
    // HAPI reuses recent searches, even immediately after consent revocation or task submission.
    boolean current = "Consent".equals(path) || "Task".equals(path) || "CareTeam".equals(path)
        || "Patient".equals(path);
    return exchange(HttpMethod.GET, uri(path, query), null,
        current ? Map.of(HttpHeaders.CACHE_CONTROL, "no-cache") : Map.of(), correlationId);
  }

  public Response send(HttpMethod method, String path, byte[] body, Map<String, String> headers, String correlationId) {
    return exchange(method, uri(path, null), body, headers, correlationId);
  }

  /** Follows an absolute URL returned by the store (bulk links), only when it is under its base. */
  public Response getAbsolute(URI absolute, Map<String, String> headers, String correlationId) {
    if (!absolute.toString().startsWith(base.toString())) {
      throw new IllegalArgumentException("URL outside the internal FHIR base");
    }
    return exchange(HttpMethod.GET, absolute, null, headers, correlationId);
  }

  private URI uri(String path, MultiValueMap<String, String> query) {
    UriComponentsBuilder builder = UriComponentsBuilder.fromUri(base);
    if (path != null && !path.isEmpty()) {
      builder.path("/" + path);
    }
    if (query != null) {
      builder.queryParams(query);
    }
    return builder.encode().build().toUri();
  }

  private Response exchange(
      HttpMethod method, URI uri, byte[] body, Map<String, String> headers, String correlationId) {
    RestClient.RequestBodySpec request =
        client
            .method(method)
            .uri(uri)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
            .header(HealFhir.CORRELATION_HEADER, correlationId)
            .accept(FHIR_JSON);
    headers.forEach(request::header);
    if (body != null) {
      request.contentType(FHIR_JSON).body(body);
    }
    return request.exchange(
        (req, res) -> new Response(res.getStatusCode().value(), res.getHeaders(), res.getBody().readAllBytes()));
  }
}
