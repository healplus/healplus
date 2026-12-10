package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class WoundAnalysisConfiguration {

  @Bean
  WoundAnalysisStore woundAnalysisStore(SupabaseClient supabase) {
    return new WoundAnalysisStore(supabase);
  }

  @Bean
  WoundAnalysisService woundAnalysisService(ClinicalApiProperties properties, Clock clock) {
    return new WoundAnalysisService(properties.wound(), clock);
  }
}
