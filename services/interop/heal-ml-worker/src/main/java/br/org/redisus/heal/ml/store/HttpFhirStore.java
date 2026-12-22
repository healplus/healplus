package br.org.redisus.heal.ml.store;

import br.org.redisus.heal.fhir.core.HealFhir;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;

/**
 * Internal FHIR client authenticated with the {@code ml-platform} service token. Redirects are
 * never followed, so the token cannot leave the configured base, and response bodies are parsed
 * only on success.
 */
public final class HttpFhirStore implements FhirStore {

  private static final Pattern ID = Pattern.compile("^[A-Za-z0-9.-]{1,64}$");
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private final URI base;
  private final String token;
  private final HttpClient http;
  private final IParser parser;

  public HttpFhirStore(URI base, String token, FhirContext context) {
    if (base == null || token == null || token.isBlank()) {
      throw new IllegalStateException("The ML worker needs the internal FHIR base URL and the ml-platform token");
    }
    this.base = URI.create(base.toString().replaceAll("/+$", ""));
    this.token = token;
    this.http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
    this.parser = context.newJsonParser();
  }

  @Override
  public String base() {
    return base.toString();
  }

  @Override
  public List<Task> searchAnalysisTasks(Task.TaskStatus status, int count, Instant lastUpdatedBefore) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("status", status.toCode());
    query.put("code", HealFhir.TASK_CODE_SYSTEM + "|" + HealFhir.TASK_CODE_IMAGE_ANALYSIS);
    query.put("_count", Integer.toString(count));
    query.put("_sort", "_lastUpdated");
    if (lastUpdatedBefore != null) {
      query.put("_lastUpdated", "lt" + lastUpdatedBefore.truncatedTo(ChronoUnit.SECONDS));
    }
    String encoded = query.entrySet().stream()
        .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
    HttpResponse<String> response = send(request(URI.create(base + "/Task?" + encoded))
        .header("Cache-Control", "no-cache").GET().build());
    requireStatus(response, 200);
    Bundle bundle = parser.parseResource(Bundle.class, response.body());
    List<Task> tasks = new ArrayList<>();
    for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
      if (entry.getResource() instanceof Task task) {
        tasks.add(task);
      }
    }
    return tasks;
  }

  @Override
  public <T extends Resource> Versioned<T> read(Class<T> type, String id) {
    HttpResponse<String> response = send(request(resourceUri(type.getSimpleName(), id)).GET().build());
    requireStatus(response, 200);
    T resource = parser.parseResource(type, response.body());
    return new Versioned<>(resource, response.headers().firstValue("ETag").orElse(""));
  }

  @Override
  public boolean update(Resource resource, String etag) {
    String type = resource.fhirType();
    String id = resource.getIdElement().getIdPart();
    HttpRequest request = request(resourceUri(type, id))
        .header("Content-Type", "application/fhir+json")
        .header("If-Match", etag)
        .PUT(HttpRequest.BodyPublishers.ofString(parser.encodeResourceToString(resource)))
        .build();
    HttpResponse<String> response = send(request);
    if (response.statusCode() == 409 || response.statusCode() == 412) {
      return false;
    }
    if (response.statusCode() != 200 && response.statusCode() != 201) {
      throw new StoreException(response.statusCode());
    }
    return true;
  }

  @Override
  public void transaction(Bundle bundle) {
    HttpRequest request = request(base)
        .header("Content-Type", "application/fhir+json")
        .POST(HttpRequest.BodyPublishers.ofString(parser.encodeResourceToString(bundle)))
        .build();
    requireStatus(send(request), 200);
  }

  private URI resourceUri(String type, String id) {
    if (id == null || !ID.matcher(id).matches()) {
      throw new IllegalArgumentException("Invalid FHIR id");
    }
    return URI.create(base + "/" + type + "/" + id);
  }

  private HttpRequest.Builder request(URI uri) {
    return HttpRequest.newBuilder(uri)
        .timeout(TIMEOUT)
        .header("Authorization", "Bearer " + token)
        .header("Accept", "application/fhir+json");
  }

  private HttpResponse<String> send(HttpRequest request) {
    try {
      return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new StoreException(0);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new StoreException(0);
    }
  }

  private static void requireStatus(HttpResponse<String> response, int expected) {
    if (response.statusCode() != expected) {
      throw new StoreException(response.statusCode());
    }
  }
}
