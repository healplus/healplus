package br.org.redisus.heal.gateway.rnds;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLContext;

/** Minimal HTTP seam so the connector can be tested without the national endpoints. */
public interface RndsTransport {

  record Response(int status, Map<String, List<String>> headers, String body) {
    public Optional<String> header(String name) {
      return headers.entrySet().stream()
          .filter(entry -> entry.getKey() != null && entry.getKey().equalsIgnoreCase(name))
          .flatMap(entry -> entry.getValue().stream())
          .findFirst();
    }
  }

  /** @throws IOException when no response was received */
  Response send(String method, URI uri, Map<String, String> headers, String body) throws IOException;

  /** JDK client with mutual TLS; redirects are never followed so credentials stay on RNDS hosts. */
  static RndsTransport mutualTls(SSLContext sslContext, Duration timeout) {
    HttpClient client =
        HttpClient.newBuilder()
            .sslContext(sslContext)
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    return (method, uri, headers, body) -> {
      HttpRequest.Builder request =
          HttpRequest.newBuilder(uri)
              .timeout(timeout)
              .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
      headers.forEach(request::header);
      try {
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.headers().map(), response.body());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while waiting for RNDS", e);
      }
    };
  }
}
