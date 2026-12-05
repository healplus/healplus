package br.org.redisus.heal.gateway.events;

import br.org.redisus.heal.fhir.core.CorrelationIds;
import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * C-08 consumer: deduplicates by event id in the same transaction that records the publication in
 * the audit trail, then hands the event to the configured external routes.
 */
@Component
@ConditionalOnProperty(name = "heal.gateway.events.enabled", havingValue = "true")
public class ClinicalEventConsumer {

  private static final Logger LOG = LoggerFactory.getLogger(ClinicalEventConsumer.class);

  private final JdbcTemplate jdbc;
  private final AuditTrail audit;
  private final List<ExternalEventRoute> routes;
  private final JsonMapper json = JsonMapper.builder().build();

  public ClinicalEventConsumer(JdbcTemplate jdbc, AuditTrail audit, List<ExternalEventRoute> routes) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.routes = routes;
  }

  @KafkaListener(topics = "${heal.gateway.events.topic}", groupId = "heal-interop-gateway")
  @Transactional
  public void onMessage(String payload) {
    ClinicalEvent event;
    try {
      event = json.readValue(payload, ClinicalEvent.class);
    } catch (JacksonException e) {
      LOG.warn("Discarding malformed clinical event");
      return;
    }
    handle(event);
  }

  /** Returns false when the event was already processed. */
  @Transactional
  public boolean handle(ClinicalEvent event) {
    if (!event.wellFormed()) {
      LOG.warn("Discarding clinical event outside the contract");
      return false;
    }
    int inserted =
        jdbc.update("INSERT INTO event_inbox (event_id) VALUES (?) ON CONFLICT (event_id) DO NOTHING", event.eventId());
    if (inserted == 0) {
      return false;
    }
    String correlationId = CorrelationIds.acceptOrGenerate(event.correlationId());
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("status", event.eventType());
    metadata.put("source", event.actorRole() == null ? "system" : event.actorRole());
    metadata.put("publication_id", event.eventId().toString());
    audit.record(
        new AuditEvent("system", "heal-outbox-relay", "event-bus", null, "clinical_event_received",
            event.resourceType(), event.resourceId(), null, caseId(event), correlationId, "succeeded", metadata));
    for (ExternalEventRoute route : routes) {
      if (route.accepts(event)) {
        route.deliver(event);
        audit.record(
            new AuditEvent("system", "heal-interop-gateway", "event-router", null, "clinical_event_dispatched",
                event.resourceType(), event.resourceId(), null, caseId(event), correlationId, "succeeded",
                Map.of("target_role", route.name(), "publication_id", event.eventId().toString())));
      }
    }
    return true;
  }

  private static String caseId(ClinicalEvent event) {
    return "Task".equals(event.resourceType()) ? event.resourceId() : null;
  }
}
