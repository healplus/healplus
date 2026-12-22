package br.org.redisus.heal.gateway.security;

import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import java.util.List;
import java.util.Optional;

/**
 * Who is calling and what the token allows.
 *
 * @param subject token subject (user id or client id)
 * @param clientId OAuth client that obtained the token
 * @param actorType {@code human} or {@code system}, as in the audit contract
 * @param actorRole role recorded in the audit trail
 * @param patientContext SMART launch patient, required for patient-level scopes
 * @param fhirUser {@code Practitioner/<id>} or similar, required for user-level scopes
 * @param firstParty token issued to the Heal+ web application
 * @param issuer validated token issuer, part of the institutional identity
 */
public record SmartAccess(
    String subject,
    String clientId,
    String actorType,
    String actorRole,
    List<SmartScope> scopes,
    Optional<String> patientContext,
    Optional<String> fhirUser,
    boolean firstParty,
    String issuer) {

  /** Broadest context in which the interaction is granted: system, then user, then patient. */
  public Optional<Context> grantFor(String resourceType, Interaction interaction) {
    for (Context context : List.of(Context.SYSTEM, Context.USER, Context.PATIENT)) {
      for (SmartScope scope : scopes) {
        if (scope.context() == context && scope.grants(resourceType, interaction)) {
          return Optional.of(context);
        }
      }
    }
    return Optional.empty();
  }
}
