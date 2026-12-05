package br.org.redisus.heal.jobs.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.fhir.core.Pseudonymizer;
import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.storage.InMemoryObjectStorage;
import br.org.redisus.heal.platform.storage.ObjectRef;
import ca.uhn.fhir.context.FhirContext;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PseudonymizedExportTest {

  private static final String TOKEN = "export-token-0123456789abcdefghijklmnop";

  private final FhirContext fhir = FhirContext.forR4Cached();
  private final Map<String, String> routes = new ConcurrentHashMap<>();
  private final List<String> authorizations = new CopyOnWriteArrayList<>();
  private final List<String> deleted = new CopyOnWriteArrayList<>();
  private final AtomicInteger polls = new AtomicInteger();
  private final List<AuditEvent> audit = new CopyOnWriteArrayList<>();
  private InMemoryObjectStorage storage;
  private HttpServer server;
  private String base;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    base = "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir";
    server.createContext("/fhir", exchange -> {
      authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
      String path = exchange.getRequestURI().getPath();
      int status;
      String body = "";
      if ("DELETE".equals(exchange.getRequestMethod())) {
        deleted.add(path);
        status = 202;
      } else if (path.endsWith("/$export")) {
        exchange.getResponseHeaders().set("Content-Location", base + "/$export-poll-status?_jobId=job-1");
        status = 202;
      } else if (path.endsWith("/$export-poll-status")) {
        status = polls.incrementAndGet() < 2 ? 202 : 200;
        body = status == 200 ? routes.get("manifest") : "";
      } else {
        body = routes.getOrDefault(path, "");
        status = body.isEmpty() ? 404 : 200;
      }
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
      if (bytes.length > 0) {
        exchange.getResponseBody().write(bytes);
      }
      exchange.close();
    });
    server.start();
    storage = new InMemoryObjectStorage("heal-data-platform");
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void exportsPseudonymizedNdjsonAndManifest() {
    Patient patient = new Patient();
    patient.setId("p1");
    patient.addName(new HumanName().setFamily("Silva").addGiven("Maria"));
    patient.addIdentifier().setSystem("https://saude.gov.br/cpf").setValue("12345678901");
    routes.put("/fhir/Binary/b1", binary(fhir.newJsonParser().encodeResourceToString(patient) + "\n"));
    routes.put("manifest", manifest(base + "/Binary/b1"));

    UUID runId = UUID.randomUUID();
    PseudonymizedExport.Result result = export().run(runId, "corr-12345678");

    assertThat(result.counts()).containsEntry("Patient", 1);
    assertThat(polls.get()).isEqualTo(2);
    assertThat(authorizations).allMatch(("Bearer " + TOKEN)::equals);
    assertThat(deleted).hasSize(1);

    JsonNode manifest = JsonMapper.builder().build().readTree(
        storage.getVerified(new ObjectRef("heal-data-platform", result.manifestKey()), result.manifestSha256()));
    String key = manifest.path("files").get(0).path("key").asString();
    String ndjson = new String(
        storage.getVerified(new ObjectRef("heal-data-platform", key), manifest.path("files").get(0).path("sha256").asString()),
        StandardCharsets.UTF_8);
    assertThat(ndjson).doesNotContain("Silva", "Maria", "12345678901", "\"p1\"");
    assertThat(ndjson).contains(new Pseudonymizer(fhir, key()).pseudonym("Patient", "p1"));
    assertThat(audit).singleElement().satisfies(event -> {
      assertThat(event.outcome()).isEqualTo("succeeded");
      assertThat(event.metadata()).containsEntry("run_id", runId.toString());
    });
  }

  @Test
  void refusesOutputUrlsOutsideTheStoreAndLeavesNothingBehind() {
    routes.put("manifest", manifest("http://attacker.example/fhir/Binary/b1"));

    assertThatThrownBy(() -> export().run(UUID.randomUUID(), "corr-12345678"))
        .isInstanceOfSatisfying(ExportException.class, e -> assertThat(e.reasonCode()).isEqualTo("foreign_url"));
    assertThat(storage.size()).isZero();
    assertThat(audit).singleElement().satisfies(event -> {
      assertThat(event.outcome()).isEqualTo("failed");
      assertThat(event.metadata()).containsEntry("reason_code", "foreign_url");
    });
  }

  @Test
  void rejectsResourcesOfAnotherTypeInsideAFile() {
    routes.put("/fhir/Binary/b1", binary("{\"resourceType\":\"Observation\",\"id\":\"o1\",\"status\":\"final\","
        + "\"code\":{\"text\":\"x\"}}\n"));
    routes.put("manifest", manifest(base + "/Binary/b1"));

    assertThatThrownBy(() -> export().run(UUID.randomUUID(), "corr-12345678"))
        .isInstanceOfSatisfying(ExportException.class, e -> assertThat(e.reasonCode()).isEqualTo("unexpected_type"));
  }

  private PseudonymizedExport export() {
    return new PseudonymizedExport(
        new BulkExportClient(URI.create(base), TOKEN),
        new Pseudonymizer(fhir, key()),
        storage,
        "heal-data-platform",
        audit::add,
        fhir,
        List.of("Patient", "Observation"),
        Duration.ofMillis(1),
        Duration.ofSeconds(30),
        1_000_000,
        Clock.systemUTC(),
        duration -> {});
  }

  private static byte[] key() {
    return "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
  }

  private String binary(String ndjson) {
    Binary binary = new Binary();
    binary.setContentType("application/fhir+ndjson");
    binary.setData(ndjson.getBytes(StandardCharsets.UTF_8));
    return fhir.newJsonParser().encodeResourceToString(binary);
  }

  private static String manifest(String url) {
    return "{\"transactionTime\":\"2026-06-01T12:00:00Z\",\"requiresAccessToken\":true,"
        + "\"output\":[{\"type\":\"Patient\",\"url\":\"" + url + "\"}],\"error\":[]}";
  }
}
