package br.org.redisus.heal.clinical;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Clinical API used by the Heal+ web app under {@code /api/v1}, ported from the Flask
 * {@code apps/heal_plus/api}: generative chat and analysis, report PDF and session logout. Clinical
 * records stay in Supabase and are read with the caller's token, so row level security applies.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ClinicalApiApplication {

  public static void main(String[] args) {
    SpringApplication.run(ClinicalApiApplication.class, args);
  }
}
