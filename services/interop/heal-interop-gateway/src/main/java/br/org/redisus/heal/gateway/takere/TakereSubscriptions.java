package br.org.redisus.heal.gateway.takere;

import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Only the current configured identity, filter and destination can use a registration. */
@Repository
public class TakereSubscriptions {

  record Registration(UUID id, boolean created) {}

  private final JdbcTemplate jdbc;

  public TakereSubscriptions(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  Registration register(Partner partner) {
    UUID candidate = UUID.randomUUID();
    UUID id = jdbc.queryForObject("""
        INSERT INTO takere_subscription (id, binding) VALUES (?, ?)
        ON CONFLICT (binding) WHERE revoked_at IS NULL
        DO UPDATE SET binding = EXCLUDED.binding
        RETURNING id
        """, UUID.class, candidate, binding(partner));
    return new Registration(id, candidate.equals(id));
  }

  public Optional<UUID> active(Partner partner) {
    return jdbc.queryForList(
        "SELECT id FROM takere_subscription WHERE binding = ? AND revoked_at IS NULL",
        UUID.class, binding(partner)).stream().findFirst();
  }

  /** Delayed events cannot wake newer subscriptions. Hold the row until the delivery transaction
   * finishes so cancellation cannot return successfully while an earlier dispatch is pending. */
  public Optional<UUID> active(Partner partner, Instant occurredAt) {
    return jdbc.queryForList(
        "SELECT id FROM takere_subscription WHERE binding = ? AND revoked_at IS NULL AND active_since <= ? FOR SHARE",
        UUID.class, binding(partner), Timestamp.from(occurredAt)).stream().findFirst();
  }

  boolean revoke(Partner partner, UUID id) {
    return jdbc.update("""
        UPDATE takere_subscription SET revoked_at = clock_timestamp()
        WHERE id = ? AND binding = ? AND revoked_at IS NULL
        """, id, binding(partner)) == 1;
  }

  private static String binding(Partner partner) {
    // A signing-key rotation alone preserves the subscription. A destination change requires a new POST.
    String scope = String.join("\0", partner.issuer(), partner.clientId(), partner.requester(), partner.owner(),
        partner.endpoint().toString());
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
