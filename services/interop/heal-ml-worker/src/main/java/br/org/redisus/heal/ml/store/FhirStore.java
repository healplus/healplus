package br.org.redisus.heal.ml.store;

import java.time.Instant;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;

/** What the ML worker may do on the clinical FHIR store with the {@code ml-platform} role. */
public interface FhirStore {

  /** A resource and the ETag that guards its next update. */
  record Versioned<T extends Resource>(T resource, String etag) {}

  String base();

  /** Image analysis Tasks in {@code status}, oldest first; {@code lastUpdatedBefore} may be null. */
  List<Task> searchAnalysisTasks(Task.TaskStatus status, int count, Instant lastUpdatedBefore);

  <T extends Resource> Versioned<T> read(Class<T> type, String id);

  /** Conditional update; {@code false} when another writer changed the resource first. */
  boolean update(Resource resource, String etag);

  void transaction(Bundle bundle);
}
