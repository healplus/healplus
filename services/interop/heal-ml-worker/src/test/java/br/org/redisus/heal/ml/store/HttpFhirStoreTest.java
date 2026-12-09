package br.org.redisus.heal.ml.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** HTTP behaviour of the store client against a loopback server; synthetic token and data. */
class HttpFhirStoreTest {

  private static final String TOKEN = "synthetic-ml-token";

  private HttpServer server;
  private HttpServer elsewhere;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final List<String> elsewhereRequests = new CopyOnWriteArrayList<>();
  private volatile Consumer<HttpExchange> handler;
  private HttpFhirStore store;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      requests.add(exchange.getRequestMethod() + " " + URLDecoder.decode(exchange.getRequestURI().toString(), StandardCharsets.UTF_8)
          + " auth=" + exchange.getRequestHeaders().getFirst("Authorization")
          + " if-match=" + exchange.getRequestHeaders().getFirst("If-Match"));
      handler.accept(exchange);
    });
    server.start();
    elsewhere = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    elsewhere.createContext("/", exchange -> {
      elsewhereRequests.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
      reply(exchange, 200, "{}");
    });
    elsewhere.start();
    store = new HttpFhirStore(
        URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/fhir/"), TOKEN, FhirContext.forR4Cached());
  }

  @AfterEach
  void stop() {
    server.stop(0);
    elsewhere.stop(0);
  }

  @Test
  void searchesAnalysisTasksWithTheContractQueryAndServiceToken() {
    handler = exchange -> reply(exchange, 200,
        "{\"resourceType\":\"Bundle\",\"type\":\"searchset\",\"entry\":[{\"resource\":"
            + "{\"resourceType\":\"Task\",\"id\":\"t1\",\"status\":\"ready\",\"intent\":\"order\"}}]}");

    List<Task> tasks = store.searchAnalysisTasks(Task.TaskStatus.INPROGRESS, 20, Instant.parse("2026-03-01T10:00:00.5Z"));

    assertThat(tasks).extracting(t -> t.getIdElement().getIdPart()).containsExactly("t1");
    assertThat(requests.getFirst()).isEqualTo(
        "GET /fhir/Task?status=in-progress&code=https://heal.redisus.org.br/fhir/CodeSystem/heal-task-code"
            + "|heal-wound-image-analysis&_count=20&_sort=_lastUpdated&_lastUpdated=lt2026-03-01T10:00:00Z"
            + " auth=Bearer " + TOKEN + " if-match=null");
  }

  @Test
  void searchWithoutCutoffOmitsLastUpdated() {
    handler = exchange -> reply(exchange, 200, "{\"resourceType\":\"Bundle\",\"type\":\"searchset\"}");

    store.searchAnalysisTasks(Task.TaskStatus.READY, 1, null);

    assertThat(requests.getFirst()).doesNotContain("_lastUpdated=");
  }

  @Test
  void conditionalUpdateSendsTheEtagAndReportsLostRaces() {
    Task task = new Task();
    task.setId("t1");
    task.setStatus(Task.TaskStatus.INPROGRESS);
    task.setIntent(Task.TaskIntent.ORDER);

    handler = exchange -> reply(exchange, 412, "{}");
    assertThat(store.update(task, "W/\"3\"")).isFalse();
    handler = exchange -> reply(exchange, 409, "{}");
    assertThat(store.update(task, "W/\"3\"")).isFalse();
    handler = exchange -> reply(exchange, 200, "{}");
    assertThat(store.update(task, "W/\"3\"")).isTrue();
    handler = exchange -> reply(exchange, 500, "{}");
    assertThatThrownBy(() -> store.update(task, "W/\"3\""))
        .isInstanceOfSatisfying(StoreException.class, e -> assertThat(e.status()).isEqualTo(500));

    assertThat(requests.getFirst()).startsWith("PUT /fhir/Task/t1 ").endsWith("if-match=W/\"3\"");
  }

  @Test
  void neverFollowsRedirectsSoTheTokenStaysOnTheConfiguredBase() {
    String target = "http://127.0.0.1:" + elsewhere.getAddress().getPort() + "/steal";
    handler = exchange -> {
      exchange.getResponseHeaders().add("Location", target);
      reply(exchange, 302, "");
    };

    assertThatThrownBy(() -> store.read(Media.class, "m1"))
        .isInstanceOfSatisfying(StoreException.class, e -> assertThat(e.status()).isEqualTo(302));
    assertThat(elsewhereRequests).isEmpty();
  }

  @Test
  void errorBodiesAreNotParsedOrSurfaced() {
    handler = exchange -> reply(exchange, 422,
        "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"diagnostics\":\"Paciente Maria Silva\"}]}");

    assertThatThrownBy(() -> store.transaction(new Bundle().setType(Bundle.BundleType.TRANSACTION)))
        .isInstanceOf(StoreException.class)
        .hasMessage("FHIR store returned HTTP 422");
  }

  @Test
  void rejectsIdsOutsideTheFhirPatternBeforeAnyRequest() {
    handler = exchange -> reply(exchange, 200, "{}");

    assertThatThrownBy(() -> store.read(Media.class, "../Patient/p1")).isInstanceOf(IllegalArgumentException.class);
    assertThat(requests).isEmpty();
  }

  private static void reply(HttpExchange exchange, int status, String body) {
    try (exchange) {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/fhir+json");
      exchange.getResponseHeaders().add("ETag", "W/\"1\"");
      exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
      if (bytes.length > 0) {
        exchange.getResponseBody().write(bytes);
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
