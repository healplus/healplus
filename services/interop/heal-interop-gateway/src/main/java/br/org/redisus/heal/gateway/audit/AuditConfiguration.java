package br.org.redisus.heal.gateway.audit;

import br.org.redisus.heal.platform.audit.AuditTrail;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** The gateway owns the audit schema (Flyway) and appends to it through the shared trail. */
@Configuration(proxyBeanMethods = false)
public class AuditConfiguration {

  @Bean
  AuditTrail auditTrail(JdbcTemplate jdbc) {
    return new AuditTrail(jdbc);
  }
}
