package br.org.redisus.heal.clinical.security;

import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import br.org.redisus.heal.clinical.web.ApiException;
import br.org.redisus.heal.clinical.web.Problems;
import br.org.redisus.heal.clinical.web.RequestIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Every {@code /api/} request except the health check needs a valid Supabase session. There is no
 * development bypass: without Supabase configuration the API answers 503 (fail closed).
 */
public class AuthenticationFilter extends OncePerRequestFilter {

  private static final String ATTRIBUTE = ClinicalUser.class.getName();
  private static final Set<String> PUBLIC_PATHS = Set.of("/api/v1/health");

  private final SupabaseAuthenticator authenticator;
  private final SecurityEvents events;

  public AuthenticationFilter(SupabaseAuthenticator authenticator, SecurityEvents events) {
    this.authenticator = authenticator;
    this.events = events;
  }

  public static ClinicalUser current(HttpServletRequest request) {
    return (ClinicalUser) request.getAttribute(ATTRIBUTE);
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = request.getRequestURI();
    return "OPTIONS".equals(request.getMethod()) || !path.startsWith("/api/") || PUBLIC_PATHS.contains(path);
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!authenticator.available()) {
      Problems.write(request, response, new ApiException(503, "authentication backend unavailable"));
      return;
    }
    String header = request.getHeader("Authorization");
    String value = header == null ? "" : header.strip();
    if (!value.startsWith("Bearer ")) {
      deny(request, response, "missing bearer token");
      return;
    }
    String token = value.substring("Bearer ".length()).strip();
    if (token.isEmpty()) {
      deny(request, response, "empty bearer token");
      return;
    }
    ClinicalUser user;
    try {
      user = authenticator.authenticate(token);
    } catch (SupabaseUnavailableException e) {
      deny(request, response, "invalid authentication token");
      return;
    }
    request.setAttribute(ATTRIBUTE, user);
    chain.doFilter(request, response);
  }

  private void deny(HttpServletRequest request, HttpServletResponse response, String detail) throws IOException {
    events.record(null, "authorization_denied", "denied", "unauthorized", request.getRequestURI(),
        RequestIds.current(request));
    Problems.write(request, response, new ApiException(401, detail));
  }
}
