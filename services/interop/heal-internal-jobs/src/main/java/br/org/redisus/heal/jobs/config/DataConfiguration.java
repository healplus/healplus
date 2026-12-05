package br.org.redisus.heal.jobs.config;

import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.jobs.export.AuditRecorder;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Two databases with explicit transaction templates: the outbox lives in the FHIR store database
 * (so it commits with the resource), the audit trail in the gateway database. Neither is
 * "primary", so nothing can silently run on the wrong one.
 */
@Configuration(proxyBeanMethods = false)
public class DataConfiguration {

  @Bean(destroyMethod = "close")
  HikariDataSource outboxDataSource(JobsProperties properties) {
    return dataSource(properties.outboxDatabase(), "heal-outbox");
  }

  @Bean(destroyMethod = "close")
  HikariDataSource auditDataSource(JobsProperties properties) {
    return dataSource(properties.auditDatabase(), "heal-audit");
  }

  @Bean
  JdbcTemplate outboxJdbc(@Qualifier("outboxDataSource") DataSource dataSource) {
    return new JdbcTemplate(dataSource);
  }

  @Bean
  TransactionTemplate outboxTransactions(@Qualifier("outboxDataSource") DataSource dataSource) {
    return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
  }

  @Bean
  AuditRecorder auditRecorder(@Qualifier("auditDataSource") DataSource dataSource) {
    // Not a Spring bean: AuditTrail's @Transactional must not bind to an arbitrary manager here.
    AuditTrail trail = new AuditTrail(new JdbcTemplate(dataSource));
    TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    return event -> transactions.executeWithoutResult(status -> trail.record(event));
  }

  private static HikariDataSource dataSource(JobsProperties.Database database, String pool) {
    HikariDataSource dataSource = new HikariDataSource();
    dataSource.setPoolName(pool);
    dataSource.setJdbcUrl(database.url());
    dataSource.setUsername(database.username());
    dataSource.setPassword(database.password());
    dataSource.setMaximumPoolSize(4);
    return dataSource;
  }
}
