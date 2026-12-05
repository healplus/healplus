package br.org.redisus.heal.platform.audit;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One entry of the audit contract v1 ({@code docs/security/audit-event-contract.v1.json}) plus the
 * correlation id that ties access, consent, write and publication of the same technical case.
 */
public record AuditEvent(
    String actorType,
    String actorId,
    String actorRole,
    String clientId,
    String action,
    String targetType,
    String targetId,
    String patientId,
    String caseId,
    String correlationId,
    String outcome,
    Map<String, Object> metadata) {

  static final Set<String> METADATA_KEYS =
      Set.of(
          "attempts", "bundle_hash", "consent_scope", "degraded", "http_status", "mode", "model", "provider",
          "publication_id", "reason_code", "review_required", "run_id", "severity", "source", "status",
          "target_role");

  public AuditEvent {
    Objects.requireNonNull(action, "action");
    Objects.requireNonNull(correlationId, "correlationId");
    metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    for (Map.Entry<String, Object> entry : metadata.entrySet()) {
      if (!METADATA_KEYS.contains(entry.getKey())) {
        throw new IllegalArgumentException("Audit metadata key outside the contract: " + entry.getKey());
      }
      Object value = entry.getValue();
      if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) {
        throw new IllegalArgumentException("Audit metadata values must be scalars");
      }
      if (value instanceof String text && text.length() > 200) {
        throw new IllegalArgumentException("Audit metadata value too long");
      }
    }
  }
}
