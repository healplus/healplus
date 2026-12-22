package br.org.redisus.heal.gateway.consent;

import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import ca.uhn.fhir.context.FhirContext;
import java.time.Clock;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Consent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** Reads the patient's active Consent resources from the clinical store and evaluates them. */
@Service
public class ConsentService {

  private final InternalFhirClient store;
  private final FhirContext context;
  private final Clock clock;

  @Autowired
  public ConsentService(InternalFhirClient store, FhirContext context) {
    this(store, context, Clock.systemUTC());
  }

  ConsentService(InternalFhirClient store, FhirContext context, Clock clock) {
    this.store = store;
    this.context = context;
    this.clock = clock;
  }

  public Decision decide(String patientId, String clientId, Action action, String correlationId) {
    MultiValueMap<String, String> query = new LinkedMultiValueMap<>();
    query.add("patient", "Patient/" + patientId);
    query.add("status", "active");
    query.add("_count", "50");
    InternalFhirClient.Response response = store.get("Consent", query, correlationId);
    if (!response.ok()) {
      // Fail closed: an unreadable consent state is never treated as permission.
      throw FhirProblem.upstream();
    }
    Bundle bundle = context.newJsonParser().parseResource(Bundle.class, new String(response.body(), java.nio.charset.StandardCharsets.UTF_8));
    if (bundle.getLink("next") != null || (bundle.hasTotal() && bundle.getTotal() > bundle.getEntry().size())) {
      // A later page might contain an overriding denial.
      return Decision.DENY;
    }
    List<Consent> consents =
        bundle.getEntry().stream()
            .map(Bundle.BundleEntryComponent::getResource)
            .filter(Consent.class::isInstance)
            .map(Consent.class::cast)
            .toList();
    return ConsentEvaluator.evaluate(consents, clientId, action, clock.instant());
  }
}
