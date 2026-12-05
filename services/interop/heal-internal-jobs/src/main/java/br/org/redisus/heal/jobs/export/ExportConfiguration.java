package br.org.redisus.heal.jobs.export;

import br.org.redisus.heal.fhir.core.Pseudonymizer;
import br.org.redisus.heal.jobs.config.JobsProperties;
import br.org.redisus.heal.platform.storage.S3ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.time.Clock;
import java.util.Base64;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Enabled with {@code heal.jobs.export.enabled=true}; requires the key, token and bucket. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "heal.jobs.export.enabled", havingValue = "true")
public class ExportConfiguration {

  @Bean(destroyMethod = "close")
  S3ObjectStorage dataPlatformStorage(JobsProperties properties) {
    JobsProperties.Storage storage = properties.export().storage();
    return S3ObjectStorage.create(
        storage.endpoint(), storage.region(), storage.bucket(), storage.pathStyle(), storage.serverSideEncryption());
  }

  @Bean
  PseudonymizedExport pseudonymizedExport(
      JobsProperties properties, S3ObjectStorage dataPlatformStorage, AuditRecorder audit) {
    JobsProperties.Export export = properties.export();
    if (export.pseudonymKey() == null || export.pseudonymKey().isBlank()) {
      throw new IllegalStateException("HEAL_EXPORT_PSEUDONYM_KEY is required to export data");
    }
    FhirContext fhir = FhirContext.forR4Cached();
    return new PseudonymizedExport(
        new BulkExportClient(export.fhirBaseUrl(), export.serviceToken()),
        new Pseudonymizer(fhir, Base64.getDecoder().decode(export.pseudonymKey().trim())),
        dataPlatformStorage,
        export.storage().bucket(),
        audit,
        fhir,
        export.types(),
        export.pollInterval(),
        export.maxWait(),
        export.maxFileBytes(),
        Clock.systemUTC(),
        duration -> Thread.sleep(duration));
  }
}
