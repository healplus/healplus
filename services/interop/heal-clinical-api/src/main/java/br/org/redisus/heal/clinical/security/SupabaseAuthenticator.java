package br.org.redisus.heal.clinical.security;

import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Verifies a Supabase access token on every request: {@code GET /auth/v1/user} must accept it and
 * {@code current_session_is_active} must confirm the session was not revoked. Same contract as
 * {@code SupabaseAuth.verify_id_token} in Python.
 */
public class SupabaseAuthenticator {

  private static final String[] ROLE_LISTS = {"roles", "redisus_roles"};
  private static final String[] ROLE_VALUES = {"role", "redisus_role"};

  private final SupabaseClient supabase;

  public SupabaseAuthenticator(SupabaseClient supabase) {
    this.supabase = supabase;
  }

  public boolean available() {
    return supabase.configured();
  }

  /** @throws SupabaseUnavailableException when the token or the session is not valid */
  public ClinicalUser authenticate(String token) {
    JsonNode user = supabase.user(token);
    String uid = user == null ? null : text(user.get("id"));
    if (uid == null || uid.isBlank()) {
      throw new SupabaseUnavailableException("Invalid authentication token");
    }
    JsonNode active = supabase.rpc(token, "current_session_is_active", Map.of());
    if (active == null || !active.isBoolean() || !active.booleanValue()) {
      throw new SupabaseUnavailableException("Inactive authentication session");
    }
    return new ClinicalUser(uid, roles(user.get("app_metadata")), token);
  }

  /** Ends every session of the caller; the token must still belong to {@code uid}. */
  public void revokeSessions(ClinicalUser caller) {
    JsonNode user = supabase.user(caller.token());
    if (user == null || !caller.uid().equals(text(user.get("id")))) {
      throw new SupabaseUnavailableException("Session owner mismatch");
    }
    supabase.logoutEverywhere(caller.token());
  }

  static Set<String> roles(JsonNode metadata) {
    Set<String> roles = new HashSet<>();
    if (metadata == null || !metadata.isObject()) {
      return roles;
    }
    for (String key : ROLE_LISTS) {
      JsonNode value = metadata.get(key);
      if (value != null && value.isArray()) {
        value.forEach(item -> add(roles, text(item)));
      } else if (value != null && value.isString()) {
        for (String part : value.asString().split(",")) {
          add(roles, part);
        }
      }
    }
    for (String key : ROLE_VALUES) {
      add(roles, text(metadata.get(key)));
    }
    return roles;
  }

  private static void add(Set<String> roles, String value) {
    if (value != null && !value.isBlank()) {
      roles.add(value.strip().toLowerCase(Locale.ROOT));
    }
  }

  private static String text(JsonNode node) {
    return node == null || node.isNull() || node.isContainer() ? null : node.asString();
  }
}
