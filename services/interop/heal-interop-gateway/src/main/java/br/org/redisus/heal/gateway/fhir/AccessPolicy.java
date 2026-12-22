package br.org.redisus.heal.gateway.fhir;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.consent.ConsentService;
import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.takere.TakereSettings;
import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Service;
import org.springframework.util.MultiValueMap;

/**
 * Authorization decisions of the gateway: SMART scope, patient binding (launch context or care
 * relationship) and consent for third-party clients. Every decision fails closed.
 */
@Service
public class AccessPolicy {

  private static final Set<String> ANALYSIS_TYPES =
      Set.of("Task", "Media", "DiagnosticReport", "Observation", "Provenance");

  private final PatientCompartment compartment;
  private final CareRelationshipService careRelationships;
  private final ConsentService consents;
  private final TakereSettings takere;

  public AccessPolicy(
      PatientCompartment compartment, CareRelationshipService careRelationships, ConsentService consents,
      TakereSettings takere) {
    this.compartment = compartment;
    this.careRelationships = careRelationships;
    this.consents = consents;
    this.takere = takere;
  }

  /** Per-request memo so a page of results does not repeat the same lookups. */
  public static final class Decisions {
    private final Map<String, Boolean> byPatient = new HashMap<>();
  }

  public Context requireScope(SmartAccess access, String resourceType, Interaction interaction) {
    return access
        .grantFor(resourceType, interaction)
        .orElseThrow(() -> new AccessDeniedProblem("insufficient_scope", "O token não concede esta operação."));
  }

  /**
   * @param consentRequired false only where the operation itself records or creates the basis for
   *     consent (writing a Consent, registering a Patient)
   */
  public void authorizePatient(
      SmartAccess access,
      Context context,
      String patientId,
      Interaction interaction,
      boolean consentRequired,
      String correlationId,
      Decisions decisions) {
    String key = context + "|" + interaction + "|" + consentRequired + "|" + patientId;
    Boolean cached = decisions.byPatient.get(key);
    if (Boolean.TRUE.equals(cached)) {
      return;
    }
    switch (context) {
      case PATIENT -> {
        if (access.patientContext().filter(patientId::equals).isEmpty()) {
          throw new AccessDeniedProblem("patient_context", "O token está restrito a outro paciente.");
        }
      }
      case USER -> {
        String fhirUser =
            access.fhirUser()
                .orElseThrow(() -> new AccessDeniedProblem("fhir_user_missing", "O token não identifica o usuário."));
        boolean self = fhirUser.equals("Patient/" + patientId);
        if (!self && !careRelationships.hasRelationship(fhirUser, patientId, correlationId)) {
          throw new AccessDeniedProblem("no_care_relationship", "Não há vínculo assistencial registrado com este paciente.");
        }
      }
      case SYSTEM -> {
        // Institutional systems are bound by consent and by the minimization rules of the gateway.
      }
    }
    if (consentRequired && !access.firstParty()) {
      Decision decision = consents.decide(patientId, access.clientId(), action(interaction), correlationId);
      if (decision != Decision.PERMIT) {
        throw new AccessDeniedProblem(
            decision == Decision.DENY ? "consent_denied" : "consent_missing",
            "Não há consentimento ativo do paciente para este sistema e finalidade.");
      }
    }
    decisions.byPatient.put(key, Boolean.TRUE);
  }

  public Optional<Partner> analysisPartner(SmartAccess access) {
    return access.firstParty() ? Optional.empty() : takere.partner(access);
  }

  /** Scope the search before pagination. Recheck every full resource, even on continuation pages. */
  public void restrictAnalysisSearch(SmartAccess access, String type, MultiValueMap<String, String> query) {
    if (access.firstParty() || !ANALYSIS_TYPES.contains(type)) {
      return;
    }
    if (query.containsKey("_elements") || query.containsKey("_summary")) {
      throw FhirProblem.badRequest("incomplete_resources", "A busca requer recursos completos para validar o acesso.");
    }
    analysisPartner(access).ifPresent(partner -> query.set("_security",
        AnalysisScope.SYSTEM + "|" + AnalysisScope.code(partner.requester(), partner.owner())));
  }

  /** Consent to see a patient is not authorization to read another organization's analysis. */
  public void authorizeAnalysis(SmartAccess access, Resource resource) {
    if (access.firstParty()) {
      return;
    }
    Optional<Partner> partner = analysisPartner(access);
    boolean restricted = AnalysisScope.present(resource)
        || (partner.isPresent() && ANALYSIS_TYPES.contains(resource.fhirType()));
    if (restricted && partner.filter(p -> AnalysisScope.matches(resource, p.requester(), p.owner())).isEmpty()) {
      throw new AccessDeniedProblem("analysis_scope", "A análise não está disponível para este sistema.");
    }
  }

  /** Checks a resource returned by the store before it is shown to the caller. */
  public void authorizeResult(
      SmartAccess access, Context context, IBaseResource resource, Interaction interaction, String correlationId,
      Decisions decisions) {
    String type = resource.fhirType();
    if ("OperationOutcome".equals(type) || "Bundle".equals(type)) {
      return;
    }
    if (access.grantFor(type, Interaction.READ).isEmpty() && access.grantFor(type, Interaction.SEARCH).isEmpty()) {
      throw new AccessDeniedProblem("insufficient_scope", "O token não concede leitura deste tipo de recurso.");
    }
    boolean scoped = resource instanceof Resource result && AnalysisScope.present(result);
    if (resource instanceof Resource result) {
      authorizeAnalysis(access, result);
    }
    if (!scoped && !compartment.isPatientData(type)) {
      return;
    }
    var owners = compartment.owners(resource);
    if (owners.isEmpty()) {
      throw new AccessDeniedProblem("unbound_patient_data", "Registro clínico sem paciente identificável.");
    }
    for (String patientId : owners) {
      authorizePatient(access, context, patientId, interaction, true, correlationId, decisions);
    }
  }

  static Action action(Interaction interaction) {
    return switch (interaction) {
      case READ, SEARCH -> Action.ACCESS;
      case CREATE -> Action.COLLECT;
      case UPDATE, DELETE -> Action.CORRECT;
    };
  }
}
