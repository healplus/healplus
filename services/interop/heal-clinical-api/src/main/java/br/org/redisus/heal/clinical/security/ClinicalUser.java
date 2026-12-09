package br.org.redisus.heal.clinical.security;

import java.util.Set;

/**
 * Authenticated caller. Roles come only from Supabase {@code app_metadata}, which only the server
 * can change; {@code token} is kept to call Supabase on the caller's behalf and is never logged.
 */
public record ClinicalUser(String uid, Set<String> roles, String token) {

  public static final Set<String> ADMIN_ROLES = Set.of("admin", "superadmin", "security-admin", "clinical-admin");
  public static final Set<String> CLINICAL_ROLES = Set.of(
      "admin", "superadmin", "security-admin", "clinical-admin", "clinician", "nurse", "doctor", "estomaterapeuta");

  public ClinicalUser {
    roles = Set.copyOf(roles);
  }

  public boolean canWriteClinicalData() {
    return roles.stream().anyMatch(CLINICAL_ROLES::contains);
  }

  /** First role for the audit trail, as the Python API recorded {@code role}. */
  public String auditRole() {
    return roles.stream().sorted().findFirst().orElse("unknown");
  }

  @Override
  public String toString() {
    return "ClinicalUser[uid=" + uid + ", roles=" + roles + "]";
  }
}
