package br.org.redisus.heal.gateway.fhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.FhirTerser;
import java.util.LinkedHashSet;
import java.util.Set;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Task;
import org.springframework.stereotype.Component;

/** Resolves which patients a resource belongs to, using the R4 Patient compartment definition. */
@Component
public class PatientCompartment {

  private final FhirContext context;
  private final FhirTerser terser;

  public PatientCompartment(FhirContext context) {
    this.context = context;
    this.terser = context.newTerser();
  }

  /** True when the type has data in the Patient compartment (or is Patient itself). */
  public boolean isPatientData(String resourceType) {
    return "Patient".equals(resourceType) || "Task".equals(resourceType)
        || !context.getResourceDefinition(resourceType).getSearchParamsForCompartmentName("Patient").isEmpty();
  }

  /** Patient ids owning this resource; empty for non-patient data. */
  public Set<String> owners(IBaseResource resource) {
    Set<String> owners = new LinkedHashSet<>();
    if ("Patient".equals(resource.fhirType())) {
      if (resource.getIdElement().hasIdPart()) {
        owners.add(resource.getIdElement().getIdPart());
      }
      return owners;
    }
    // The R4 terser does not resolve the Task.for patient reference for this profile.
    if (resource instanceof Task task) {
      String subject = task.getFor().getReference();
      if (subject != null && subject.matches("Patient/[A-Za-z0-9.-]{1,64}")) {
        owners.add(task.getFor().getReferenceElement().getIdPart());
      }
      return owners;
    }
    if (!isPatientData(resource.fhirType())) {
      return owners;
    }
    for (IIdType owner : terser.getCompartmentOwnersForResource("Patient", resource, Set.<String>of())) {
      if ("Patient".equals(owner.getResourceType()) && owner.hasIdPart() && !owner.isAbsolute()) {
        owners.add(owner.getIdPart());
      }
    }
    return owners;
  }
}
