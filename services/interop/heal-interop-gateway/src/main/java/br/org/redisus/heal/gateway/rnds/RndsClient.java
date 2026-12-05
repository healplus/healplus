package br.org.redisus.heal.gateway.rnds;

import br.org.redisus.heal.gateway.rnds.RndsException.Kind;
import ca.uhn.fhir.context.FhirContext;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Bundle;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Server-side RNDS connector (C-11), ported from the Python adapter. Only submits document
 * Bundles; a 401 triggers one token refresh, and any other ambiguity is surfaced for
 * reconciliation instead of being retried automatically.
 */
public class RndsClient {

  private static final Pattern PROFESSIONAL = Pattern.compile("^(?:[0-9]{11}|[0-9]{15})$");
  private static final Set<String> ISSUE_CODES =
      Set.of("business-rule", "code-invalid", "conflict", "deleted", "duplicate", "exception", "expired",
          "extension", "forbidden", "incomplete", "informational", "invalid", "invariant", "lock-error", "login",
          "multiple-matches", "no-store", "not-found", "not-supported", "processing", "required", "security",
          "structure", "suppressed", "throttled", "timeout", "too-costly", "too-long", "transient", "unknown",
          "value");

  public record Submission(String location) {}

  private final RndsSettings settings;
  private final RndsTokenProvider tokens;
  private final RndsTransport transport;
  private final FhirContext fhir;
  private final JsonMapper json = JsonMapper.builder().build();

  public RndsClient(RndsSettings settings, RndsTokenProvider tokens, RndsTransport transport, FhirContext fhir) {
    this.settings = settings;
    this.tokens = tokens;
    this.transport = transport;
    this.fhir = fhir;
  }

  /**
   * @param professionalIdentifier CPF (11 digits) or CNS (15 digits) of the responsible professional,
   *     sent as RNDS requires in {@code Authorization}
   */
  public Submission submitDocument(Bundle bundle, String professionalIdentifier) {
    String professional = professionalIdentifier == null ? "" : professionalIdentifier.trim();
    if (!PROFESSIONAL.matcher(professional).matches()) {
      throw new RndsException(Kind.BUNDLE_VALIDATION, "RNDS professional identifier must be a valid CNS or CPF shape");
    }
    RndsDocumentValidator.validate(bundle, settings);
    String body = fhir.newJsonParser().encodeResourceToString(bundle);
    RndsTransport.Response first = request(settings.bundleUrl(), body, professional, false);
    if (first.status() == 401) {
      // Rejected before the document was accepted: refreshing once is safe.
      tokens.invalidate();
    }
    RndsTransport.Response response =
        first.status() == 401 ? request(settings.bundleUrl(), body, professional, true) : first;
    if (response.status() != 201) {
      throw RndsException.rejected(response.status(), outcomeCodes(response.body()));
    }
    String location =
        response.header("Location").or(() -> response.header("Content-Location")).orElse("").trim();
    if (!validLocation(location, URI.create(settings.ehrBaseUrl()).getHost())) {
      throw new RndsException(Kind.UNKNOWN_SUBMISSION_STATE,
          "RNDS accepted the Bundle without a valid Location header; reconcile before retrying");
    }
    return new Submission(location);
  }

  private RndsTransport.Response request(URI uri, String body, String professional, boolean forceRefresh) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Accept", "application/fhir+json");
    headers.put("Content-Type", "application/fhir+json");
    headers.put("Authorization", professional);
    headers.put("X-Authorization-Server", "Bearer " + tokens.accessToken(forceRefresh));
    try {
      return transport.send("POST", uri, headers, body);
    } catch (IOException e) {
      throw new RndsException(Kind.UNKNOWN_SUBMISSION_STATE,
          "RNDS submission response was not received; reconcile before retrying");
    }
  }

  List<String> outcomeCodes(String body) {
    List<String> codes = new ArrayList<>();
    try {
      JsonNode payload = json.readTree(body == null ? "" : body);
      if (!"OperationOutcome".equals(payload.path("resourceType").asString(""))) {
        return codes;
      }
      int seen = 0;
      for (JsonNode issue : payload.path("issue")) {
        if (seen++ >= 20) {
          break;
        }
        String code = issue.path("code").asString("").trim();
        if (ISSUE_CODES.contains(code) && !codes.contains(code)) {
          codes.add(code);
        }
      }
    } catch (JacksonException e) {
      // Non-JSON error bodies are not echoed.
    }
    return codes;
  }

  static boolean validLocation(String location, String allowedHost) {
    if (location.isEmpty() || location.length() > 500) {
      return false;
    }
    URI uri;
    try {
      uri = URI.create(location);
    } catch (IllegalArgumentException e) {
      return false;
    }
    if (uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
      return false;
    }
    String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
    boolean hasId = !path.isEmpty() && !path.substring(path.lastIndexOf('/') + 1).isEmpty();
    if (uri.getScheme() != null || uri.getRawAuthority() != null) {
      return "https".equals(uri.getScheme()) && allowedHost.equalsIgnoreCase(uri.getHost()) && uri.getPort() == -1
          && hasId;
    }
    return location.startsWith("/") && hasId;
  }
}
