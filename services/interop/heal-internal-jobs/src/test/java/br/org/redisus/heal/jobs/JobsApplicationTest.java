package br.org.redisus.heal.jobs;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.org.redisus.heal.fhir.core.ServiceTokenRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Wiring check: both databases, the relay, the export job and the protected trigger start together. */
@SpringBootTest(
    properties = {
      "heal.jobs.outbox.enabled=false",
      "heal.jobs.export.enabled=true",
      "heal.jobs.export.fhir-base-url=http://127.0.0.1:9/fhir",
      "heal.jobs.export.service-token=export-token-0123456789abcdefghijklmnop",
      "heal.jobs.export.pseudonym-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
      "heal.jobs.export.storage.endpoint=http://127.0.0.1:9",
      "aws.accessKeyId=test",
      "aws.secretAccessKey=test"
    })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class JobsApplicationTest {

  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine3.24");

  @DynamicPropertySource
  static void databases(DynamicPropertyRegistry registry) {
    for (String database : new String[] {"outbox-database", "audit-database"}) {
      registry.add("heal.jobs." + database + ".url", POSTGRES::getJdbcUrl);
      registry.add("heal.jobs." + database + ".username", POSTGRES::getUsername);
      registry.add("heal.jobs." + database + ".password", POSTGRES::getPassword);
    }
    registry.add("heal.jobs.trigger-tokens",
        () -> "data-export:" + ServiceTokenRegistry.sha256Hex("trigger-token-0123456789abcdefghijklmn"));
  }

  @Autowired MockMvc mvc;

  @Test
  void triggerRequiresTheDataExportToken() throws Exception {
    mvc.perform(post("/internal/exports")).andExpect(status().isUnauthorized());
    mvc.perform(post("/internal/exports").header("Authorization", "Bearer wrong-token-0123456789abcdefghijklmn"))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/internal/exports/00000000-0000-0000-0000-000000000000")
            .header("Authorization", "Bearer trigger-token-0123456789abcdefghijklmn"))
        .andExpect(status().isNotFound());
  }
}
