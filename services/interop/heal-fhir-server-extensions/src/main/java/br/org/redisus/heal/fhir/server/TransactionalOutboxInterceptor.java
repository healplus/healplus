package br.org.redisus.heal.fhir.server;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.Set;
import java.util.UUID;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.springframework.stereotype.Component;

/**
 * Writes one outbox row per clinical resource change inside the JPA transaction that stores the
 * resource (pre-commit). Either both commit or neither does, so no event is lost or invented.
 * The relay in heal-internal-jobs publishes the rows to the bus.
 */
@Component
@Interceptor
public class TransactionalOutboxInterceptor {

  static final Set<String> PUBLISHED_TYPES =
      Set.of(
          "Patient",
          "Encounter",
          "Media",
          "Task",
          "Observation",
          "DiagnosticReport",
          "Condition",
          "CarePlan",
          "Consent",
          "Provenance");

  static final String INSERT =
      "INSERT INTO heal_outbox (event_id, event_type, resource_type, resource_id, version_id, correlation_id, actor_role)"
          + " VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)";

  @PersistenceContext private EntityManager entityManager;

  public TransactionalOutboxInterceptor() {}

  TransactionalOutboxInterceptor(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  @Hook(Pointcut.STORAGE_PRECOMMIT_RESOURCE_CREATED)
  public void created(IBaseResource resource, RequestDetails request) {
    record("resource.created", resource, request);
  }

  @Hook(Pointcut.STORAGE_PRECOMMIT_RESOURCE_UPDATED)
  public void updated(IBaseResource previous, IBaseResource next, RequestDetails request) {
    record("resource.updated", next, request);
  }

  @Hook(Pointcut.STORAGE_PRECOMMIT_RESOURCE_DELETED)
  public void deleted(IBaseResource resource, RequestDetails request) {
    record("resource.deleted", resource, request);
  }

  void record(String eventType, IBaseResource resource, RequestDetails request) {
    if (resource == null || !PUBLISHED_TYPES.contains(resource.fhirType())) {
      return;
    }
    var id = resource.getIdElement();
    if (id == null || !id.hasIdPart()) {
      return;
    }
    entityManager
        .createNativeQuery(INSERT)
        .setParameter(1, UUID.randomUUID())
        .setParameter(2, eventType)
        .setParameter(3, resource.fhirType())
        .setParameter(4, id.getIdPart())
        .setParameter(5, id.hasVersionIdPart() ? id.getVersionIdPart() : null)
        .setParameter(6, HealRequestContext.correlationId(request))
        .setParameter(7, HealRequestContext.role(request).map(role -> role.id()).orElse("system"))
        .executeUpdate();
  }
}
