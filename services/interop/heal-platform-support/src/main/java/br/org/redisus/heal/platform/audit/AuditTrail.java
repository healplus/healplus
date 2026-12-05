package br.org.redisus.heal.platform.audit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends to the hash-chained audit trail. Appends are serialized with a transaction-scoped
 * advisory lock so each row links to its predecessor; the database rejects updates and deletes.
 */
public class AuditTrail {

  static final String CONTRACT_VERSION = "1.0";
  static final String GENESIS = "0".repeat(64);
  private static final long CHAIN_LOCK = 0x4845414C41554454L; // "HEALAUDT"

  private final JdbcTemplate jdbc;
  private final JsonMapper json = JsonMapper.builder().build();

  public AuditTrail(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Joins the caller's transaction when there is one (event consumption records dedup and audit
   * atomically); HTTP requests are not transactional, so each entry commits on its own.
   */
  @Transactional
  public void record(AuditEvent event) {
    jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, CHAIN_LOCK);
    List<String> last = jdbc.queryForList("SELECT hash FROM audit_event ORDER BY seq DESC LIMIT 1", String.class);
    String previous = last.isEmpty() ? GENESIS : last.get(0);
    UUID eventId = UUID.randomUUID();
    // Microsecond precision matches timestamptz, so the hash can be recomputed from stored values.
    Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    String metadata = canonicalMetadata(event.metadata());
    String hash = hash(previous, eventId, occurredAt, event, metadata);
    jdbc.update(
        "INSERT INTO audit_event (event_id, contract_version, occurred_at, actor_type, actor_id, actor_role, client_id,"
            + " action, target_type, target_id, patient_id, case_id, correlation_id, outcome, metadata, prev_hash, hash)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)",
        eventId,
        CONTRACT_VERSION,
        Timestamp.from(occurredAt),
        event.actorType(),
        event.actorId(),
        event.actorRole(),
        event.clientId(),
        event.action(),
        event.targetType(),
        event.targetId(),
        event.patientId(),
        event.caseId(),
        event.correlationId(),
        event.outcome(),
        metadata,
        previous,
        hash);
  }

  /** Recomputes the chain; returns the sequence number of the first broken link, or -1. */
  @Transactional(readOnly = true)
  public long verifyChain() {
    final String[] previous = {GENESIS};
    final long[] broken = {-1};
    jdbc.query(
        "SELECT seq, event_id, occurred_at, actor_type, actor_id, actor_role, client_id, action, target_type, target_id,"
            + " patient_id, case_id, correlation_id, outcome, metadata::text AS metadata, prev_hash, hash"
            + " FROM audit_event ORDER BY seq",
        rows -> {
          if (broken[0] >= 0) {
            return;
          }
          AuditEvent event =
              new AuditEvent(
                  rows.getString("actor_type"),
                  rows.getString("actor_id"),
                  rows.getString("actor_role"),
                  rows.getString("client_id"),
                  rows.getString("action"),
                  rows.getString("target_type"),
                  rows.getString("target_id"),
                  rows.getString("patient_id"),
                  rows.getString("case_id"),
                  rows.getString("correlation_id"),
                  rows.getString("outcome"),
                  Map.of());
          String metadata = canonicalMetadata(readMetadata(rows.getString("metadata")));
          String expected =
              hash(
                  previous[0],
                  UUID.fromString(rows.getString("event_id")),
                  rows.getTimestamp("occurred_at").toInstant(),
                  event,
                  metadata);
          if (!previous[0].equals(rows.getString("prev_hash")) || !expected.equals(rows.getString("hash"))) {
            broken[0] = rows.getLong("seq");
          }
          previous[0] = rows.getString("hash");
        });
    return broken[0];
  }

  private String canonicalMetadata(Map<String, Object> metadata) {
    return json.writeValueAsString(new TreeMap<>(metadata));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> readMetadata(String value) {
    return value == null ? Map.of() : json.readValue(value, Map.class);
  }

  static String hash(String previous, UUID eventId, Instant occurredAt, AuditEvent event, String metadata) {
    String material =
        String.join(
            "\u001f",
            previous,
            eventId.toString(),
            occurredAt.toString(),
            CONTRACT_VERSION,
            nullSafe(event.actorType()),
            nullSafe(event.actorId()),
            nullSafe(event.actorRole()),
            nullSafe(event.clientId()),
            event.action(),
            nullSafe(event.targetType()),
            nullSafe(event.targetId()),
            nullSafe(event.patientId()),
            nullSafe(event.caseId()),
            event.correlationId(),
            nullSafe(event.outcome()),
            metadata);
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  private static String nullSafe(String value) {
    return value == null ? "" : value;
  }
}
