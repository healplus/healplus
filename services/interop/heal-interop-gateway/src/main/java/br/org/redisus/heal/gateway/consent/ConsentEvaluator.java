package br.org.redisus.heal.gateway.consent;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Consent.ConsentProvisionType;
import org.hl7.fhir.r4.model.Consent.ProvisionComponent;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;

/**
 * Evaluates R4 Consent resources for one patient, client and action.
 *
 * <p>Rules: only active consents whose scope is {@code patient-privacy} or {@code treatment} and
 * whose period covers now apply. A provision applies when its actors (if any) include the client
 * and its actions (if any) include the requested action. Deny wins over permit, nested provisions
 * override their parent, and the absence of an applicable permit is a denial.
 */
public final class ConsentEvaluator {

  public static final String CLIENT_ID_SYSTEM = "https://heal.redisus.org.br/fhir/NamingSystem/oauth-client";
  static final String SCOPE_SYSTEM = "http://terminology.hl7.org/CodeSystem/consentscope";
  static final String ACTION_SYSTEM = "http://terminology.hl7.org/CodeSystem/consentaction";

  public enum Action {
    ACCESS("access"),
    COLLECT("collect"),
    CORRECT("correct"),
    /** Sending data to another organization, such as the national RNDS. */
    DISCLOSE("disclose");

    private final String code;

    Action(String code) {
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  public enum Decision {
    PERMIT,
    DENY,
    NO_CONSENT
  }

  private ConsentEvaluator() {}

  public static Decision evaluate(List<Consent> consents, String clientId, Action action, Instant now) {
    boolean permitted = false;
    for (Consent consent : consents) {
      if (!applies(consent, now)) {
        continue;
      }
      ConsentProvisionType outcome = evaluate(consent.getProvision(), null, clientId, action, now);
      if (outcome == ConsentProvisionType.DENY) {
        return Decision.DENY;
      }
      permitted |= outcome == ConsentProvisionType.PERMIT;
    }
    return permitted ? Decision.PERMIT : Decision.NO_CONSENT;
  }

  private static boolean applies(Consent consent, Instant now) {
    if (consent.getStatus() != Consent.ConsentState.ACTIVE || !consent.hasProvision()) {
      return false;
    }
    boolean scoped =
        consent.getScope().getCoding().stream()
            .anyMatch(c -> SCOPE_SYSTEM.equals(c.getSystem())
                && ("patient-privacy".equals(c.getCode()) || "treatment".equals(c.getCode())));
    return scoped && covers(consent.getProvision().getPeriod(), now);
  }

  /** Returns the effective decision of this provision subtree, or null when it does not apply. */
  private static ConsentProvisionType evaluate(
      ProvisionComponent provision, ConsentProvisionType inherited, String clientId, Action action, Instant now) {
    ConsentProvisionType type = provision.hasType() ? provision.getType() : inherited;
    if (!covers(provision.getPeriod(), now) || !actorMatches(provision, clientId) || !actionMatches(provision, action)) {
      return null;
    }
    ConsentProvisionType result = type;
    for (ProvisionComponent nested : provision.getProvision()) {
      ConsentProvisionType nestedResult = evaluate(nested, type, clientId, action, now);
      if (nestedResult == ConsentProvisionType.DENY) {
        return ConsentProvisionType.DENY;
      }
      if (nestedResult != null) {
        result = nestedResult;
      }
    }
    return result;
  }

  private static boolean covers(Period period, Instant now) {
    if (period == null || period.isEmpty()) {
      return true;
    }
    Date instant = Date.from(now);
    return (!period.hasStart() || !period.getStart().after(instant))
        && (!period.hasEnd() || !period.getEnd().before(instant));
  }

  private static boolean actorMatches(ProvisionComponent provision, String clientId) {
    if (!provision.hasActor()) {
      return true;
    }
    return provision.getActor().stream()
        .map(actor -> actor.getReference())
        .anyMatch(reference -> identifies(reference, clientId));
  }

  private static boolean identifies(Reference reference, String clientId) {
    return reference != null
        && reference.hasIdentifier()
        && CLIENT_ID_SYSTEM.equals(reference.getIdentifier().getSystem())
        && clientId != null
        && clientId.equals(reference.getIdentifier().getValue());
  }

  private static boolean actionMatches(ProvisionComponent provision, Action action) {
    if (!provision.hasAction()) {
      return true;
    }
    for (CodeableConcept concept : provision.getAction()) {
      for (Coding coding : concept.getCoding()) {
        if (ACTION_SYSTEM.equals(coding.getSystem()) && action.code().equals(coding.getCode())) {
          return true;
        }
      }
    }
    return false;
  }
}
