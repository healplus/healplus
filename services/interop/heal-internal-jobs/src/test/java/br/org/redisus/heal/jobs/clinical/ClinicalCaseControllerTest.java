package br.org.redisus.heal.jobs.clinical;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.org.redisus.heal.clinical.ClinicalCaseExporter;
import br.org.redisus.heal.clinical.WoundBundleContract;
import br.org.redisus.heal.clinical.WoundCaseMapper;
import br.org.redisus.heal.fhir.core.ServiceTokenRegistry;
import br.org.redisus.heal.jobs.config.JobsProperties;
import br.org.redisus.heal.platform.audit.AuditEvent;
import ca.uhn.fhir.context.FhirContext;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ClinicalCaseControllerTest {

  private static final String CORE_TOKEN = "clinical-core-token-0123456789abcdefghij";
  private static final String EXPORT_TOKEN = "data-export-token-0123456789abcdefghijk";
  private static final String STORE_TOKEN = "store-clinical-core-0123456789abcdefghij";

  private static final String TIMELINE = """
      {"lesion": {"id": "lesion-sintetica-01", "wound_type": "venous_ulcer", "location": "perna esquerda",
                  "unit_id": "UBS-Sintetica"},
       "patient": {"id": "patient-sintetico-01", "name": "Paciente Sintetico"},
       "evaluations": [{"id": "evaluation-sintetica-01", "evaluation_date": "2026-11-15T10:00:00-03:00",
                        "professional_id": "user-sintetico", "professional_name": "Profissional Sintetico",
                        "wound_area_cm2": 6.5,
                        "inference_result": {"model_version": "heal-demo-v1", "generated_at": "2026-11-15T10:05:00-03:00",
                                             "inference": {"etiology": "VENOUS_ULCER", "confidence": 0.8},
                                             "review": {"status": "approved", "reviewer_id": "user-sintetico"}}}]}
      """;

  private HttpServer store;
  private final AtomicInteger storeStatus = new AtomicInteger(200);
  private final AtomicReference<String> storeAuthorization = new AtomicReference<>();
  private final AtomicReference<String> storeBody = new AtomicReference<>();
  private final List<AuditEvent> audit = new CopyOnWriteArrayList<>();
  private MockMvc mvc;

  @BeforeEach
  void start() throws IOException {
    store = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    store.createContext("/fhir", exchange -> {
      storeAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
      storeBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = storeStatus.get() == 200
          ? "{\"resourceType\":\"Bundle\",\"type\":\"transaction-response\"}".getBytes(StandardCharsets.UTF_8)
          : "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"diagnostics\":\"Paciente Sintetico\"}]}"
              .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/fhir+json");
      exchange.sendResponseHeaders(storeStatus.get(), body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    store.start();

    FhirContext fhir = FhirContext.forR4Cached();
    Clock clock = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.ofHours(-3));
    ClinicalCaseService service = new ClinicalCaseService(
        new ClinicalCaseExporter(new WoundCaseMapper(clock), new WoundBundleContract(fhir)),
        new ClinicalStoreClient(URI.create("http://127.0.0.1:" + store.getAddress().getPort() + "/fhir"), STORE_TOKEN),
        audit::add,
        fhir);
    JobsProperties properties = new JobsProperties(
        "clinical-core:" + ServiceTokenRegistry.sha256Hex(CORE_TOKEN)
            + ",data-export:" + ServiceTokenRegistry.sha256Hex(EXPORT_TOKEN),
        null, null, null, null, new JobsProperties.Clinical(true, null, null, 64 * 1024));
    mvc = MockMvcBuilders.standaloneSetup(new ClinicalCaseController(service, properties)).build();
  }

  @AfterEach
  void stop() {
    store.stop(0);
  }

  @Test
  void exportRequiresTheClinicalCoreRole() throws Exception {
    mvc.perform(post("/internal/clinical-cases/fhir-export").content(TIMELINE))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/internal/clinical-cases/fhir-export").header("Authorization", "Bearer " + EXPORT_TOKEN)
            .content(TIMELINE))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void exportsTheContractBundle() throws Exception {
    mvc.perform(post("/internal/clinical-cases/fhir-export?bundleType=transaction")
            .header("Authorization", "Bearer " + CORE_TOKEN)
            .contentType(MediaType.APPLICATION_JSON).content(TIMELINE))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.contract_version").value("2026-12-09"))
        .andExpect(jsonPath("$.case_id").value("lesion-sintetica-01"))
        .andExpect(jsonPath("$.evaluation_id").value("evaluation-sintetica-01"))
        .andExpect(jsonPath("$.bundle.resourceType").value("Bundle"))
        .andExpect(jsonPath("$.bundle.type").value("transaction"));
    assertThat(storeBody.get()).as("export does not write").isNull();
  }

  @Test
  void invalidInputGetsAReasonCodeWithoutClinicalValues() throws Exception {
    mvc.perform(post("/internal/clinical-cases/fhir-export?evaluationId=evaluation-x")
            .header("Authorization", "Bearer " + CORE_TOKEN).content(TIMELINE))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.error").value("evaluation_not_in_case"));
    mvc.perform(post("/internal/clinical-cases/fhir-export")
            .header("Authorization", "Bearer " + CORE_TOKEN).content("[1, 2]"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid_json"));
    mvc.perform(post("/internal/clinical-cases/fhir-export")
            .header("Authorization", "Bearer " + CORE_TOKEN).content("x".repeat(70 * 1024)))
        .andExpect(status().is(413));
  }

  @Test
  void publicationNeedsExplicitAuthorizationAndSendsNothingWithoutIt() throws Exception {
    String body = "{\"contract_version\": \"2026-12-09\", \"timeline\": " + TIMELINE + ", \"authorization\": {\"actor_id\": \"user-sintetico\","
        + " \"consent_reference\": \"Consent/c-1\", \"consent_scope\": \"fhir_publication\", \"purpose\": \"care\","
        + " \"rollback_reference\": \"rb-1\", \"user_action_confirmed\": false, \"institution_approved\": true}}";

    mvc.perform(post("/internal/clinical-cases/fhir-publication")
            .header("Authorization", "Bearer " + CORE_TOKEN).content(body))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.error").value("user_action_required"));
    assertThat(storeBody.get()).isNull();
    assertThat(audit).isEmpty();
  }

  @Test
  void publishesTransactionWithTheStoreTokenAndAudits() throws Exception {
    mvc.perform(post("/internal/clinical-cases/fhir-publication")
            .header("Authorization", "Bearer " + CORE_TOKEN)
            .header("X-Correlation-ID", "11111111-2222-3333-4444-555555555555")
            .content(authorizedPublication()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("published"))
        .andExpect(jsonPath("$.response.type").value("transaction-response"));

    assertThat(storeAuthorization.get()).isEqualTo("Bearer " + STORE_TOKEN);
    assertThat(storeBody.get()).contains("\"type\":\"transaction\"").contains("\"method\":\"PUT\"");
    assertThat(audit).singleElement().satisfies(event -> {
      assertThat(event.action()).isEqualTo("fhir_publication");
      assertThat(event.outcome()).isEqualTo("succeeded");
      assertThat(event.actorId()).isEqualTo("user-sintetico");
      assertThat(event.correlationId()).isEqualTo("11111111-2222-3333-4444-555555555555");
    });
  }

  @Test
  void storeRejectionIsReportedWithoutEchoingTheOperationOutcome() throws Exception {
    storeStatus.set(422);

    String response = mvc.perform(post("/internal/clinical-cases/fhir-publication")
            .header("Authorization", "Bearer " + CORE_TOKEN).content(authorizedPublication()))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.status").value("rejected"))
        .andExpect(jsonPath("$.store_status").value(422))
        .andReturn().getResponse().getContentAsString();

    assertThat(response).doesNotContain("OperationOutcome");
    assertThat(audit).singleElement().satisfies(event -> assertThat(event.outcome()).isEqualTo("failed"));
  }

  @Test
  void publicationRequiresTheCurrentContractVersion() throws Exception {
    mvc.perform(post("/internal/clinical-cases/fhir-publication")
            .header("Authorization", "Bearer " + CORE_TOKEN)
            .content(authorizedPublication().replace("2026-12-09", "2026-08-03")))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.error").value("contract_version_mismatch"));
    assertThat(storeBody.get()).isNull();
    assertThat(audit).isEmpty();
  }

  private static String authorizedPublication() {
    return "{\"contract_version\": \"2026-12-09\", \"timeline\": " + TIMELINE + ", \"authorization\": {\"actor_id\": \"user-sintetico\","
        + " \"consent_reference\": \"Consent/c-1\", \"consent_scope\": \"fhir_publication\", \"purpose\": \"care\","
        + " \"rollback_reference\": \"rb-1\", \"user_action_confirmed\": true, \"institution_approved\": true}}";
  }
}
