package br.org.redisus.heal.gateway.rnds;

import br.org.redisus.heal.gateway.rnds.RndsException.Kind;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fetches and caches the RNDS access token obtained with the institutional client certificate. */
public class RndsTokenProvider {

  private static final Duration REFRESH_SKEW = Duration.ofSeconds(30);

  private final RndsSettings settings;
  private final RndsTransport transport;
  private final Clock clock;
  private final JsonMapper json = JsonMapper.builder().build();
  private final ReentrantLock lock = new ReentrantLock();
  private String token;
  private Instant expiresAt = Instant.MIN;

  public RndsTokenProvider(RndsSettings settings, RndsTransport transport, Clock clock) {
    this.settings = settings;
    this.transport = transport;
    this.clock = clock;
  }

  public String accessToken(boolean forceRefresh) {
    lock.lock();
    try {
      Instant now = clock.instant();
      if (!forceRefresh && token != null && now.plus(REFRESH_SKEW).isBefore(expiresAt)) {
        return token;
      }
      RndsTransport.Response response;
      try {
        response = transport.send("GET", settings.tokenUrl(), Map.of("Accept", "application/json"), null);
      } catch (IOException e) {
        throw auth("RNDS authentication request failed");
      }
      if (response.status() != 200) {
        throw auth("RNDS authentication was rejected with HTTP " + response.status());
      }
      JsonNode payload;
      try {
        payload = json.readTree(response.body());
      } catch (JacksonException e) {
        throw auth("RNDS authentication returned an invalid response");
      }
      String value = payload.path("access_token").asString("").trim();
      if (value.isEmpty()) {
        throw auth("RNDS authentication did not return an access token");
      }
      Duration lifetime = lifetime(payload.path("expires_in"));
      token = value;
      expiresAt = clock.instant().plus(lifetime);
      return token;
    } finally {
      lock.unlock();
    }
  }

  public void invalidate() {
    lock.lock();
    try {
      token = null;
      expiresAt = Instant.MIN;
    } finally {
      lock.unlock();
    }
  }

  /** The RNDS guide documents {@code expires_in} in milliseconds (1800000); seconds are also accepted. */
  static Duration lifetime(JsonNode value) {
    if (value == null || !value.isNumber()) {
      throw auth("RNDS authentication returned an invalid token expiration");
    }
    double seconds = value.asDouble();
    if (seconds > 86_400) {
      seconds /= 1000;
    }
    if (seconds < 30 || seconds > 86_400) {
      throw auth("RNDS authentication returned an invalid token expiration");
    }
    return Duration.ofMillis((long) (seconds * 1000));
  }

  private static RndsException auth(String message) {
    return new RndsException(Kind.AUTHENTICATION, message);
  }
}
