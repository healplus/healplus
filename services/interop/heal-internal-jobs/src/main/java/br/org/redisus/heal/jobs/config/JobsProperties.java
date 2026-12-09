package br.org.redisus.heal.jobs.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings of the internal jobs. Secrets come from the environment and are never logged. */
@ConfigurationProperties("heal.jobs")
public record JobsProperties(
    /** {@code role:sha256,...} of the tokens allowed to trigger jobs over HTTP. */
    @DefaultValue("") String triggerTokens,
    @DefaultValue Database outboxDatabase,
    @DefaultValue Database auditDatabase,
    @DefaultValue Outbox outbox,
    @DefaultValue Export export,
    @DefaultValue Clinical clinical) {

  /**
   * Wound case mapping for the clinical core (I-01): FHIR export of a case and publication to the
   * clinical FHIR store with the clinical-core role.
   */
  public record Clinical(
      @DefaultValue("false") boolean enabled,
      URI fhirBaseUrl,
      /** Raw clinical-core service token; the FHIR server stores only its SHA-256. */
      String serviceToken,
      @DefaultValue("33554432") int maxRequestBytes) {}

  public record Database(String url, String username, String password) {}

  public record Outbox(
      @DefaultValue("true") boolean enabled,
      @DefaultValue("heal.clinical.resource-events") String topic,
      @DefaultValue("100") int batchSize,
      @DefaultValue("5s") Duration initialBackoff,
      @DefaultValue("10m") Duration maxBackoff,
      @DefaultValue("10s") Duration sendTimeout) {}

  public record Export(
      URI fhirBaseUrl,
      /** Raw data-export service token; the FHIR server stores only its SHA-256. */
      String serviceToken,
      /** Base64 HMAC key (at least 32 bytes) held only by the clinical platform. */
      String pseudonymKey,
      @DefaultValue({"Patient", "Encounter", "Condition", "Observation", "DiagnosticReport", "CarePlan", "Media", "Task"})
          List<String> types,
      @DefaultValue("5s") Duration pollInterval,
      @DefaultValue("30m") Duration maxWait,
      @DefaultValue("67108864") int maxFileBytes,
      @DefaultValue Storage storage) {}

  public record Storage(
      String endpoint,
      @DefaultValue("us-east-1") String region,
      @DefaultValue("heal-data-platform") String bucket,
      @DefaultValue("true") boolean pathStyle,
      @DefaultValue("false") boolean serverSideEncryption) {}
}
