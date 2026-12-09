package br.org.redisus.heal.clinical.security;

import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Security boundary events (denied access, revoked sessions) appended to the shared hash-chained
 * audit trail. Metadata holds stable reason codes only, never request content.
 */
public class SecurityEvents {

  private static final Logger LOG = LoggerFactory.getLogger(SecurityEvents.class);

  private final AuditTrail trail;

  public SecurityEvents(AuditTrail trail) {
    this.trail = trail;
  }

  public void record(
      ClinicalUser user, String action, String outcome, String reasonCode, String targetId, String requestId) {
    try {
      trail.record(new AuditEvent(
          "human",
          user == null ? "anonymous" : user.uid(),
          user == null ? "unknown" : user.auditRole(),
          "heal-clinical-api",
          action,
          "security_boundary",
          targetId.length() > 180 ? targetId.substring(0, 180) : targetId,
          null,
          null,
          requestId,
          outcome,
          Map.of("source", "clinical_api", "reason_code", reasonCode)));
    } catch (RuntimeException e) {
      // The answer to the caller does not change; operations must watch this signal.
      LOG.error("Audit trail write failed: {} request_id={}", e.getClass().getSimpleName(), requestId);
    }
  }
}
