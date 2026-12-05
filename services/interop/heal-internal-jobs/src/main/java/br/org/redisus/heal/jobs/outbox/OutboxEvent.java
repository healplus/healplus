package br.org.redisus.heal.jobs.outbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/** Bus contract consumed by the gateway ({@code ClinicalEvent}); technical identifiers only. */
public record OutboxEvent(
    @JsonProperty("event_id") UUID eventId,
    @JsonProperty("event_type") String eventType,
    @JsonProperty("resource_type") String resourceType,
    @JsonProperty("resource_id") String resourceId,
    @JsonProperty("version_id") String versionId,
    @JsonProperty("correlation_id") String correlationId,
    @JsonProperty("actor_role") String actorRole,
    @JsonProperty("occurred_at") String occurredAt) {}
