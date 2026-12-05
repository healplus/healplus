package br.org.redisus.heal.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stand-in for the internal HAPI JPA server: answers by "METHOD path" (query ignored) and records
 * what the gateway forwarded, so tests can check the service token and correlation id.
 */
final class FakeFhirStore implements AutoCloseable {

  record Seen(String method, String pathAndQuery, String authorization, String correlationId) {}

  private record Reply(int status, String body) {}

  private final HttpServer server;
  private final Map<String, Reply> replies = new ConcurrentHashMap<>();
  final List<Seen> seen = new CopyOnWriteArrayList<>();

  FakeFhirStore() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/fhir", exchange -> {
      String path = exchange.getRequestURI().getPath();
      String query = exchange.getRequestURI().getRawQuery();
      seen.add(new Seen(exchange.getRequestMethod(), path + (query == null ? "" : "?" + query),
          exchange.getRequestHeaders().getFirst("Authorization"),
          exchange.getRequestHeaders().getFirst("X-Correlation-ID")));
      Reply reply = replies.getOrDefault(exchange.getRequestMethod() + " " + path,
          new Reply(404, "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\",\"code\":\"not-found\"}]}"));
      byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/fhir+json");
      exchange.sendResponseHeaders(reply.status(), body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";
  }

  void reply(String method, String path, int status, String body) {
    replies.put(method + " /fhir/" + path, new Reply(status, body));
  }

  void reset() {
    replies.clear();
    seen.clear();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
