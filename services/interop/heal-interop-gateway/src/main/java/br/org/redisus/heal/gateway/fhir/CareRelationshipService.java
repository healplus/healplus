package br.org.redisus.heal.gateway.fhir;

import ca.uhn.fhir.context.FhirContext;
import java.nio.charset.StandardCharsets;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * User-level access requires a recorded care relationship: the professional is a participant of an
 * active CareTeam of the patient, or is listed in Patient.generalPractitioner.
 */
@Service
public class CareRelationshipService {

  private final InternalFhirClient store;
  private final FhirContext context;

  public CareRelationshipService(InternalFhirClient store, FhirContext context) {
    this.store = store;
    this.context = context;
  }

  public boolean hasRelationship(String fhirUser, String patientId, String correlationId) {
    MultiValueMap<String, String> careTeam = new LinkedMultiValueMap<>();
    careTeam.add("patient", "Patient/" + patientId);
    careTeam.add("participant", fhirUser);
    careTeam.add("status", "active");
    careTeam.add("_summary", "count");
    if (count("CareTeam", careTeam, correlationId) > 0) {
      return true;
    }
    if (!fhirUser.startsWith("Practitioner/") && !fhirUser.startsWith("PractitionerRole/")) {
      return false;
    }
    MultiValueMap<String, String> patient = new LinkedMultiValueMap<>();
    patient.add("_id", patientId);
    patient.add("general-practitioner", fhirUser);
    patient.add("_summary", "count");
    return count("Patient", patient, correlationId) > 0;
  }

  private int count(String type, MultiValueMap<String, String> query, String correlationId) {
    InternalFhirClient.Response response = store.get(type, query, correlationId);
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
    Bundle bundle = context.newJsonParser().parseResource(Bundle.class, new String(response.body(), StandardCharsets.UTF_8));
    return bundle.getTotal();
  }
}
