package br.org.redisus.heal.jobs.export;

import br.org.redisus.heal.fhir.core.CorrelationIds;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.ServiceRole;
import br.org.redisus.heal.fhir.core.ServiceTokenRegistry;
import br.org.redisus.heal.jobs.config.JobsProperties;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal trigger for the pseudonymized export. Only callers holding a data-export service token
 * may start or inspect runs; one run at a time.
 */
@RestController
@ConditionalOnProperty(name = "heal.jobs.export.enabled", havingValue = "true")
public class ExportController {

  public enum State { RUNNING, SUCCEEDED, FAILED }

  public record Run(UUID runId, State state, String manifestKey, String reasonCode) {}

  private final PseudonymizedExport export;
  private final ServiceTokenRegistry tokens;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final Map<UUID, Run> runs = new ConcurrentHashMap<>();

  public ExportController(PseudonymizedExport export, JobsProperties properties) {
    this.export = export;
    this.tokens = ServiceTokenRegistry.parse(properties.triggerTokens());
  }

  @PostMapping("/internal/exports")
  public ResponseEntity<Run> start(
      @RequestHeader(value = "Authorization", required = false) String authorization,
      @RequestHeader(value = HealFhir.CORRELATION_HEADER, required = false) String correlation) {
    if (!authorized(authorization)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    synchronized (runs) {
      if (runs.values().stream().anyMatch(run -> run.state() == State.RUNNING)) {
        return ResponseEntity.status(HttpStatus.CONFLICT).build();
      }
      UUID runId = UUID.randomUUID();
      String correlationId = CorrelationIds.acceptOrGenerate(correlation);
      Run running = new Run(runId, State.RUNNING, null, null);
      runs.put(runId, running);
      executor.submit(() -> {
        try {
          PseudonymizedExport.Result result = export.run(runId, correlationId);
          runs.put(runId, new Run(runId, State.SUCCEEDED, result.manifestKey(), null));
        } catch (ExportException e) {
          runs.put(runId, new Run(runId, State.FAILED, null, e.reasonCode()));
        } catch (RuntimeException e) {
          runs.put(runId, new Run(runId, State.FAILED, null, "internal_error"));
        }
      });
      return ResponseEntity.accepted().header("Location", "/internal/exports/" + runId).body(running);
    }
  }

  @GetMapping("/internal/exports/{runId}")
  public ResponseEntity<Run> status(
      @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable UUID runId) {
    if (!authorized(authorization)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    Run run = runs.get(runId);
    return run == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(run);
  }

  private boolean authorized(String authorization) {
    return ServiceTokenRegistry.bearerToken(authorization)
        .flatMap(tokens::authenticate)
        .filter(role -> role == ServiceRole.DATA_EXPORT)
        .isPresent();
  }
}
