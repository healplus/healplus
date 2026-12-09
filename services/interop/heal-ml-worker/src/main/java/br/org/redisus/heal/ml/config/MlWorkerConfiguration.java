package br.org.redisus.heal.ml.config;

import br.org.redisus.heal.ml.analysis.ClinicalCvWoundAnalyzer;
import br.org.redisus.heal.ml.analysis.WoundAnalyzer;
import br.org.redisus.heal.ml.store.HttpFhirStore;
import br.org.redisus.heal.ml.worker.MlWorker;
import br.org.redisus.heal.ml.worker.QualityGate;
import br.org.redisus.heal.ml.worker.WorkerLoop;
import br.org.redisus.heal.platform.storage.S3ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "heal.ml-worker", name = "enabled", havingValue = "true")
public class MlWorkerConfiguration {

  @Bean(destroyMethod = "close")
  S3ObjectStorage clinicalImageStorage(MlWorkerProperties properties) {
    MlWorkerProperties.Storage storage = properties.storage();
    return S3ObjectStorage.create(
        storage.endpoint(), storage.region(), storage.bucket(), storage.pathStyle(), storage.serverSideEncryption());
  }

  /** Java port of the canonical clinical analyzer; another WoundAnalyzer bean replaces it. */
  @Bean
  @ConditionalOnMissingBean(WoundAnalyzer.class)
  WoundAnalyzer clinicalCvWoundAnalyzer() {
    return new ClinicalCvWoundAnalyzer();
  }

  @Bean
  MlWorker mlWorker(MlWorkerProperties properties, S3ObjectStorage storage, WoundAnalyzer analyzer) {
    HttpFhirStore store = new HttpFhirStore(properties.fhirBaseUrl(), properties.serviceToken(), FhirContext.forR4Cached());
    return new MlWorker(
        store, storage, analyzer, QualityGate.heuristic(), properties.maxAttempts(), properties.staleAfter(),
        Clock.systemUTC());
  }

  @Bean(destroyMethod = "stop")
  WorkerLoop workerLoop(MlWorker worker, MlWorkerProperties properties) {
    WorkerLoop loop = new WorkerLoop(worker, properties.idleDelay());
    loop.start();
    return loop;
  }
}
