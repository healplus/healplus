package br.org.redisus.heal.clinical.chat;

import br.org.redisus.heal.clinical.security.AuthenticationFilter;
import br.org.redisus.heal.clinical.security.ClinicalUser;
import br.org.redisus.heal.clinical.security.SecurityEvents;
import br.org.redisus.heal.clinical.security.SupabaseAuthenticator;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import br.org.redisus.heal.clinical.web.ApiException;
import br.org.redisus.heal.clinical.web.RequestIds;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Health check and global session revocation at logout. */
@RestController
public class SessionController {

  private static final Logger LOG = LoggerFactory.getLogger(SessionController.class);

  private final SupabaseAuthenticator authenticator;
  private final SecurityEvents events;

  public SessionController(SupabaseAuthenticator authenticator, SecurityEvents events) {
    this.authenticator = authenticator;
    this.events = events;
  }

  @GetMapping("/api/v1/health")
  public Map<String, Object> health() {
    return Map.of("status", "ok", "service", "heal-clinical-api");
  }

  @PostMapping("/api/v1/auth/logout")
  public ResponseEntity<Void> logout(HttpServletRequest request) {
    ClinicalUser user = AuthenticationFilter.current(request);
    try {
      authenticator.revokeSessions(user);
    } catch (SupabaseUnavailableException e) {
      LOG.warn("session invalidation failed request_id={}", RequestIds.current(request));
      throw new ApiException(503, "session invalidation failed");
    }
    events.record(user, "session_revoked", "succeeded", "user_logout", user.uid(), RequestIds.current(request));
    return ResponseEntity.noContent().build();
  }
}
