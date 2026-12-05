package br.org.redisus.heal.gateway.smart;

import br.org.redisus.heal.gateway.config.GatewayProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SMART App Launch discovery (STU 2.2). The authorization server is external (institutional IdP);
 * this document tells apps where it is and what the gateway enforces.
 */
@RestController
public class SmartConfigurationController {

  static final List<String> CAPABILITIES =
      List.of(
          "launch-ehr",
          "launch-standalone",
          "client-public",
          "client-confidential-symmetric",
          "client-confidential-asymmetric",
          "context-ehr-patient",
          "context-standalone-patient",
          "sso-openid-connect",
          "permission-patient",
          "permission-user",
          "permission-v1",
          "permission-v2");

  private final GatewayProperties properties;

  public SmartConfigurationController(GatewayProperties properties) {
    this.properties = properties;
  }

  @GetMapping(value = "/fhir/.well-known/smart-configuration", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Map<String, Object>> configuration() {
    var smart = properties.smart();
    if (smart.issuer() == null || smart.authorizationEndpoint() == null || smart.tokenEndpoint() == null) {
      // SMART App Launch is not offered until the institutional authorization server is configured.
      return ResponseEntity.notFound().build();
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("issuer", smart.issuer().toString());
    if (smart.jwksUri() != null) {
      body.put("jwks_uri", smart.jwksUri().toString());
    }
    body.put("authorization_endpoint", smart.authorizationEndpoint().toString());
    body.put("token_endpoint", smart.tokenEndpoint().toString());
    body.put("grant_types_supported", List.of("authorization_code", "client_credentials"));
    body.put("token_endpoint_auth_methods_supported", List.of("private_key_jwt", "client_secret_basic"));
    body.put("token_endpoint_auth_signing_alg_values_supported", List.of("RS384", "ES384"));
    body.put("scopes_supported",
        List.of("openid", "fhirUser", "launch", "launch/patient", "offline_access",
            "patient/*.rs", "user/*.rs", "system/*.rs", "patient/*.read", "user/*.read", "system/*.read"));
    body.put("response_types_supported", List.of("code"));
    body.put("code_challenge_methods_supported", List.of("S256"));
    body.put("capabilities", CAPABILITIES);
    if (smart.revocationEndpoint() != null) {
      body.put("revocation_endpoint", smart.revocationEndpoint().toString());
    }
    if (smart.introspectionEndpoint() != null) {
      body.put("introspection_endpoint", smart.introspectionEndpoint().toString());
    }
    if (smart.managementEndpoint() != null) {
      body.put("management_endpoint", smart.managementEndpoint().toString());
    }
    return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1))).body(body);
  }
}
