package br.org.redisus.heal.clinical;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.FhirTerser;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;

/**
 * Rules of the wound case contract that a profile cannot express: bundle identity, reference
 * integrity and the reviewed code and unit allowlists. Profile conformance (cardinalities and
 * fixed codes) is checked by the HAPI validator with the Heal+ IG on the gateway and on write.
 *
 * <p>Port of {@code validators/structure.py}; it needs no terminology server.
 */
public final class WoundBundleContract {

  public static final Set<String> APPROVED_LOINC = Set.of(
      ClinicalFhir.LOINC_WOUND_PANEL, ClinicalFhir.LOINC_WOUND_DEPTH, ClinicalFhir.LOINC_WOUND_AREA,
      ClinicalFhir.LOINC_PAIN);
  public static final Set<String> APPROVED_UCUM = Set.of("%", "1", "cm", "cm2", "cm3", "mm");

  private static final Map<String, List<String>> REQUIRED = Map.ofEntries(
      Map.entry("Patient", List.of("identifier")),
      Map.entry("Organization", List.of("identifier", "name")),
      Map.entry("Practitioner", List.of("identifier")),
      Map.entry("PractitionerRole", List.of("practitioner")),
      Map.entry("Encounter", List.of("status", "class", "subject")),
      Map.entry("Media", List.of("status", "content", "subject")),
      Map.entry("Provenance", List.of("target", "recorded", "agent")),
      Map.entry("Observation", List.of("status", "code", "subject")),
      Map.entry("Condition", List.of("clinicalStatus", "verificationStatus", "code", "subject")),
      Map.entry("DiagnosticReport", List.of("status", "code", "subject", "result")),
      Map.entry("CarePlan", List.of("status", "intent", "subject", "addresses")));

  private final FhirTerser terser;

  public WoundBundleContract(FhirContext context) {
    this.terser = context.newTerser();
  }

  /** @return violations; empty when the bundle meets the contract */
  public List<String> violations(Bundle bundle) {
    List<String> errors = new ArrayList<>();
    if (bundle.getType() != Bundle.BundleType.COLLECTION && bundle.getType() != Bundle.BundleType.TRANSACTION) {
      errors.add("Bundle.type must be collection or transaction");
    }
    if (!bundle.hasEntry()) {
      errors.add("Bundle.entry must not be empty");
      return errors;
    }
    boolean transaction = bundle.getType() == Bundle.BundleType.TRANSACTION;
    Set<String> identities = new HashSet<>();
    Set<String> fullUrls = new HashSet<>();
    List<Bundle.BundleEntryComponent> entries = bundle.getEntry();
    for (int index = 0; index < entries.size(); index++) {
      Bundle.BundleEntryComponent entry = entries.get(index);
      Resource resource = entry.getResource();
      String at = "Bundle.entry[" + index + "]";
      if (resource == null) {
        errors.add(at + ".resource is required");
        continue;
      }
      String identity = resource.fhirType() + "/" + resource.getIdElement().getIdPart();
      if (!resource.getIdElement().hasIdPart()) {
        errors.add(at + " resource id is required");
      } else if (!identities.add(identity)) {
        errors.add("duplicate resource identity: " + identity);
      }
      for (String field : REQUIRED.getOrDefault(resource.fhirType(), List.of())) {
        if (terser.getValues(resource, resource.fhirType() + "." + field).isEmpty()) {
          errors.add(resource.fhirType() + "." + field + " is required");
        }
      }
      String fullUrl = entry.getFullUrl();
      if (fullUrl == null || fullUrl.isBlank()) {
        errors.add(at + ".fullUrl is required");
      } else if (!fullUrls.add(fullUrl)) {
        errors.add("duplicate Bundle.entry.fullUrl: " + fullUrl);
      } else if (fullUrl.startsWith("urn:uuid:")) {
        if (!isUuid(fullUrl.substring("urn:uuid:".length()))) {
          errors.add(at + ".fullUrl must contain a valid UUID URN");
        }
      } else if (!isAbsolute(fullUrl)) {
        errors.add(at + ".fullUrl must be an absolute URL or UUID URN");
      } else if (!fullUrl.replaceAll("/+$", "").endsWith(identity)) {
        errors.add(at + ".fullUrl does not identify " + identity);
      }
      if (transaction) {
        if (!entry.hasRequest() || !entry.getRequest().hasMethod() || !entry.getRequest().hasUrl()) {
          errors.add(at + ".request.method/url is required for a transaction");
        } else if (!identity.equals(entry.getRequest().getUrl())) {
          errors.add(at + ".request.url must be " + identity);
        }
      } else if (entry.hasRequest()) {
        errors.add(at + ".request is allowed only for a transaction");
      }
    }

    for (int index = 0; index < entries.size(); index++) {
      Resource resource = entries.get(index).getResource();
      if (resource == null) {
        continue;
      }
      String at = "Bundle.entry[" + index + "]";
      for (Reference reference : terser.getAllPopulatedChildElementsOfType(resource, Reference.class)) {
        String value = reference.getReference();
        if (value == null || value.isBlank() || value.startsWith("#")) {
          continue;
        }
        boolean resolvable = value.startsWith("urn:") ? fullUrls.contains(value)
            : isAbsolute(value) || identities.contains(value);
        if (!resolvable) {
          errors.add("unresolvable reference in " + at + ": " + value);
        }
      }
      for (Coding coding : terser.getAllPopulatedChildElementsOfType(resource, Coding.class)) {
        if (ClinicalFhir.LOINC.equals(coding.getSystem()) && !APPROVED_LOINC.contains(coding.getCode())) {
          errors.add("unapproved LOINC code in wound contract " + ClinicalFhir.CONTRACT_VERSION + ": "
              + (coding.hasCode() ? coding.getCode() : "<empty>"));
        }
        if (coding.hasSystem() && coding.getSystem().startsWith(ClinicalFhir.CODE_SYSTEM + "/") && !coding.hasCode()) {
          errors.add("local Heal+ coding is missing code in " + at);
        }
      }
      for (Quantity quantity : terser.getAllPopulatedChildElementsOfType(resource, Quantity.class)) {
        if (ClinicalFhir.UCUM.equals(quantity.getSystem())) {
          if (!APPROVED_UCUM.contains(quantity.getCode())) {
            errors.add("unsupported UCUM code: " + (quantity.hasCode() ? quantity.getCode() : "<empty>"));
          }
          if (!quantity.hasUnit()) {
            errors.add("UCUM quantity " + quantity.getCode() + " must include unit");
          }
        } else if ((quantity.hasUnit() || quantity.hasCode()) && quantity.hasValue()) {
          errors.add("coded quantities must use the UCUM system");
        }
      }
    }
    return errors;
  }

  /** @throws MappingException listing the first violations */
  public void require(Bundle bundle) {
    List<String> errors = violations(bundle);
    if (!errors.isEmpty()) {
      throw new MappingException("contract_violation",
          "O Bundle não atende ao contrato de feridas: " + String.join("; ", errors.subList(0, Math.min(5, errors.size()))));
    }
  }

  private static boolean isAbsolute(String value) {
    try {
      URI uri = URI.create(value);
      return uri.getScheme() != null && uri.getHost() != null;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static boolean isUuid(String value) {
    try {
      return UUID.fromString(value).toString().equalsIgnoreCase(value);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
