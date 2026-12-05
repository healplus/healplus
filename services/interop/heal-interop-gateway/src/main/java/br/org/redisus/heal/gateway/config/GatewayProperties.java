package br.org.redisus.heal.gateway.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Gateway configuration. Secrets arrive through environment variables, never through this file. */
@ConfigurationProperties("heal.gateway")
public record GatewayProperties(
    /** Public FHIR base, e.g. https://interop.example.org/fhir. Used in links and capability. */
    URI publicBaseUrl,
    @DefaultValue Internal internal,
    @DefaultValue Smart smart,
    @DefaultValue List<TrustedIssuer> issuers,
    @DefaultValue Access access,
    @DefaultValue Intake intake,
    @DefaultValue Storage storage,
    @DefaultValue Events events) {

  /** Clinical FHIR store reachable only on the internal network. */
  public record Internal(
      URI fhirBaseUrl,
      /** Raw gateway service token; the store holds only its SHA-256. */
      String serviceToken,
      @DefaultValue("5s") Duration connectTimeout,
      @DefaultValue("30s") Duration readTimeout) {}

  /** SMART App Launch discovery values published at .well-known/smart-configuration. */
  public record Smart(
      URI issuer,
      URI authorizationEndpoint,
      URI tokenEndpoint,
      URI jwksUri,
      URI revocationEndpoint,
      URI introspectionEndpoint,
      URI managementEndpoint) {}

  /**
   * Accepted token issuers. {@code kind=smart} tokens carry SMART scopes; {@code kind=first-party}
   * tokens come from the Heal+ identity provider and are mapped to user-level scopes by role.
   */
  public record TrustedIssuer(
      String issuer,
      String audience,
      @DefaultValue("smart") String kind,
      /** Claim path holding the clinical role for first-party tokens, e.g. app_metadata.role. */
      @DefaultValue("app_metadata.role") String roleClaim,
      @DefaultValue({"nurse", "physician", "clinician", "admin"}) Set<String> clinicalRoles) {}

  public record Access(
      @DefaultValue({
            "Patient", "Encounter", "Observation", "DiagnosticReport", "Condition", "CarePlan", "Media",
            "Task", "Consent", "Provenance", "Practitioner", "PractitionerRole", "Organization", "CareTeam"
          })
          Set<String> readableTypes,
      @DefaultValue({
            "Patient", "Encounter", "Observation", "DiagnosticReport", "Condition", "CarePlan", "Consent",
            "Practitioner", "PractitionerRole", "Organization", "CareTeam"
          })
          Set<String> writableTypes,
      /** Maximum size of a FHIR resource written through the generic endpoints. */
      @DefaultValue("1048576") int maxResourceBytes) {}

  public record Intake(
      @DefaultValue("8") int maxImages,
      @DefaultValue("10485760") int maxImageBytes,
      @DefaultValue("12000000") long maxImagePixels,
      @DefaultValue("29360128") int maxRequestBytes) {}

  public record Storage(
      String endpoint,
      @DefaultValue("us-east-1") String region,
      String bucket,
      @DefaultValue("true") boolean pathStyle,
      @DefaultValue("false") boolean serverSideEncryption) {}

  public record Events(@DefaultValue("false") boolean enabled, @DefaultValue("heal.clinical.resource-events") String topic) {}
}
