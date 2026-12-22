package br.org.redisus.heal.gateway.takere;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.consent.ConsentService;
import br.org.redisus.heal.gateway.fhir.GatewayRequests;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hl7.fhir.r4.model.Task;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "heal.gateway.events.enabled", havingValue = "true")
class TakereDelivery {
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final InternalFhirClient store;
  private final GatewayRequests requests;
  private final TakereSettings settings;
  private final TakereSubscriptions subscriptions;
  private final ConsentService consents;
  private final TakereWebhook webhook;
  private final AuditTrail audit;

  TakereDelivery(JdbcTemplate jdbc, TransactionTemplate transactions, InternalFhirClient store,
      GatewayRequests requests, TakereSettings settings, TakereSubscriptions subscriptions,
      ConsentService consents, TakereWebhook webhook, AuditTrail audit) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.store = store;
    this.requests = requests;
    this.settings = settings;
    this.subscriptions = subscriptions;
    this.consents = consents;
    this.webhook = webhook;
    this.audit = audit;
  }

  record Pending(UUID id, String task, String version, Instant occurredAt, int attempt) {}

  @Scheduled(fixedDelayString = "${heal.takere.interval:1s}")
  void drain() {
    if (settings.partners().isEmpty()) {
      return;
    }
    for (int i = 0; i < 20 && !Thread.currentThread().isInterrupted(); i++) {
      if (!Boolean.TRUE.equals(transactions.execute(tx -> processOne()))) {
        break;
      }
    }
  }

  private boolean processOne() {
    var pending = jdbc.query("""
        SELECT event_id, task_id, task_version, occurred_at, attempts FROM takere_delivery
        WHERE state = 'pending' AND next_attempt_at <= now()
        ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED
        """, (row, i) -> new Pending(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
            row.getTimestamp(4).toInstant(), row.getInt(5) + 1));
    if (pending.isEmpty()) {
      return false;
    }
    Pending item = pending.getFirst();
    String state;
    try {
      state = dispatch(item);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      state = "pending";
    } catch (IOException | RuntimeException unavailable) {
      // HTTP failures may contain sensitive upstream content. Record only the attempt outcome.
      state = "pending";
    }
    if ("pending".equals(state) && item.attempt() >= 5) {
      state = "failed";
    }
    jdbc.update("""
        UPDATE takere_delivery SET state = ?, attempts = ?, next_attempt_at = clock_timestamp() + (? * interval '1 second')
        WHERE event_id = ?
        """, state, item.attempt(), 1 << item.attempt(), item.id());
    String outcome = switch (state) {
      case "delivered" -> "succeeded";
      case "suppressed" -> "denied";
      default -> "failed";
    };
    audit.record(new AuditEvent("system", "heal-interop-gateway", "event-router", null,
        "takere_notification", "Task", item.task(), null, item.task(), item.id().toString(), outcome,
        Map.of("status", state, "attempts", item.attempt(), "publication_id", item.id().toString())));
    return true;
  }

  String dispatch(Pending item) throws IOException, InterruptedException {
    String correlation = item.id().toString();
    var response = store.get("Task/" + item.task(), null, correlation);
    if (!response.ok()) {
      return response.status() == 404 || response.status() == 410 ? "suppressed" : "pending";
    }
    if (!(requests.parseStoreResponse(response.body()) instanceof Task task)
        || !item.task().equals(task.getIdElement().getIdPart())
        || !item.version().equals(task.getMeta().getVersionId())
        || !task.getCode().hasCoding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_CODE_IMAGE_ANALYSIS)
        || !task.hasStatus() || !terminal(task.getStatus()) || !task.getFor().hasReference()
        || !task.getFor().getReference().matches("Patient/[A-Za-z0-9.-]{1,64}")) {
      return "suppressed";
    }
    for (var partner : settings.partners()) {
      if (!AnalysisScope.matches(task, partner.requester(), partner.owner())
          || subscriptions.active(partner, item.occurredAt()).isEmpty()) {
        continue;
      }
      String patient = task.getFor().getReferenceElement().getIdPart();
      if (consents.decide(patient, partner.clientId(), Action.ACCESS, correlation) != Decision.PERMIT
          || consents.decide(patient, partner.clientId(), Action.DISCLOSE, correlation) != Decision.PERMIT) {
        return "suppressed";
      }
      int code = webhook.send(partner, item.id(), item.task(), task.getStatus().toCode());
      if (code >= 200 && code < 300) {
        return "delivered";
      }
      return code >= 500 || code == 408 || code == 429 ? "pending" : "failed";
    }
    return "suppressed";
  }

  static boolean terminal(Task.TaskStatus status) {
    return status == Task.TaskStatus.COMPLETED || status == Task.TaskStatus.REJECTED
        || status == Task.TaskStatus.FAILED;
  }
}
