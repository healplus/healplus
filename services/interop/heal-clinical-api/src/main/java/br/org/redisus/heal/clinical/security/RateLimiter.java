package br.org.redisus.heal.clinical.security;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import br.org.redisus.heal.clinical.web.ApiException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding window per bucket and per user, kept in memory as in the Flask API. With several
 * replicas each one counts on its own; the gateway must apply its own quotas as well.
 */
public class RateLimiter {

  private record Key(String bucket, String actor) {}

  private final ClinicalApiProperties.RateLimits limits;
  private final Clock clock;
  private final ConcurrentHashMap<Key, Deque<Long>> state = new ConcurrentHashMap<>();

  public RateLimiter(ClinicalApiProperties.RateLimits limits, Clock clock) {
    this.limits = limits;
    this.clock = clock;
  }

  /** @throws ApiException 429 once the caller used every slot of the current window */
  public void check(String bucket, int defaultLimit, ClinicalUser user) {
    int limit = limits.limit(bucket, defaultLimit);
    long window = limits.window().toMillis();
    long now = clock.millis();
    Deque<Long> stamps = state.computeIfAbsent(new Key(bucket, user.uid()), key -> new ArrayDeque<>());
    synchronized (stamps) {
      while (!stamps.isEmpty() && now - stamps.peekFirst() >= window) {
        stamps.pollFirst();
      }
      if (stamps.size() >= limit) {
        throw new ApiException(429, "rate limit exceeded for " + bucket);
      }
      stamps.addLast(now);
    }
  }

  public long windowSeconds() {
    return limits.window().toSeconds();
  }
}
