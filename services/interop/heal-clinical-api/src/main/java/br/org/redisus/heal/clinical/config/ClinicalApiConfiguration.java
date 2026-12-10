package br.org.redisus.heal.clinical.config;

import br.org.redisus.heal.clinical.ai.GeminiModel;
import br.org.redisus.heal.clinical.ai.GenerativeModel;
import br.org.redisus.heal.clinical.pdf.PdfCompiler;
import br.org.redisus.heal.clinical.security.AuthenticationFilter;
import br.org.redisus.heal.clinical.security.RateLimiter;
import br.org.redisus.heal.clinical.security.SecurityEvents;
import br.org.redisus.heal.clinical.security.SupabaseAuthenticator;
import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import br.org.redisus.heal.clinical.web.RequestIds;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class ClinicalApiConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(ClinicalApiConfiguration.class);

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  /** Without Supabase configuration the client is a placeholder and authentication fails closed (503). */
  @Bean
  SupabaseClient supabaseClient(ClinicalApiProperties properties) {
    try {
      return new SupabaseClient(properties.supabaseUrl(), properties.supabasePublishableKey());
    } catch (SupabaseUnavailableException e) {
      LOG.error("Supabase Auth is not configured; every /api request will answer 503."
          + " Set SUPABASE_URL and SUPABASE_PUBLISHABLE_KEY.");
      return SupabaseClient.unconfigured();
    }
  }

  @Bean
  SupabaseAuthenticator supabaseAuthenticator(SupabaseClient client) {
    return new SupabaseAuthenticator(client);
  }

  @Bean
  AuditTrail auditTrail(JdbcTemplate jdbc) {
    return new AuditTrail(jdbc);
  }

  @Bean
  SecurityEvents securityEvents(AuditTrail trail) {
    return new SecurityEvents(trail);
  }

  @Bean
  RateLimiter rateLimiter(ClinicalApiProperties properties, Clock clock) {
    return new RateLimiter(properties.rateLimits(), clock);
  }

  @Bean
  GenerativeModel generativeModel(ClinicalApiProperties properties, Environment environment) {
    return new GeminiModel(properties.gemini(), geminiKeys(properties, environment));
  }

  @Bean
  PdfCompiler pdfCompiler(ClinicalApiProperties properties) {
    return new PdfCompiler(properties.pdf());
  }

  @Bean
  FilterRegistrationBean<AuthenticationFilter> authenticationFilter(
      SupabaseAuthenticator authenticator, SecurityEvents events) {
    FilterRegistrationBean<AuthenticationFilter> registration =
        new FilterRegistrationBean<>(new AuthenticationFilter(authenticator, events));
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
    registration.addUrlPatterns("/api/*");
    return registration;
  }

  @Bean
  WebMvcConfigurer corsConfigurer(ClinicalApiProperties properties) {
    return new WebMvcConfigurer() {
      @Override
      public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
            .allowedOrigins(properties.allowedOrigin())
            .allowedHeaders("Content-Type", "Authorization", "Idempotency-Key", RequestIds.HEADER)
            .exposedHeaders("Location", "X-Idempotent-Replay", RequestIds.HEADER)
            .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
            // Bearer tokens only, no cookies: credentialed CORS would widen exposure for nothing.
            .allowCredentials(false);
      }
    };
  }

  /**
   * Same lookup as the Flask API: {@code GEMINI_API_KEY_1..5}, otherwise one of the single-key
   * variables. Values are read from the environment only and never logged.
   */
  static List<String> geminiKeys(ClinicalApiProperties properties, Environment environment) {
    List<String> configured = properties.gemini().activeKeys();
    if (!configured.isEmpty()) {
      return configured;
    }
    List<String> keys = new ArrayList<>();
    for (int index = 1; index <= 5; index++) {
      String value = environment.getProperty("GEMINI_API_KEY_" + index);
      if (value != null && !value.isBlank()) {
        keys.add(value.strip());
      }
    }
    if (keys.isEmpty()) {
      for (String name : List.of("GOOGLE_AI_API_KEY", "GEMINI_API_KEY", "GOOGLE_GENAI_API_KEY")) {
        String value = environment.getProperty(name);
        if (value != null && !value.isBlank()) {
          keys.add(value.strip());
          break;
        }
      }
    }
    return keys;
  }
}
