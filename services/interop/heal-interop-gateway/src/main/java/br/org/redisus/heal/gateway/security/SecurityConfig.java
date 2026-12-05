package br.org.redisus.heal.gateway.security;

import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.config.GatewayProperties.TrustedIssuer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Bearer-only resource server. Each trusted issuer gets its own decoder, created lazily from its
 * discovery document and pinned to the configured audience.
 */
@Configuration
public class SecurityConfig {

  @Bean
  SecurityFilterChain gatewaySecurity(HttpSecurity http, JwtIssuerAuthenticationManagerResolver resolver)
      throws Exception {
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(
                        "/fhir/metadata", "/fhir/.well-known/smart-configuration", "/actuator/health/**")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(oauth -> oauth.authenticationManagerResolver(resolver))
        .headers(headers -> headers.cacheControl(cache -> {}).contentTypeOptions(options -> {}));
    return http.build();
  }

  @Bean
  JwtIssuerAuthenticationManagerResolver issuerResolver(GatewayProperties properties) {
    List<TrustedIssuer> issuers = properties.issuers() == null ? List.of() : properties.issuers();
    Map<String, TrustedIssuer> byIssuer =
        issuers.stream().collect(Collectors.toUnmodifiableMap(TrustedIssuer::issuer, Function.identity()));
    Map<String, AuthenticationManager> managers = new ConcurrentHashMap<>();
    return new JwtIssuerAuthenticationManagerResolver(
        issuer -> {
          TrustedIssuer trusted = byIssuer.get(issuer);
          if (trusted == null) {
            return null;
          }
          return managers.computeIfAbsent(issuer, ignored -> manager(trusted));
        });
  }

  private static AuthenticationManager manager(TrustedIssuer trusted) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(trusted.issuer()).build();
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(trusted.issuer()),
            new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, audience -> audience != null && audience.contains(trusted.audience()))));
    return new JwtAuthenticationProvider(decoder)::authenticate;
  }
}
