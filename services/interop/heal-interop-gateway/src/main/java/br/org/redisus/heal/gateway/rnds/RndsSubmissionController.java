package br.org.redisus.heal.gateway.rnds;

import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.audit.RequestAudit;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.consent.ConsentService;
import br.org.redisus.heal.gateway.fhir.AccessPolicy;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.GatewayRequests;
import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Composition;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /fhir/Bundle/$rnds-submit}: a professional explicitly sends one document Bundle to
 * the RNDS. Requires a user-context token, a care relationship with the patient, a recorded
 * patient Consent permitting disclosure to the RNDS, and per-submission confirmation.
 */
@RestController
@ConditionalOnProperty(name = "heal.rnds.enabled", havingValue = "true")
public class RndsSubmissionController {

  /** Consent.provision.actor identifier value that represents the RNDS as recipient. */
  public static final String RNDS_RECIPIENT = "rnds";
  private static final Pattern PATIENT_REFERENCE = Pattern.compile("^Patient/([A-Za-z0-9\\-.]{1,64})$");

  private final GatewayRequests requests;
  private final AccessPolicy policy;
  private final ConsentService consents;
  private final RndsClient rnds;
  private final AuditTrail audit;
  private final GatewayProperties properties;

  public RndsSubmissionController(
      GatewayRequests requests,
      AccessPolicy policy,
      ConsentService consents,
      RndsClient rnds,
      AuditTrail audit,
      GatewayProperties properties) {
    this.requests = requests;
    this.policy = policy;
    this.consents = consents;
    this.rnds = rnds;
    this.audit = audit;
    this.properties = properties;
  }

  @PostMapping("/fhir/Bundle/$rnds-submit")
  public ResponseEntity<String> submit(HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    RequestAudit trail = RequestAudit.begin(http, correlationId, "rnds_submission");
    trail.target("Bundle", "new").meta("target_role", "rnds");
    SmartAccess access = requests.access();
    trail.access(access);
    if (!"true".equals(http.getHeader("X-Rnds-Submission-Confirmed"))) {
      throw FhirProblem.forbidden("confirmation_missing",
          "Confirme o envio deste documento à RNDS (X-Rnds-Submission-Confirmed: true).");
    }
    Context context = policy.requireScope(access, "Bundle", Interaction.CREATE);
    if (context != Context.USER) {
      throw new AccessDeniedProblem("professional_required", "O envio à RNDS exige um profissional autenticado.");
    }
    byte[] body = GatewayRequests.readBody(http, properties.access().maxResourceBytes());
    Resource resource = requests.parseStrict(body);
    String patientId = patientOf(resource);
    trail.patient(patientId);

    policy.authorizePatient(access, context, patientId, Interaction.READ, false, correlationId,
        new AccessPolicy.Decisions());
    Decision decision = consents.decide(patientId, RNDS_RECIPIENT, Action.DISCLOSE, correlationId);
    if (decision != Decision.PERMIT) {
      throw new AccessDeniedProblem(decision == Decision.DENY ? "consent_denied" : "consent_missing",
          "Não há consentimento ativo do paciente para compartilhamento com a RNDS.");
    }
    trail.meta("consent_scope", "rnds_disclosure");

    RndsClient.Submission submission;
    try {
      submission = rnds.submitDocument((Bundle) resource, http.getHeader("X-Professional-Identifier"));
    } catch (RndsException e) {
      trail.meta("reason_code", e.kind().name().toLowerCase(java.util.Locale.ROOT));
      if (e.statusCode() > 0) {
        trail.meta("http_status", e.statusCode());
      }
      throw problem(e);
    }
    trail.meta("status", "accepted").meta("http_status", 201);
    OperationOutcome outcome = new OperationOutcome();
    outcome.addIssue()
        .setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
        .setCode(IssueType.INFORMATIONAL)
        .setDiagnostics("Documento aceito pela RNDS.")
        .addLocation(submission.location());
    trail.finish(audit, "succeeded", 201);
    return requests.fhirResponse(201, outcome, null);
  }

  private static String patientOf(Resource resource) {
    if (resource instanceof Bundle bundle && bundle.hasEntry()
        && bundle.getEntryFirstRep().getResource() instanceof Composition composition) {
      var matcher = PATIENT_REFERENCE.matcher(composition.getSubject().getReference() == null ? ""
          : composition.getSubject().getReference());
      if (matcher.matches()) {
        return matcher.group(1);
      }
      throw FhirProblem.unprocessable("rnds_subject",
          "Composition.subject deve referenciar um Patient deste servidor (Patient/{id}).");
    }
    throw FhirProblem.unprocessable("rnds_document", "Envie um Bundle do tipo document iniciado por Composition.");
  }

  private static FhirProblem problem(RndsException e) {
    return switch (e.kind()) {
      case BUNDLE_VALIDATION -> FhirProblem.unprocessable("rnds_document_invalid", e.getMessage());
      case CONFIGURATION, UNSUPPORTED_OPERATION -> new FhirProblem(503, IssueType.NOTSUPPORTED, "rnds_unavailable",
          "A integração com a RNDS não está disponível nesta instalação.");
      case AUTHENTICATION -> new FhirProblem(502, IssueType.TRANSIENT, "rnds_authentication",
          "A RNDS recusou a autenticação institucional. Tente novamente mais tarde ou acione o suporte.");
      case SERVER_REJECTED -> new FhirProblem(502, IssueType.PROCESSING, "rnds_rejected",
          "A RNDS recusou o documento" + (e.outcomeCodes().isEmpty() ? "." : " (" + String.join(", ", e.outcomeCodes()) + ")."));
      case UNKNOWN_SUBMISSION_STATE -> new FhirProblem(502, IssueType.TRANSIENT, "rnds_unknown_state",
          "Não foi possível confirmar o recebimento pela RNDS. Verifique antes de reenviar para evitar duplicidade.");
    };
  }
}
