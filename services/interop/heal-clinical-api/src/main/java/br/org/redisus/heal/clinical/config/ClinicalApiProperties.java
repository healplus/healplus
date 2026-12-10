package br.org.redisus.heal.clinical.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings of the clinical API. Secrets come from the environment and are never logged. */
@ConfigurationProperties("heal.clinical-api")
public record ClinicalApiProperties(
    /** Supabase project URL; HTTPS except for a loopback development stack. */
    String supabaseUrl,
    /** Publishable (anon) key: public by design, it only identifies the project. */
    String supabasePublishableKey,
    @DefaultValue("http://localhost:3000") String allowedOrigin,
    @DefaultValue Gemini gemini,
    @DefaultValue RateLimits rateLimits,
    @DefaultValue Pdf pdf,
    @DefaultValue Wound wound) {

  /**
   * Institutional Gemini keys used by the server-side chat and analysis. Each person can instead
   * use their own key in the browser (BYOK); there is no silent fallback between the two.
   */
  public record Gemini(
      @DefaultValue({}) List<String> apiKeys,
      @DefaultValue("gemini-2.5-flash") String model,
      @DefaultValue("https://generativelanguage.googleapis.com") String baseUrl,
      @DefaultValue("60s") Duration timeout) {

    public List<String> activeKeys() {
      return apiKeys.stream().map(String::strip).filter(key -> !key.isEmpty()).toList();
    }
  }

  public record RateLimits(
      @DefaultValue("60s") Duration window,
      @DefaultValue({"chat=60", "analysis=20", "report=10"}) Map<String, Integer> perWindow) {

    public int limit(String bucket, int fallback) {
      Integer value = perWindow.get(bucket);
      return value == null ? fallback : Math.max(1, value);
    }
  }

  /** Limits of the wound analysis endpoint; the analysis is CPU and memory heavy. */
  public record Wound(
      @DefaultValue("2") int maxConcurrent,
      @DefaultValue("10s") Duration acquireTimeout,
      @DefaultValue("10485760") int maxUploadBytes,
      @DefaultValue("12") int maxMegapixels) {}

  public record Pdf(
      @DefaultValue("pdflatex") String command,
      @DefaultValue("30s") Duration timeout,
      @DefaultValue("20971520") long maxPdfBytes) {}
}
