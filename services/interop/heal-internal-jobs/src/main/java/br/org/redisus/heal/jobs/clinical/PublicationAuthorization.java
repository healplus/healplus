package br.org.redisus.heal.jobs.clinical;

import br.org.redisus.heal.clinical.MappingException;
import br.org.redisus.heal.clinical.Payload;
import java.util.ArrayList;
import java.util.List;

/**
 * Explicit, per-publication authorization from the clinical core. Port of
 * {@code FHIRPublicationAuthorization}: the destination is no longer caller-supplied because the
 * only target is the internal clinical FHIR store configured for this service.
 */
public record PublicationAuthorization(
    String actorId,
    String consentReference,
    String consentScope,
    String purpose,
    String rollbackReference,
    boolean userActionConfirmed,
    boolean institutionApproved) {

  public static final String REQUIRED_SCOPE = "fhir_publication";

  public static PublicationAuthorization from(Payload payload) {
    return new PublicationAuthorization(
        payload.text("actor_id"),
        payload.text("consent_reference"),
        payload.text("consent_scope"),
        payload.text("purpose"),
        payload.text("rollback_reference"),
        Boolean.TRUE.equals(payload.get("user_action_confirmed")),
        Boolean.TRUE.equals(payload.get("institution_approved")));
  }

  /** @throws MappingException naming what is missing, never the values */
  public void validate() {
    List<String> missing = new ArrayList<>();
    if (actorId == null) {
      missing.add("actor_id");
    }
    if (consentReference == null) {
      missing.add("consent_reference");
    }
    if (consentScope == null) {
      missing.add("consent_scope");
    }
    if (purpose == null) {
      missing.add("purpose");
    }
    if (rollbackReference == null) {
      missing.add("rollback_reference");
    }
    if (!missing.isEmpty()) {
      throw new MappingException("authorization_incomplete",
          "Autorização de publicação incompleta: " + String.join(", ", missing) + ".");
    }
    if (!userActionConfirmed) {
      throw new MappingException("user_action_required", "A publicação exige confirmação explícita do profissional.");
    }
    if (!institutionApproved) {
      throw new MappingException("institution_approval_required", "A publicação exige aprovação institucional.");
    }
    if (!REQUIRED_SCOPE.equals(consentScope)) {
      throw new MappingException("consent_scope_mismatch", "O consentimento informado não autoriza publicação FHIR.");
    }
    if (actorId.length() > 128 || consentReference.length() > 256 || purpose.length() > 120
        || rollbackReference.length() > 256) {
      throw new MappingException("authorization_too_long", "Identificadores da autorização excedem o limite.");
    }
  }
}
