package br.org.redisus.heal.jobs.outbox;

import br.org.redisus.heal.jobs.config.JobsProperties;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Moves committed outbox rows to the bus (at-least-once). Rows are claimed with
 * {@code FOR UPDATE SKIP LOCKED}, so several relay replicas can run; failures back off
 * exponentially per row without blocking the others.
 */
@Component
public class OutboxRelay {

  private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final EventPublisher publisher;
  private final JobsProperties.Outbox settings;
  private final JsonMapper json = JsonMapper.builder().build();

  public OutboxRelay(
      @Qualifier("outboxJdbc") JdbcTemplate jdbc,
      @Qualifier("outboxTransactions") TransactionTemplate transactions,
      EventPublisher publisher,
      JobsProperties properties) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.publisher = publisher;
    this.settings = properties.outbox();
  }

  @Scheduled(fixedDelayString = "${heal.jobs.outbox.interval:2s}")
  public void scheduled() {
    if (settings.enabled()) {
      relayOnce();
    }
  }

  /** Returns how many events were published in this pass. */
  public int relayOnce() {
    Integer published = transactions.execute(status -> {
      List<OutboxEvent> pending =
          jdbc.query(
              "SELECT event_id, event_type, resource_type, resource_id, version_id, correlation_id, actor_role,"
                  + " occurred_at FROM heal_outbox WHERE published_at IS NULL AND next_attempt_at <= now()"
                  + " ORDER BY occurred_at LIMIT ? FOR UPDATE SKIP LOCKED",
              (rows, index) -> new OutboxEvent(
                  rows.getObject("event_id", UUID.class),
                  rows.getString("event_type"),
                  rows.getString("resource_type"),
                  rows.getString("resource_id"),
                  rows.getString("version_id"),
                  rows.getString("correlation_id"),
                  rows.getString("actor_role"),
                  rows.getTimestamp("occurred_at").toInstant().toString()),
              settings.batchSize());
      int sent = 0;
      for (OutboxEvent event : pending) {
        try {
          publisher.publish(event.eventId().toString(), json.writeValueAsString(event));
          jdbc.update("UPDATE heal_outbox SET published_at = now() WHERE event_id = ?", event.eventId());
          sent++;
        } catch (Exception e) {
          if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
          }
          // Only the event id is logged: the row holds no clinical content, the error may.
          LOG.warn("Outbox event {} not published; retry scheduled ({})", event.eventId(), e.getClass().getSimpleName());
          int attempts = jdbc.queryForObject(
              "UPDATE heal_outbox SET attempts = attempts + 1 WHERE event_id = ? RETURNING attempts", Integer.class,
              event.eventId());
          jdbc.update("UPDATE heal_outbox SET next_attempt_at = ? WHERE event_id = ?",
              Timestamp.from(java.time.Instant.now().plus(backoff(attempts))), event.eventId());
        }
      }
      return sent;
    });
    return published == null ? 0 : published;
  }

  Duration backoff(int attempts) {
    long factor = 1L << Math.min(Math.max(attempts - 1, 0), 20);
    Duration delay = settings.initialBackoff().multipliedBy(factor);
    return delay.compareTo(settings.maxBackoff()) > 0 ? settings.maxBackoff() : delay;
  }
}
