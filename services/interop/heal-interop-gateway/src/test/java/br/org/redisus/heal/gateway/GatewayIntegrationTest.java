package br.org.redisus.heal.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator;
import br.org.redisus.heal.gateway.events.ClinicalEvent;
import br.org.redisus.heal.gateway.events.ClinicalEventConsumer;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * End-to-end checks of the gateway with a real Postgres (audit trail, inbox) and a fake internal
 * FHIR store. Skipped when Docker is not available.
 */
@SpringBootTest(
    properties = {
      "heal.gateway.public-base-url=https://interop.test/fhir",
      "heal.gateway.internal.service-token=gateway-test-token-0123456789abcdefghij",
      "heal.gateway.issuers[0].issuer=https://idp.test",
      "heal.gateway.issuers[0].audience=heal-fhir",
      "heal.gateway.issuers[0].kind=smart",
      "heal.gateway.smart.issuer=https://idp.test",
      "heal.gateway.smart.authorization-endpoint=https://idp.test/authorize",
      "heal.gateway.smart.token-endpoint=https://idp.test/token",
      "heal.gateway.events.enabled=true",
      "spring.kafka.listener.auto-startup=false"
    })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class GatewayIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine3.24");

  static final FakeFhirStore STORE = new FakeFhirStore();

  @DynamicPropertySource
  static void store(DynamicPropertyRegistry registry) {
    registry.add("heal.gateway.internal.fhir-base-url", STORE::baseUrl);
  }

  @AfterAll
  static void stop() {
    STORE.close();
  }

  @MockitoBean ObjectStorage storage;
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired AuditTrail audit;
  @Autowired ClinicalEventConsumer events;
  private final FhirContext fhir = FhirContext.forR4Cached();

  @BeforeEach
  void reset() {
    STORE.reset();
  }

  @Test
  void capabilityAndSmartDiscoveryArePublic() throws Exception {
    mvc.perform(get("/fhir/metadata"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.resourceType").value("CapabilityStatement"))
        .andExpect(jsonPath("$.fhirVersion").value("4.0.1"));
    mvc.perform(get("/fhir/.well-known/smart-configuration"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.token_endpoint").value("https://idp.test/token"));
  }

  @Test
  void clinicalDataRequiresAToken() throws Exception {
    mvc.perform(get("/fhir/Patient/p1")).andExpect(status().isUnauthorized());
    assertThat(STORE.seen).isEmpty();
  }

  @Test
  void patientScopedAppCannotReadAnotherPatient() throws Exception {
    STORE.reply("GET", "Patient/p1", 200, fhir.newJsonParser().encodeResourceToString(new Patient().setId("p1")));
    long deniedBefore = count("denied");

    mvc.perform(get("/fhir/Patient/p1").with(smart("patient/Patient.r", "p2")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.resourceType").value("OperationOutcome"));

    assertThat(count("denied")).isGreaterThan(deniedBefore);
  }

  @Test
  void readWithLaunchContextAndConsentIsForwardedAndRewritten() throws Exception {
    Patient patient = new Patient();
    patient.setId("p1");
    patient.getMeta().setSource(STORE.baseUrl() + "/secret-source");
    STORE.reply("GET", "Patient/p1", 200, fhir.newJsonParser().encodeResourceToString(patient));
    STORE.reply("GET", "Consent", 200, consentBundle("partner-app", "access"));

    mvc.perform(get("/fhir/Patient/p1").with(smart("patient/Patient.r", "p1")).header("X-Correlation-ID", "corr-12345678"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Correlation-ID", "corr-12345678"))
        .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
        .andExpect(jsonPath("$.id").value("p1"))
        .andExpect(jsonPath("$.meta.source").doesNotExist());

    assertThat(STORE.seen).allSatisfy(seen -> {
      assertThat(seen.authorization()).isEqualTo("Bearer gateway-test-token-0123456789abcdefghij");
      assertThat(seen.correlationId()).isEqualTo("corr-12345678");
    });
  }

  @Test
  void readWithoutConsentIsDenied() throws Exception {
    STORE.reply("GET", "Patient/p1", 200, fhir.newJsonParser().encodeResourceToString(new Patient().setId("p1")));
    STORE.reply("GET", "Consent", 200, fhir.newJsonParser().encodeResourceToString(new Bundle().setType(Bundle.BundleType.SEARCHSET)));

    mvc.perform(get("/fhir/Patient/p1").with(smart("patient/Patient.r", "p1")))
        .andExpect(status().isForbidden());
  }

  @Test
  void searchRejectsIncludesAndChains() throws Exception {
    mvc.perform(get("/fhir/Observation").param("_include", "Observation:subject").with(smart("patient/Observation.rs", "p1")))
        .andExpect(status().isBadRequest());
    mvc.perform(get("/fhir/Observation").param("subject.name", "x").with(smart("patient/Observation.rs", "p1")))
        .andExpect(status().isBadRequest());
    assertThat(STORE.seen).isEmpty();
  }

  @Test
  void imageIntakeRequiresExplicitConsentConfirmation() throws Exception {
    mvc.perform(post("/fhir/Task/$submit-image-analysis").with(smart("user/Media.c user/Task.c", null))
            .contentType("application/fhir+json").content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.issue[0].diagnostics").value(org.hamcrest.Matchers.containsString("X-Patient-Consent")));
  }

  @Test
  void auditTrailIsChainedAndAppendOnly() throws Exception {
    mvc.perform(get("/fhir/Patient/p1").with(smart("patient/Patient.r", "p9"))).andExpect(status().is4xxClientError());

    assertThat(audit.verifyChain()).isEqualTo(-1);
    assertThatThrownBy(() -> jdbc.update("UPDATE audit_event SET outcome = 'succeeded'")).isNotNull();
    assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_event")).isNotNull();
    assertThat(audit.verifyChain()).isEqualTo(-1);
  }

  @Test
  void busEventsAreProcessedOnce() {
    ClinicalEvent event = new ClinicalEvent(UUID.randomUUID(), "resource.created", "Task", "t1", "1",
        "corr-12345678", "gateway", "2026-06-01T12:00:00Z");

    assertThat(events.handle(event)).isTrue();
    assertThat(events.handle(event)).isFalse();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'clinical_event_received'"
        + " AND target_id = 't1'", Long.class)).isEqualTo(1L);
  }

  private long count(String outcome) {
    return jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE outcome = ?", Long.class, outcome);
  }

  private static JwtRequestPostProcessor smart(String scope, String patient) {
    return jwt().jwt(token -> {
      token.issuer("https://idp.test").subject("app-user").claim("client_id", "partner-app").claim("scope", scope)
          .audience(java.util.List.of("heal-fhir"));
      if (patient != null) {
        token.claim("patient", patient);
      } else {
        token.claim("fhirUser", "Practitioner/pr1");
      }
    });
  }

  private String consentBundle(String clientId, String action) {
    Consent consent = new Consent();
    consent.setStatus(Consent.ConsentState.ACTIVE);
    consent.setPatient(new Reference("Patient/p1"));
    consent.setScope(new CodeableConcept(new Coding("http://terminology.hl7.org/CodeSystem/consentscope", "patient-privacy", null)));
    consent.getProvision().setType(Consent.ConsentProvisionType.PERMIT);
    consent.getProvision().addActor().setReference(new Reference().setIdentifier(
        new Identifier().setSystem(ConsentEvaluator.CLIENT_ID_SYSTEM).setValue(clientId)));
    consent.getProvision().addAction().addCoding()
        .setSystem("http://terminology.hl7.org/CodeSystem/consentaction").setCode(action);
    Bundle bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    bundle.addEntry().setResource(consent);
    return fhir.newJsonParser().encodeResourceToString(bundle);
  }
}
