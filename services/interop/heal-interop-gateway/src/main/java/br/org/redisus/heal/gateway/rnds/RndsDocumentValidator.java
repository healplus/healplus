package br.org.redisus.heal.gateway.rnds;

import br.org.redisus.heal.gateway.rnds.RndsException.Kind;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Composition;
import org.hl7.fhir.r4.model.Resource;

/**
 * Minimum document shape accepted by the connector. It does not replace validation against the
 * national IG and terminology of the homologated version.
 */
public final class RndsDocumentValidator {

  private RndsDocumentValidator() {}

  public static void validate(Resource resource, RndsSettings settings) {
    if (!(resource instanceof Bundle bundle)) {
      throw invalid("RNDS submission requires a FHIR Bundle");
    }
    if (bundle.getType() != Bundle.BundleType.DOCUMENT) {
      throw invalid("RNDS submission requires Bundle.type=document");
    }
    if (!bundle.hasIdentifier()) {
      throw invalid("RNDS Bundle.identifier is required");
    }
    if (!settings.bundleIdentifierSystem().equals(bundle.getIdentifier().getSystem())) {
      throw invalid("RNDS Bundle.identifier.system does not match the accredited requester");
    }
    String value = bundle.getIdentifier().getValue();
    if (value == null || value.isBlank() || value.length() > 160) {
      throw invalid("RNDS Bundle.identifier.value must be a stable local identifier");
    }
    if (bundle.getEntry().isEmpty()) {
      throw invalid("RNDS document Bundle must contain entries");
    }
    if (!(bundle.getEntryFirstRep().getResource() instanceof Composition composition)) {
      throw invalid("RNDS document Bundle first entry must be a Composition");
    }
    if (composition.getStatus() != Composition.CompositionStatus.FINAL) {
      throw invalid("RNDS Composition.status must be final");
    }
    boolean approved =
        composition.getMeta().getProfile().stream()
            .anyMatch(profile -> settings.documentProfiles().contains(profile.getValue()));
    if (!approved) {
      throw invalid("RNDS Composition must declare an institution-approved document profile");
    }
  }

  private static RndsException invalid(String message) {
    return new RndsException(Kind.BUNDLE_VALIDATION, message);
  }
}
