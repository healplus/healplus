package br.org.redisus.heal.gateway.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Bus message produced by the outbox relay. Technical identifiers only; no clinical content. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ClinicalEvent(
    @JsonProperty("event_id") UUID eventId,
    @JsonProperty("event_type") String eventType,
    @JsonProperty("resource_type") String resourceType,
    @JsonProperty("resource_id") String resourceId,
    @JsonProperty("version_id") String versionId,
    @JsonProperty("correlation_id") String correlationId,
    @JsonProperty("actor_role") String actorRole,
    @JsonProperty("occurred_at") String occurredAt) {

  static final Set<String> TYPES = Set.of("resource.created", "resource.updated", "resource.deleted");
  private static final Pattern RESOURCE = Pattern.compile("^[A-Z][A-Za-z]{1,63}$");
  private static final Pattern ID = Pattern.compile("^[A-Za-z0-9\\-.]{1,64}$");

  public boolean wellFormed() {
    return eventId != null
        && TYPES.contains(eventType)
        && resourceType != null && RESOURCE.matcher(resourceType).matches()
        && resourceId != null && ID.matcher(resourceId).matches();
  }
}
