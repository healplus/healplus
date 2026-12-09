package br.org.redisus.heal.ml.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings of the ML worker. Secrets come from the environment and are never logged. */
@ConfigurationProperties("heal.ml-worker")
public record MlWorkerProperties(
    /** Off by default: the Python worker stays in charge until the analyzer port lands. */
    @DefaultValue("false") boolean enabled,
    URI fhirBaseUrl,
    /** Raw ml-platform service token; the FHIR server stores only its SHA-256. */
    String serviceToken,
    @DefaultValue("3") int maxAttempts,
    @DefaultValue("15m") Duration staleAfter,
    @DefaultValue("2s") Duration idleDelay,
    @DefaultValue Storage storage) {

  public record Storage(
      String endpoint,
      @DefaultValue("us-east-1") String region,
      @DefaultValue("heal-clinical-images") String bucket,
      @DefaultValue("true") boolean pathStyle,
      @DefaultValue("true") boolean serverSideEncryption) {}
}
