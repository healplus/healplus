package br.org.redisus.heal.clinical.chat;

import br.org.redisus.heal.clinical.ai.ClinicalPrompts;
import br.org.redisus.heal.clinical.ai.GenerativeModel;
import br.org.redisus.heal.clinical.security.AuthenticationFilter;
import br.org.redisus.heal.clinical.security.ClinicalUser;
import br.org.redisus.heal.clinical.security.RateLimiter;
import br.org.redisus.heal.clinical.web.ApiException;
import br.org.redisus.heal.clinical.web.JsonPayloads;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Single-shot generative analysis for reports, comparisons and the Heal Analyzer. Nothing is
 * persisted: the prompt carries findings of one evaluation, which do not belong in chat history.
 */
@RestController
public class AnalysisController {

  /** Keep in sync with MAX_ANALYSIS_PROMPT_CHARS in the web analysisPrompts.ts. */
  public static final int MAX_PROMPT_CHARS = 16_000;

  private final GenerativeModel model;
  private final RateLimiter rateLimiter;

  public AnalysisController(GenerativeModel model, RateLimiter rateLimiter) {
    this.model = model;
    this.rateLimiter = rateLimiter;
  }

  @PostMapping("/api/v1/ai-analysis")
  public Map<String, Object> analyze(HttpServletRequest request) {
    ClinicalUser user = AuthenticationFilter.current(request);
    rateLimiter.check("analysis", 20, user);
    String prompt = JsonPayloads.requiredText(JsonPayloads.readObject(request, Set.of("prompt")), "prompt", MAX_PROMPT_CHARS);
    String text = model.generate(prompt, ClinicalPrompts.ANALYSIS_SYSTEM_INSTRUCTION)
        .orElseThrow(() -> new ApiException(503, "analysis_unavailable", "Análise indisponível",
            "O serviço de análise não respondeu. Tente novamente em instantes."));
    return Map.of("response", text);
  }
}
