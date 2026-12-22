package br.org.redisus.heal.gateway.takere;

import br.org.redisus.heal.gateway.events.ClinicalEvent;
import br.org.redisus.heal.gateway.events.ExternalEventRoute;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Commit the work alongside event_inbox, so a failed webhook never stalls the Kafka partition. */
@Component
final class TakereRoute implements ExternalEventRoute {
  private final JdbcTemplate jdbc;
  private final TakereSettings settings;

  TakereRoute(JdbcTemplate jdbc, TakereSettings settings) {
    this.jdbc = jdbc;
    this.settings = settings;
  }

  @Override
  public String name() {
    return "takere-queue";
  }

  @Override
  public boolean accepts(ClinicalEvent event) {
    if (settings.partners().isEmpty() || !"Task".equals(event.resourceType())
        || !"resource.updated".equals(event.eventType()) || !"ml-platform".equals(event.actorRole())
        || event.versionId() == null || !event.versionId().matches("[0-9]{1,32}")
        || event.occurredAt() == null || !event.resourceId().matches("[A-Za-z0-9-][A-Za-z0-9.-]{0,63}")) {
      return false;
    }
    try {
      Instant.parse(event.occurredAt());
      return true;
    } catch (DateTimeParseException invalid) {
      return false;
    }
  }

  @Override
  public void deliver(ClinicalEvent event) {
    jdbc.update("""
        INSERT INTO takere_delivery(event_id, task_id, task_version, occurred_at)
        VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
        """, event.eventId(), event.resourceId(), event.versionId(), Timestamp.from(Instant.parse(event.occurredAt())));
  }
}
