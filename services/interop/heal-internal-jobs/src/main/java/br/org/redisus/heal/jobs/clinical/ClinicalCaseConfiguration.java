package br.org.redisus.heal.jobs.clinical;

import br.org.redisus.heal.clinical.ClinicalCaseExporter;
import br.org.redisus.heal.clinical.WoundBundleContract;
import br.org.redisus.heal.clinical.WoundCaseMapper;
import br.org.redisus.heal.jobs.config.JobsProperties;
import br.org.redisus.heal.jobs.export.AuditRecorder;
import ca.uhn.fhir.context.FhirContext;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Enabled with {@code heal.jobs.clinical.enabled=true}; requires the store URL and the clinical-core token. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "heal.jobs.clinical.enabled", havingValue = "true")
public class ClinicalCaseConfiguration {

  @Bean
  ClinicalCaseService clinicalCaseService(JobsProperties properties, AuditRecorder audit) {
    JobsProperties.Clinical clinical = properties.clinical();
    FhirContext fhir = FhirContext.forR4Cached();
    ClinicalCaseExporter exporter =
        new ClinicalCaseExporter(new WoundCaseMapper(Clock.systemDefaultZone()), new WoundBundleContract(fhir));
    return new ClinicalCaseService(
        exporter, new ClinicalStoreClient(clinical.fhirBaseUrl(), clinical.serviceToken()), audit, fhir);
  }
}
