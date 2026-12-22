package br.org.redisus.heal.gateway.security;

import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.config.GatewayProperties.TrustedIssuer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/** Turns a validated JWT into {@link SmartAccess}, according to the issuer kind. */
@Component
public class SmartAccessResolver {

  public static final String FIRST_PARTY_CLIENT = "heal-plus-web";

  private static final Pattern FHIR_USER =
      Pattern.compile("(?:^|/)(Practitioner|PractitionerRole|Patient|RelatedPerson)/([A-Za-z0-9\\-.]{1,64})$");
  private static final Pattern FHIR_ID = Pattern.compile("^[A-Za-z0-9\\-.]{1,64}$");

  private final GatewayProperties properties;

  public SmartAccessResolver(GatewayProperties properties) {
    this.properties = properties;
  }

  public SmartAccess resolve(Jwt jwt) {
    String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
    TrustedIssuer trusted =
        properties.issuers().stream()
            .filter(candidate -> candidate.issuer().equals(issuer))
            .findFirst()
            .orElseThrow(() -> new AccessDeniedProblem("untrusted_issuer", "Emissor do token não reconhecido."));
    return "first-party".equals(trusted.kind()) ? firstParty(jwt, trusted) : smart(jwt, issuer);
  }

  private SmartAccess smart(Jwt jwt, String issuer) {
    List<SmartScope> scopes = SmartScope.parse(scopeClaim(jwt));
    String clientId = Optional.ofNullable(jwt.getClaimAsString("client_id"))
        .or(() -> Optional.ofNullable(jwt.getClaimAsString("azp")))
        .orElse(jwt.getSubject());
    Optional<String> fhirUser = normalizeFhirUser(jwt.getClaimAsString("fhirUser"));
    Optional<String> patient = Optional.ofNullable(jwt.getClaimAsString("patient")).filter(id -> FHIR_ID.matcher(id).matches());
    boolean system = fhirUser.isEmpty() && scopes.stream().allMatch(scope -> scope.context() == SmartScope.Context.SYSTEM);
    return new SmartAccess(
        jwt.getSubject(),
        clientId,
        system ? "system" : "human",
        system ? "system-client" : "smart-app",
        scopes,
        patient,
        fhirUser,
        false,
        issuer);
  }

  private SmartAccess firstParty(Jwt jwt, TrustedIssuer trusted) {
    String role = claimPath(jwt.getClaims(), trusted.roleClaim());
    List<SmartScope> scopes = new ArrayList<>();
    if (role != null && trusted.clinicalRoles().contains(role)) {
      for (String type : properties.access().readableTypes()) {
        scopes.addAll(SmartScope.parse(List.of("user/" + type + ".rs")));
      }
      for (String type : properties.access().writableTypes()) {
        scopes.addAll(SmartScope.parse(List.of("user/" + type + ".cu")));
      }
      // Images and analysis tasks are created only through the intake operation.
      scopes.addAll(SmartScope.parse(List.of("user/Media.c", "user/Task.c")));
    }
    String subject = jwt.getSubject();
    Optional<String> fhirUser =
        subject != null && FHIR_ID.matcher(subject).matches()
            ? Optional.of("Practitioner/" + subject)
            : Optional.empty();
    return new SmartAccess(
        subject,
        FIRST_PARTY_CLIENT,
        "human",
        role == null ? "unknown" : role,
        List.copyOf(scopes),
        Optional.empty(),
        fhirUser,
        true,
        trusted.issuer());
  }

  private static Collection<String> scopeClaim(Jwt jwt) {
    Object scope = jwt.getClaims().get("scope");
    if (scope instanceof String value) {
      return Arrays.asList(value.split("\\s+"));
    }
    if (scope instanceof Collection<?> values) {
      return values.stream().map(String::valueOf).toList();
    }
    List<String> scp = jwt.getClaimAsStringList("scp");
    return scp == null ? List.of() : scp;
  }

  static Optional<String> normalizeFhirUser(String claim) {
    if (claim == null) {
      return Optional.empty();
    }
    Matcher matcher = FHIR_USER.matcher(claim.trim());
    return matcher.find() ? Optional.of(matcher.group(1) + "/" + matcher.group(2)) : Optional.empty();
  }

  private static String claimPath(Map<String, Object> claims, String path) {
    Object current = claims;
    for (String segment : path.split("\\.")) {
      if (!(current instanceof Map<?, ?> map)) {
        return null;
      }
      current = map.get(segment);
    }
    return current instanceof String value ? value : null;
  }
}
