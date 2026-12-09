package br.org.redisus.heal.clinical.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import br.org.redisus.heal.clinical.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

  private final AtomicLong now = new AtomicLong(1_000_000);
  private final Clock clock = new Clock() {
    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(now.get());
    }
  };
  private final RateLimiter limiter = new RateLimiter(
      new ClinicalApiProperties.RateLimits(Duration.ofSeconds(60), Map.of("report", 2)), clock);
  private final ClinicalUser alice = new ClinicalUser("alice", Set.of(), "t1");
  private final ClinicalUser bob = new ClinicalUser("bob", Set.of(), "t2");

  @Test
  void blocksAfterTheConfiguredLimitPerUserAndBucket() {
    limiter.check("report", 10, alice);
    limiter.check("report", 10, alice);
    assertThatThrownBy(() -> limiter.check("report", 10, alice))
        .isInstanceOfSatisfying(ApiException.class, e -> org.assertj.core.api.Assertions.assertThat(e.status()).isEqualTo(429));
    assertThatCode(() -> limiter.check("report", 10, bob)).doesNotThrowAnyException();
    assertThatCode(() -> limiter.check("chat", 60, alice)).doesNotThrowAnyException();
  }

  @Test
  void windowSlides() {
    limiter.check("report", 10, alice);
    limiter.check("report", 10, alice);
    now.addAndGet(60_000);
    assertThatCode(() -> limiter.check("report", 10, alice)).doesNotThrowAnyException();
  }
}
