package br.org.redisus.heal.jobs.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.jobs.config.JobsProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the relay against the real outbox schema shipped with the FHIR server extensions. */
@Testcontainers(disabledWithoutDocker = true)
class OutboxRelayTest {

  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine3.24");

  private static JdbcTemplate jdbc;
  private static TransactionTemplate transactions;

  private final List<String[]> published = new ArrayList<>();
  private boolean failing;

  @BeforeAll
  static void schema() throws Exception {
    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = new JdbcTemplate(dataSource);
    transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    jdbc.execute(Files.readString(
        Path.of("../heal-fhir-server-extensions/src/main/resources/db/heal/V1__heal_outbox.sql")));
  }

  @BeforeEach
  void clean() {
    jdbc.update("DELETE FROM heal_outbox");
    published.clear();
    failing = false;
  }

  @Test
  void publishesPendingRowsOnceWithTheBusContract() {
    UUID id = insert("resource.created", "Task", "t1");

    assertThat(relay().relayOnce()).isEqualTo(1);
    assertThat(relay().relayOnce()).isZero();

    assertThat(published).singleElement().satisfies(record -> {
      assertThat(record[0]).isEqualTo(id.toString());
      JsonNode payload = JsonMapper.builder().build().readTree(record[1]);
      assertThat(payload.path("event_id").asString()).isEqualTo(id.toString());
      assertThat(payload.path("event_type").asString()).isEqualTo("resource.created");
      assertThat(payload.path("resource_type").asString()).isEqualTo("Task");
      assertThat(payload.path("correlation_id").asString()).isEqualTo("corr-12345678");
      assertThat(payload.has("occurred_at")).isTrue();
    });
    assertThat(jdbc.queryForObject("SELECT count(*) FROM heal_outbox WHERE published_at IS NOT NULL", Long.class))
        .isEqualTo(1L);
  }

  @Test
  void failedPublicationBacksOffWithoutBlockingOthers() {
    UUID id = insert("resource.updated", "Observation", "o1");
    failing = true;

    assertThat(relay().relayOnce()).isZero();
    assertThat(jdbc.queryForObject("SELECT attempts FROM heal_outbox WHERE event_id = ?", Integer.class, id))
        .isEqualTo(1);
    assertThat(jdbc.queryForObject(
        "SELECT next_attempt_at > now() FROM heal_outbox WHERE event_id = ?", Boolean.class, id)).isTrue();

    failing = false;
    insert("resource.created", "Task", "t2");
    assertThat(relay().relayOnce()).isEqualTo(1);
    assertThat(published).singleElement().satisfies(record -> assertThat(record[1]).contains("\"t2\""));
  }

  @Test
  void backoffGrowsExponentiallyUpToTheCap() {
    OutboxRelay relay = relay();

    assertThat(relay.backoff(1)).isEqualTo(Duration.ofSeconds(5));
    assertThat(relay.backoff(3)).isEqualTo(Duration.ofSeconds(20));
    assertThat(relay.backoff(30)).isEqualTo(Duration.ofMinutes(10));
  }

  private OutboxRelay relay() {
    JobsProperties properties =
        new JobsProperties("", null, null,
            new JobsProperties.Outbox(true, "topic", 100, Duration.ofSeconds(5), Duration.ofMinutes(10),
                Duration.ofSeconds(1)),
            null, null);
    return new OutboxRelay(jdbc, transactions, (key, payload) -> {
      if (failing) {
        throw new IllegalStateException("broker unavailable");
      }
      published.add(new String[] {key, payload});
    }, properties);
  }

  private static UUID insert(String type, String resourceType, String resourceId) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO heal_outbox (event_id, event_type, resource_type, resource_id, version_id, correlation_id,"
            + " actor_role) VALUES (?, ?, ?, ?, '1', 'corr-12345678', 'gateway')",
        id, type, resourceType, resourceId);
    return id;
  }
}
