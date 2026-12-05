package br.org.redisus.heal.gateway.consent;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Consent.ConsentProvisionType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;

class ConsentEvaluatorTest {

  private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

  @Test
  void permitsMatchingClientAndAction() {
    Consent consent = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);

    assertThat(ConsentEvaluator.evaluate(List.of(consent), "partner-ehr", Action.ACCESS, NOW))
        .isEqualTo(Decision.PERMIT);
  }

  @Test
  void otherClientOrActionHasNoConsent() {
    Consent consent = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);

    assertThat(ConsentEvaluator.evaluate(List.of(consent), "other-app", Action.ACCESS, NOW))
        .isEqualTo(Decision.NO_CONSENT);
    assertThat(ConsentEvaluator.evaluate(List.of(consent), "partner-ehr", Action.DISCLOSE, NOW))
        .isEqualTo(Decision.NO_CONSENT);
  }

  @Test
  void denyWinsOverPermit() {
    Consent permit = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);
    Consent deny = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.DENY);

    assertThat(ConsentEvaluator.evaluate(List.of(permit, deny), "partner-ehr", Action.ACCESS, NOW))
        .isEqualTo(Decision.DENY);
  }

  @Test
  void nestedDenyOverridesParentPermit() {
    Consent consent = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);
    consent.getProvision().addProvision().setType(ConsentProvisionType.DENY);

    assertThat(ConsentEvaluator.evaluate(List.of(consent), "partner-ehr", Action.ACCESS, NOW))
        .isEqualTo(Decision.DENY);
  }

  @Test
  void inactiveOrExpiredConsentDoesNotApply() {
    Consent inactive = consent(Consent.ConsentState.INACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);
    Consent expired = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);
    expired.getProvision().setPeriod(new Period().setEnd(Date.from(NOW.minusSeconds(60))));

    assertThat(ConsentEvaluator.evaluate(List.of(inactive, expired), "partner-ehr", Action.ACCESS, NOW))
        .isEqualTo(Decision.NO_CONSENT);
  }

  @Test
  void consentOutsidePrivacyOrTreatmentScopeIsIgnored() {
    Consent research = consent(Consent.ConsentState.ACTIVE, "partner-ehr", "access", ConsentProvisionType.PERMIT);
    research.getScope().getCodingFirstRep().setCode("research");

    assertThat(ConsentEvaluator.evaluate(List.of(research), "partner-ehr", Action.ACCESS, NOW))
        .isEqualTo(Decision.NO_CONSENT);
  }

  static Consent consent(Consent.ConsentState status, String clientId, String action, ConsentProvisionType type) {
    Consent consent = new Consent();
    consent.setStatus(status);
    consent.setScope(new CodeableConcept(new Coding("http://terminology.hl7.org/CodeSystem/consentscope", "patient-privacy", null)));
    consent.getProvision().setType(type);
    consent.getProvision().addActor()
        .setRole(new CodeableConcept(new Coding("http://terminology.hl7.org/CodeSystem/v3-ParticipationType", "IRCP", null)))
        .setReference(new Reference().setIdentifier(
            new Identifier().setSystem(ConsentEvaluator.CLIENT_ID_SYSTEM).setValue(clientId)));
    consent.getProvision().addAction().addCoding()
        .setSystem("http://terminology.hl7.org/CodeSystem/consentaction").setCode(action);
    return consent;
  }
}
