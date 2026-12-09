package br.org.redisus.heal.clinical;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.org.redisus.heal.platform.audit.AuditTrail;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Without Supabase configuration nothing behind /api is reachable, not even with a token. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unused",
    "heal.clinical-api.supabase-url=",
    "heal.clinical-api.supabase-publishable-key="})
@AutoConfigureMockMvc
class FailClosedTest {

  @Autowired MockMvc mvc;
  @MockitoBean AuditTrail auditTrail;

  @Test
  void answers503WithoutAuthenticationBackend() throws Exception {
    mvc.perform(post("/api/v1/ai-chat").header("Authorization", "Bearer anything"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").value("authentication backend unavailable"));
    mvc.perform(get("/api/v1/health")).andExpect(status().isOk());
  }
}
