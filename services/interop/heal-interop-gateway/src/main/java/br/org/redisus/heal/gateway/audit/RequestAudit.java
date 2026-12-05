package br.org.redisus.heal.gateway.audit;

import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.platform.audit.AuditEvent;
import br.org.redisus.heal.platform.audit.AuditTrail;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Audit state of one gateway request. Controllers fill it as decisions are made; the success path
 * or the exception handler records it exactly once.
 */
public final class RequestAudit {

  static final String ATTRIBUTE = RequestAudit.class.getName();

  private final String correlationId;
  private final String action;
  private SmartAccess access;
  private String targetType;
  private String targetId;
  private String patientId;
  private String caseId;
  private final Map<String, Object> metadata = new LinkedHashMap<>();
  private boolean recorded;

  private RequestAudit(String correlationId, String action) {
    this.correlationId = correlationId;
    this.action = action;
  }

  public static RequestAudit begin(HttpServletRequest request, String correlationId, String action) {
    RequestAudit audit = new RequestAudit(correlationId, action);
    request.setAttribute(ATTRIBUTE, audit);
    return audit;
  }

  public static RequestAudit current(HttpServletRequest request) {
    Object value = request.getAttribute(ATTRIBUTE);
    return value instanceof RequestAudit audit ? audit : null;
  }

  public RequestAudit access(SmartAccess value) {
    this.access = value;
    return this;
  }

  public RequestAudit target(String type, String id) {
    this.targetType = type;
    this.targetId = id;
    return this;
  }

  public RequestAudit patient(String id) {
    this.patientId = id;
    return this;
  }

  public RequestAudit caseId(String id) {
    this.caseId = id;
    return this;
  }

  public RequestAudit meta(String key, Object value) {
    if (value != null) {
      metadata.put(key, value);
    }
    return this;
  }

  public String correlationId() {
    return correlationId;
  }

  /** Records once; later calls are ignored so the handler cannot duplicate a success entry. */
  public void finish(AuditTrail trail, String outcome, int httpStatus) {
    if (recorded) {
      return;
    }
    recorded = true;
    metadata.put("http_status", httpStatus);
    trail.record(
        new AuditEvent(
            access == null ? "system" : access.actorType(),
            access == null || access.subject() == null ? "anonymous" : access.subject(),
            access == null ? "unknown" : access.actorRole(),
            access == null ? null : access.clientId(),
            action,
            targetType == null ? "unknown" : targetType,
            targetId == null ? "-" : targetId,
            patientId,
            caseId,
            correlationId,
            outcome,
            metadata));
  }
}
