package br.org.redisus.heal.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator;
import br.org.redisus.heal.gateway.events.ClinicalEvent;
import br.org.redisus.heal.gateway.events.ClinicalEventConsumer;
import br.org.redisus.heal.gateway.takere.TakereSettings;
import br.org.redisus.heal.gateway.takere.TakereSubscriptions;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.time.Instant;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Subscription;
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
      "heal.takere.partners[0].issuer=https://idp.test",
      "heal.takere.partners[0].client-id=test-a",
      "heal.takere.partners[0].requester=takere-a",
      "heal.takere.partners[0].owner=healplus-001",
      "heal.takere.partners[0].endpoint=https://a.test/notify",
      "heal.takere.partners[0].secret=${random.uuid}",
      "heal.takere.partners[1].issuer=https://idp.test",
      "heal.takere.partners[1].client-id=test-b",
      "heal.takere.partners[1].requester=takere-b",
      "heal.takere.partners[1].owner=healplus-001",
      "heal.takere.partners[1].endpoint=https://b.test/notify",
      "heal.takere.partners[1].secret=${random.uuid}",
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
  @Autowired TakereSubscriptions subscriptions;
  @Autowired TakereSettings settings;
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
        .andExpect(jsonPath("$.fhirVersion").value("4.0.1"))
        .andExpect(jsonPath("$.rest[0].resource[?(@.type == 'Subscription')].interaction[*].code")
            .value(org.hamcrest.Matchers.containsInAnyOrder("create", "read", "delete")));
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
  void partnerIntakeRejectsInvalidContentBeforeContactingTheStore() throws Exception {
    for (String type : java.util.List.of("", "text/plain", "application/fhir+json")) {
      var request = post("/fhir/Task/$submit-image-analysis")
          .with(system("test-a", "system/Media.c system/Task.cr"))
          .header("X-Patient-Consent", "true").content("{}");
      if (!type.isEmpty()) {
        request.contentType(type);
      }
      if ("application/fhir+json".equals(type)) {
        request.header("Content-Encoding", "gzip");
      }
      mvc.perform(request).andExpect(status().isUnsupportedMediaType())
          .andExpect(jsonPath("$.resourceType").value("OperationOutcome"));
    }
    assertThat(STORE.seen).isEmpty();
  }

  @Test
  void incompleteConsentSearchCannotHideADenialOnTheNextPage() throws Exception {
    Bundle page = fhir.newJsonParser().parseResource(Bundle.class, consentBundle("partner-app", "access"));
    page.addLink().setRelation("next").setUrl(STORE.baseUrl() + "?_getpages=more");
    STORE.reply("GET", "Consent", 200, fhir.newJsonParser().encodeResourceToString(page));
    mvc.perform(get("/fhir/Patient/p1").with(smart("patient/Patient.r", "p1"))).andExpect(status().isForbidden());
    assertThat(STORE.seen).hasSize(1);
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

  @Test
  @org.springframework.transaction.annotation.Transactional
  void kafkaReplayAndDistinctEventsForTheSameVersionQueueOnlyOneDelivery() {
    ClinicalEvent event = new ClinicalEvent(UUID.randomUUID(), "resource.updated", "Task", "t2", "3",
        "corr-12345678", "ml-platform", "2026-06-01T12:00:00Z");
    assertThat(events.handle(event)).isTrue();
    assertThat(events.handle(event)).isFalse();
    assertThat(events.handle(new ClinicalEvent(UUID.randomUUID(), event.eventType(), event.resourceType(),
        event.resourceId(), event.versionId(), event.correlationId(), event.actorRole(), event.occurredAt()))).isTrue();
    assertThat(jdbc.queryForList("SELECT event_id FROM takere_delivery WHERE task_id = 't2' AND state = 'pending'",
        UUID.class)).containsExactly(event.eventId());
  }

  @Test
  void subscriptionLifecycleIsScopedAndDoesNotReactivateAnOldDelivery() throws Exception {
    String route = "/fhir/Subscription";
    var partner = settings.partners().getFirst();
    String scopes = "system/Subscription.crd system/Task.r";
    var response = mvc.perform(post(route).with(system("test-a", scopes))
            .contentType("application/fhir+json").content(SUBSCRIPTION))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("active"))
        .andExpect(jsonPath("$.channel.payload").doesNotExist())
        .andExpect(jsonPath("$.channel.header").doesNotExist())
        .andReturn().getResponse();
    assertThat(response.getContentAsString()).doesNotContain("texto-do-cliente");
    String id = fhir.newJsonParser().parseResource(Subscription.class, response.getContentAsString())
        .getIdElement().getIdPart();
    assertThat(response.getHeader("Location")).isEqualTo("https://interop.test/fhir/Subscription/" + id);
    assertThat(subscriptions.active(partner, Instant.EPOCH)).isEmpty();
    assertThat(subscriptions.active(partner)).contains(UUID.fromString(id));
    var changedDestination = new TakereSettings.Partner(partner.issuer(), partner.clientId(), partner.requester(),
        partner.owner(), java.net.URI.create("https://a.test/moved"), partner.secret());
    assertThat(subscriptions.active(changedDestination)).isEmpty();
    var activation = jdbc.queryForObject("SELECT active_since FROM takere_subscription WHERE id = ?",
        java.sql.Timestamp.class, UUID.fromString(id)).toInstant();
    assertThat(subscriptions.active(partner, activation)).contains(UUID.fromString(id));

    mvc.perform(post(route).with(system("test-a", scopes)).contentType("application/fhir+json").content(SUBSCRIPTION))
        .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
    mvc.perform(get(route + "/" + id).with(system("test-a", scopes)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.channel.endpoint").value("https://a.test/notify"));
    mvc.perform(get(route + "/" + id).with(system("test-b", scopes))).andExpect(status().isNotFound());
    mvc.perform(delete(route + "/" + id).with(system("test-b", scopes))).andExpect(status().isNotFound());
    mvc.perform(delete(route + "/" + id).with(system("test-a", "system/Subscription.r")))
        .andExpect(status().isForbidden());
    mvc.perform(delete(route + "/" + id).with(system("test-a", scopes))).andExpect(status().isNoContent());
    mvc.perform(get(route + "/" + id).with(system("test-a", scopes))).andExpect(status().isNotFound());
    assertThat(subscriptions.active(partner)).isEmpty();

    mvc.perform(post(route).with(system("test-a", scopes)).contentType("application/fhir+json").content(SUBSCRIPTION))
        .andExpect(status().isCreated());
    UUID newId = subscriptions.active(partner).orElseThrow();
    assertThat(newId).isNotEqualTo(UUID.fromString(id));
    assertThat(subscriptions.active(partner, activation)).isEmpty();
    mvc.perform(delete(route + "/" + newId).with(system("test-a", scopes))).andExpect(status().isNoContent());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'subscription_delete'"
        + " AND target_id = ? AND outcome = 'succeeded'", Long.class, id)).isEqualTo(1L);
    assertThat(STORE.seen).isEmpty();
  }

  @Test
  void subscriptionRejectsUntrustedDestinationsAndUnexpectedFields() throws Exception {
    String route = "/fhir/Subscription";
    String scopes = "system/Subscription.c system/Task.r";
    for (String body : java.util.List.of(
        SUBSCRIPTION.replace("a.test", "b.test"),
        SUBSCRIPTION.replace("takere-a", "takere-b"),
        SUBSCRIPTION.replace("requested", "active"),
        SUBSCRIPTION.replace("texto-do-cliente", " "),
        SUBSCRIPTION.replace("\"channel\"", "\"end\":\"2030-01-01T00:00:00Z\",\"channel\""),
        SUBSCRIPTION.replace("\"type\"", "\"header\":[\"X-Injection: test\"],\"type\""),
        SUBSCRIPTION.replace("\"type\"", "\"payload\":\"application/fhir+json\",\"type\""))) {
      var response = mvc.perform(post(route).with(system("test-a", scopes)).contentType("application/fhir+json")
              .content(body))
          .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.resourceType").value("OperationOutcome"))
          .andReturn().getResponse();
      assertThat(response.getContentAsString()).doesNotContain("texto-do-cliente", "X-Injection", ".test/notify");
    }
    mvc.perform(post(route).with(system("test-a", scopes)).contentType("application/fhir+json")
        .content(SUBSCRIPTION.replace("\"type\"", "\"type\":\"sms\",\"type\""))).andExpect(status().isBadRequest());
    mvc.perform(post(route).with(system("test-a", scopes)).contentType("text/plain").content(SUBSCRIPTION))
        .andExpect(status().isUnsupportedMediaType());
    mvc.perform(post(route).with(system("test-a", scopes)).contentType("application/fhir+json").content("x".repeat(8193)))
        .andExpect(status().is(413));
    mvc.perform(post(route).with(system("test-a", "system/Subscription.c")).contentType("application/fhir+json")
        .content(SUBSCRIPTION)).andExpect(status().isForbidden());
    mvc.perform(post(route).with(system("unregistered", scopes)).contentType("application/fhir+json")
        .content(SUBSCRIPTION)).andExpect(status().isForbidden());
    assertThat(subscriptions.active(settings.partners().getFirst())).isEmpty();
    assertThat(STORE.seen).isEmpty();
  }

  private static final String SUBSCRIPTION = """
      {
        "resourceType": "Subscription", "status": "requested", "reason": "texto-do-cliente",
        "criteria": "Task?requester=Organization/takere-a&owner=Organization/healplus-001",
        "channel": {"type": "rest-hook", "endpoint": "https://a.test/notify"}
      }
      """;

  private static JwtRequestPostProcessor system(String clientId, String scopes) {
    return jwt().jwt(token -> token.issuer("https://idp.test").subject(clientId)
        .claim("client_id", clientId).claim("scope", scopes).audience(java.util.List.of("heal-fhir")));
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
