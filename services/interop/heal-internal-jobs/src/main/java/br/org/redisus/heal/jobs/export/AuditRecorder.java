package br.org.redisus.heal.jobs.export;

import br.org.redisus.heal.platform.audit.AuditEvent;

/** Appends to the shared audit trail in its own transaction. */
@FunctionalInterface
public interface AuditRecorder {
  void record(AuditEvent event);
}
