package br.org.redisus.heal.gateway.rnds;

import br.org.redisus.heal.gateway.rnds.RndsException.Kind;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validated RNDS settings, ported from {@code src/interoperability/fhir_r4/adapters/rnds/config.py}.
 * Hosts are fixed by environment and cannot be redirected by configuration.
 */
public record RndsSettings(
    Environment environment,
    String requesterIdentifier,
    Path certificatePemPath,
    Path privateKeyPemPath,
    List<String> documentProfiles,
    String state,
    boolean productionApproved,
    Path caBundlePath,
    Duration timeout) {

  public enum Environment {
    HOMOLOGATION,
    PRODUCTION
  }

  private static final Pattern REQUESTER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$");
  private static final Set<String> STATES =
      Set.of("AC", "AL", "AP", "AM", "BA", "CE", "DF", "ES", "GO", "MA", "MT", "MS", "MG", "PA", "PB", "PR",
          "PE", "PI", "RJ", "RN", "RS", "RO", "RR", "SC", "SP", "SE", "TO");

  public RndsSettings {
    if (environment == null) {
      throw config("RNDS environment must be homologation or production");
    }
    requesterIdentifier = requesterIdentifier == null ? "" : requesterIdentifier.trim();
    if (!REQUESTER.matcher(requesterIdentifier).matches()) {
      throw config("RNDS requester identifier has an invalid format");
    }
    certificatePemPath = secretFile(certificatePemPath, "RNDS certificate");
    privateKeyPemPath = secretFile(privateKeyPemPath, "RNDS private key");
    if (certificatePemPath.equals(privateKeyPemPath)) {
      throw config("RNDS certificate and private key must use separate PEM files");
    }
    if (caBundlePath != null) {
      caBundlePath = secretFile(caBundlePath, "RNDS CA bundle");
    }
    LinkedHashSet<String> profiles = new LinkedHashSet<>();
    for (String profile : documentProfiles == null ? List.<String>of() : documentProfiles) {
      String trimmed = profile == null ? "" : profile.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      URI uri;
      try {
        uri = URI.create(trimmed);
      } catch (IllegalArgumentException e) {
        throw config("RNDS document profile must be an absolute canonical URL");
      }
      if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
          || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
        throw config("RNDS document profile must be an absolute canonical URL");
      }
      profiles.add(trimmed);
    }
    if (profiles.isEmpty()) {
      throw config("At least one institution-approved RNDS document profile is required");
    }
    documentProfiles = List.copyOf(profiles);
    if (timeout == null) {
      timeout = Duration.ofSeconds(30);
    }
    if (timeout.compareTo(Duration.ofSeconds(1)) < 0 || timeout.compareTo(Duration.ofSeconds(60)) > 0) {
      throw config("RNDS timeout must be between 1 and 60 seconds");
    }
    state = state == null || state.isBlank() ? null : state.trim().toUpperCase(Locale.ROOT);
    if (environment == Environment.HOMOLOGATION) {
      if (state != null) {
        throw config("RNDS homologation uses the national EHR endpoint and does not accept a state");
      }
      if (productionApproved) {
        throw config("Production approval must not be enabled in RNDS homologation");
      }
    } else {
      if (!productionApproved) {
        throw config("RNDS production requires explicit institutional approval");
      }
      if (state == null || !STATES.contains(state)) {
        throw config("RNDS production requires a valid Brazilian state");
      }
    }
  }

  public String authBaseUrl() {
    return environment == Environment.PRODUCTION ? "https://ehr-auth.saude.gov.br" : "https://ehr-auth-hmg.saude.gov.br";
  }

  public String ehrBaseUrl() {
    return environment == Environment.PRODUCTION
        ? "https://" + state.toLowerCase(Locale.ROOT) + "-ehr-services.saude.gov.br"
        : "https://ehr-services.hmg.saude.gov.br";
  }

  public URI tokenUrl() {
    return URI.create(authBaseUrl() + "/api/token");
  }

  public String fhirBaseUrl() {
    return ehrBaseUrl() + "/api/fhir/r4";
  }

  public URI bundleUrl() {
    return URI.create(fhirBaseUrl() + "/Bundle");
  }

  public String bundleIdentifierSystem() {
    return "http://www.saude.gov.br/fhir/r4/NamingSystem/BRRNDS-" + requesterIdentifier;
  }

  private static Path secretFile(Path path, String name) {
    if (path == null || !path.isAbsolute()) {
      throw config(name + " path must be absolute");
    }
    Path normalized = path.normalize();
    if (!Files.isRegularFile(normalized)) {
      throw config(name + " file was not found");
    }
    return normalized;
  }

  private static RndsException config(String message) {
    return new RndsException(Kind.CONFIGURATION, message);
  }
}
