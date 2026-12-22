package br.org.redisus.heal.gateway.intake;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.audit.RequestAudit;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.consent.ConsentService;
import br.org.redisus.heal.gateway.fhir.AccessPolicy;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.GatewayRequests;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import br.org.redisus.heal.gateway.fhir.ResponseRewriter;
import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /fhir/Task/$submit-image-analysis}: same contract as the former FastAPI intake
 * ({@code docs/api/fhir-image-intake.md}), now backed by the clinical FHIR store and private object
 * storage. Returns 202 once the images, Media and Task are committed; analysis runs afterwards.
 */
@RestController
public class IntakeController {

  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9._-]{8,128}$");

  private final GatewayRequests requests;
  private final AccessPolicy policy;
  private final ConsentService consents;
  private final ImageIntakeService intake;
  private final InternalFhirClient store;
  private final ResponseRewriter rewriter;
  private final AuditTrail audit;
  private final GatewayProperties properties;

  public IntakeController(
      GatewayRequests requests,
      AccessPolicy policy,
      ConsentService consents,
      ImageIntakeService intake,
      InternalFhirClient store,
      ResponseRewriter rewriter,
      AuditTrail audit,
      GatewayProperties properties) {
    this.requests = requests;
    this.policy = policy;
    this.consents = consents;
    this.intake = intake;
    this.store = store;
    this.rewriter = rewriter;
    this.audit = audit;
    this.properties = properties;
  }

  @PostMapping("/fhir/Task/$submit-image-analysis")
  public ResponseEntity<String> submit(HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    RequestAudit trail = RequestAudit.begin(http, correlationId, "image_intake");
    trail.target("Task", "new");
    SmartAccess access = requests.access();
    trail.access(access);
    // Explicit per-submission confirmation, checked before the body is read.
    if (!"true".equals(http.getHeader("X-Patient-Consent"))) {
      throw FhirProblem.forbidden("consent_header_missing",
          "Confirme o consentimento do paciente para este envio (X-Patient-Consent: true).");
    }
    String key = http.getHeader("Idempotency-Key");
    if (key != null && !IDEMPOTENCY_KEY.matcher(key).matches()) {
      throw FhirProblem.badRequest("invalid_idempotency_key", "Idempotency-Key deve ter de 8 a 128 caracteres seguros.");
    }
    Context context = policy.requireScope(access, "Media", Interaction.CREATE);
    policy.requireScope(access, "Task", Interaction.CREATE);
    var partner = policy.analysisPartner(access);
    trail.meta("mode", context.name().toLowerCase(java.util.Locale.ROOT));

    GatewayRequests.requireFhirJson(http);
    byte[] body = GatewayRequests.readBody(http, properties.intake().maxRequestBytes());
    Resource payload = requests.parseStrict(body);
    IntakeBatch batch = new IntakeParser(properties.intake().maxImages()).parse(payload);
    trail.patient(batch.patientId());

    AccessPolicy.Decisions decisions = new AccessPolicy.Decisions();
    requirePatientExists(batch.patientId(), correlationId);
    policy.authorizePatient(access, context, batch.patientId(), Interaction.CREATE, true, correlationId, decisions);
    // A repeated submission can return a completed task and links to its clinical outputs.
    if (partner.isPresent()) {
      Context read = policy.requireScope(access, "Task", Interaction.READ);
      policy.authorizePatient(access, read, batch.patientId(), Interaction.READ, true, correlationId, decisions);
    }
    // Images always need a recorded consent, also for the first-party Heal+ application.
    Decision decision = consents.decide(batch.patientId(), access.clientId(), Action.COLLECT, correlationId);
    if (decision != Decision.PERMIT) {
      throw new AccessDeniedProblem(decision == Decision.DENY ? "consent_denied" : "consent_missing",
          "Não há consentimento ativo do paciente para coleta de imagens por este sistema.");
    }
    trail.meta("consent_scope", "image_collection");
    batch.encounterId().ifPresent(id -> requireEncounterOfPatient(id, batch.patientId(), correlationId));

    String requestHash = ImageIntakeService.sha256Hex(java.util.HexFormat.of().formatHex(body));
    String namespace = partner.map(p -> access.issuer() + "|" + p.requester() + "|" + p.owner() + "|").orElse("");
    String idempotency =
        ImageIntakeService.sha256Hex(namespace + access.clientId() + "|" + access.subject() + "|"
            + (key == null ? java.util.UUID.randomUUID().toString() : key));
    ImageIntakeService.Accepted accepted =
        (key == null ? java.util.Optional.<ImageIntakeService.Accepted>empty()
            : intake.replay(idempotency, requestHash, correlationId))
            .orElseGet(() -> intake.submit(batch, access.firstParty() ? HealFhir.ORIGIN_CLINICIAN
                : HealFhir.ORIGIN_EXTERNAL_EHR, idempotency, requestHash, correlationId, partner));

    trail.target("Task", accepted.taskId()).caseId(accepted.taskId())
        .meta("status", accepted.replayed() ? "replayed" : "queued")
        .meta("attempts", batch.images().size());
    InternalFhirClient.Response task = store.get("Task/" + accepted.taskId(), null, correlationId);
    if (!task.ok()) {
      throw FhirProblem.upstream();
    }
    IBaseResource stored = requests.parseStoreResponse(task.body());
    if (!(stored instanceof Task analysis)
        || !("Patient/" + batch.patientId()).equals(analysis.getFor().getReference())) {
      throw FhirProblem.upstream();
    }
    policy.authorizeAnalysis(access, analysis);
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.CONTENT_LOCATION,
        rewriter.publicUrl(store.base().toString().replaceAll("/$", "") + "/Task/" + accepted.taskId()));
    trail.finish(audit, "succeeded", 202);
    return requests.fhirResponse(202, stored, headers);
  }

  private void requirePatientExists(String patientId, String correlationId) {
    InternalFhirClient.Response response = store.get("Patient/" + patientId, null, correlationId);
    if (response.status() == 404 || response.status() == 410) {
      throw FhirProblem.notFound();
    }
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
  }

  private void requireEncounterOfPatient(String encounterId, String patientId, String correlationId) {
    InternalFhirClient.Response response = store.get("Encounter/" + encounterId, null, correlationId);
    if (!response.ok()) {
      throw FhirProblem.unprocessable("encounter_unknown", "Atendimento não encontrado no servidor clínico.");
    }
    IBaseResource resource = requests.parseStoreResponse(response.body());
    if (!(resource instanceof Encounter encounter)
        || !("Patient/" + patientId).equals(encounter.getSubject().getReference())) {
      throw FhirProblem.unprocessable("encounter_mismatch", "Atendimento pertence a outro paciente.");
    }
  }

}
