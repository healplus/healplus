package br.org.redisus.heal.jobs.export;

import br.org.redisus.heal.fhir.core.Pseudonymizer;
import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.storage.ObjectRef;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import br.org.redisus.heal.platform.storage.StoredObject;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.IParser;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.Resource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * I-06: runs a system {@code $export} on the clinical store, pseudonymizes every resource and
 * writes NDJSON plus a manifest to the data-platform bucket. Nothing identifiable leaves: ids and
 * references are keyed pseudonyms, and attachments, free text and direct identifiers are removed.
 */
public class PseudonymizedExport {

  public record Result(UUID runId, String manifestKey, String manifestSha256, Map<String, Integer> counts) {}

  /** Sleeps between polls; replaced in tests. */
  @FunctionalInterface
  public interface Sleeper {
    void sleep(Duration duration) throws InterruptedException;
  }

  private final BulkExportClient client;
  private final Pseudonymizer pseudonymizer;
  private final ObjectStorage storage;
  private final String bucket;
  private final AuditRecorder audit;
  private final FhirContext fhir;
  private final List<String> types;
  private final Duration pollInterval;
  private final Duration maxWait;
  private final int maxFileBytes;
  private final Clock clock;
  private final Sleeper sleeper;
  private final JsonMapper json = JsonMapper.builder().build();

  public PseudonymizedExport(
      BulkExportClient client, Pseudonymizer pseudonymizer, ObjectStorage storage, String bucket,
      AuditRecorder audit, FhirContext fhir, List<String> types, Duration pollInterval, Duration maxWait,
      int maxFileBytes, Clock clock, Sleeper sleeper) {
    this.client = client;
    this.pseudonymizer = pseudonymizer;
    this.storage = storage;
    this.bucket = bucket;
    this.audit = audit;
    this.fhir = fhir;
    this.types = List.copyOf(types);
    this.pollInterval = pollInterval;
    this.maxWait = maxWait;
    this.maxFileBytes = maxFileBytes;
    this.clock = clock;
    this.sleeper = sleeper;
  }

  public Result run(UUID runId, String correlationId) {
    URI status = null;
    List<ObjectRef> written = new ArrayList<>();
    try {
      status = client.kickoff(types, correlationId);
      JsonNode manifest = json.readTree(awaitManifest(status, correlationId));
      if (manifest.path("error").size() > 0) {
        throw new ExportException("server_reported_errors", 0);
      }
      Map<String, Integer> counts = new LinkedHashMap<>();
      List<Map<String, Object>> files = new ArrayList<>();
      for (JsonNode output : manifest.path("output")) {
        String type = output.path("type").asString("");
        if (!types.contains(type)) {
          throw new ExportException("unexpected_type", 0);
        }
        URI url = URI.create(output.path("url").asString(""));
        byte[] ndjson = pseudonymize(type, decode(client.binary(url, correlationId).body()), counts);
        StoredObject stored = storage.put("export-" + type.toLowerCase(Locale.ROOT), ndjson, "application/fhir+ndjson");
        written.add(stored.ref());
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("type", type);
        file.put("key", stored.ref().key());
        file.put("sha256", stored.sha256());
        file.put("bytes", stored.size());
        files.add(file);
      }
      Map<String, Object> summary = new LinkedHashMap<>();
      summary.put("run_id", runId.toString());
      summary.put("transaction_time", manifest.path("transactionTime").asString(""));
      summary.put("generated_at", Instant.now(clock).toString());
      summary.put("pseudonymization", "HMAC-SHA256; dados pessoais pseudonimizados (LGPD art. 13)");
      summary.put("counts", counts);
      summary.put("files", files);
      ObjectRef manifestRef = new ObjectRef(bucket, "export-manifest/" + runId);
      StoredObject manifestObject = storage.putAt(manifestRef, json.writeValueAsBytes(summary), "application/json");
      audit.record(event(runId, correlationId, "succeeded", Map.of("status", "completed")));
      return new Result(runId, manifestRef.key(), manifestObject.sha256(), Map.copyOf(counts));
    } catch (ExportException e) {
      cleanup(written);
      audit.record(event(runId, correlationId, "failed", failure(e.reasonCode(), e.httpStatus())));
      throw e;
    } catch (IOException e) {
      cleanup(written);
      audit.record(event(runId, correlationId, "failed", failure("transport_error", 0)));
      throw new ExportException("transport_error", 0);
    } finally {
      if (status != null) {
        client.discard(status, correlationId);
      }
    }
  }

  private String awaitManifest(URI status, String correlationId) throws IOException {
    Instant deadline = Instant.now(clock).plus(maxWait);
    while (true) {
      BulkExportClient.Poll poll = client.poll(status, correlationId);
      if (poll.manifest().isPresent()) {
        return poll.manifest().get();
      }
      if (!Instant.now(clock).isBefore(deadline)) {
        throw new ExportException("timeout", 0);
      }
      try {
        sleeper.sleep(poll.retryAfter().orElse(pollInterval));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new ExportException("interrupted", 0);
      }
    }
  }

  private byte[] decode(String binaryJson) {
    Binary binary;
    try {
      binary = fhir.newJsonParser().parseResource(Binary.class, binaryJson);
    } catch (DataFormatException e) {
      throw new ExportException("output_not_binary", 0);
    }
    byte[] data = binary.getData();
    if (data == null || data.length > maxFileBytes) {
      throw new ExportException("output_too_large", 0);
    }
    return data;
  }

  private byte[] pseudonymize(String type, byte[] ndjson, Map<String, Integer> counts) {
    IParser parser = fhir.newJsonParser();
    StringBuilder out = new StringBuilder();
    int count = 0;
    for (String line : new String(ndjson, StandardCharsets.UTF_8).split("\n")) {
      if (line.isBlank()) {
        continue;
      }
      Resource resource;
      try {
        resource = (Resource) parser.parseResource(line);
      } catch (DataFormatException | ClassCastException e) {
        throw new ExportException("output_not_fhir", 0);
      }
      if (!type.equals(resource.fhirType())) {
        throw new ExportException("unexpected_type", 0);
      }
      out.append(parser.encodeResourceToString(pseudonymizer.pseudonymize(resource))).append('\n');
      count++;
    }
    counts.merge(type, count, Integer::sum);
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  private void cleanup(List<ObjectRef> written) {
    for (ObjectRef ref : written) {
      try {
        storage.delete(ref);
      } catch (RuntimeException e) {
        // Partial files without a manifest are ignored by consumers; deletion is best effort.
      }
    }
  }

  private static Map<String, Object> failure(String reason, int httpStatus) {
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("status", "failed");
    metadata.put("reason_code", reason);
    if (httpStatus > 0) {
      metadata.put("http_status", httpStatus);
    }
    return metadata;
  }

  private static AuditEvent event(UUID runId, String correlationId, String outcome, Map<String, Object> extra) {
    Map<String, Object> metadata = new LinkedHashMap<>(extra);
    metadata.put("run_id", runId.toString());
    metadata.put("target_role", "data-platform");
    return new AuditEvent("system", "heal-internal-jobs", "data-export", null, "pseudonymized_export",
        "Export", runId.toString(), null, null, correlationId, outcome, metadata);
  }
}
