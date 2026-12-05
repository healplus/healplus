package br.org.redisus.heal.fhir.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import br.org.redisus.heal.fhir.core.ServiceRole;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.sql.Connection;
import java.sql.ResultSet;
import org.h2.jdbcx.JdbcDataSource;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.junit.jupiter.api.Test;

class TransactionalOutboxInterceptorTest {

  @Test
  void recordsTechnicalIdentifiersOnly() {
    EntityManager entityManager = mock(EntityManager.class);
    Query query = mock(Query.class);
    when(entityManager.createNativeQuery(TransactionalOutboxInterceptor.INSERT)).thenReturn(query);
    when(query.setParameter(anyInt(), any())).thenReturn(query);
    TransactionalOutboxInterceptor interceptor = new TransactionalOutboxInterceptor(entityManager);

    Observation observation = new Observation();
    observation.setId("Observation/obs-7/_history/2");
    interceptor.created(observation, ServiceAuthorizationInterceptorTest.authenticated(ServiceRole.ML_PLATFORM));

    verify(query).setParameter(2, "resource.created");
    verify(query).setParameter(3, "Observation");
    verify(query).setParameter(4, "obs-7");
    verify(query).setParameter(5, "2");
    verify(query).setParameter(6, "corr-12345678");
    verify(query).setParameter(7, "ml-platform");
    verify(query).executeUpdate();
  }

  @Test
  void ignoresConformanceResources() {
    EntityManager entityManager = mock(EntityManager.class);
    TransactionalOutboxInterceptor interceptor = new TransactionalOutboxInterceptor(entityManager);
    StructureDefinition definition = new StructureDefinition();
    definition.setId("sd-1");
    interceptor.created(definition, null);
    verify(entityManager, never()).createNativeQuery(anyString());
  }

  @Test
  void migrationCreatesOutboxOnceAndIsRepeatable() throws Exception {
    JdbcDataSource dataSource = new JdbcDataSource();
    dataSource.setURL("jdbc:h2:mem:outbox;DB_CLOSE_DELAY=-1");
    HealSchemaMigrator migrator = new HealSchemaMigrator(dataSource);
    migrator.afterPropertiesSet();
    migrator.afterPropertiesSet();
    try (Connection connection = dataSource.getConnection();
        ResultSet rows = connection.createStatement().executeQuery("SELECT COUNT(*) FROM heal_schema_history")) {
      rows.next();
      assertThat(rows.getInt(1)).isEqualTo(HealSchemaMigrator.SCRIPTS.size());
      // Inserts are exercised against PostgreSQL in the Compose integration check (H2 check constraints differ).
    }
    assertThat(HealSchemaMigrator.statements("-- c\nA;\n\nB;")).containsExactly("A", "B");
  }
}
