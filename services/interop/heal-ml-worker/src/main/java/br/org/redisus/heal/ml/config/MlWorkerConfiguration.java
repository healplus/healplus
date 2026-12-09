package br.org.redisus.heal.ml.config;

import br.org.redisus.heal.ml.analysis.WoundAnalyzer;
import br.org.redisus.heal.ml.store.HttpFhirStore;
import br.org.redisus.heal.ml.worker.MlWorker;
import br.org.redisus.heal.ml.worker.QualityGate;
import br.org.redisus.heal.ml.worker.WorkerLoop;
import br.org.redisus.heal.platform.storage.S3ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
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

  @Bean
  MlWorker mlWorker(
      MlWorkerProperties properties, S3ObjectStorage storage, ObjectProvider<WoundAnalyzer> analyzers) {
    WoundAnalyzer analyzer = analyzers.getIfAvailable();
    if (analyzer == null) {
      // Running without a model would fail every Task as analysis_error.
      throw new IllegalStateException(
          "No WoundAnalyzer is configured; keep heal.ml-worker.enabled=false until the analyzer is available");
    }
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
