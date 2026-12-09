package br.org.redisus.heal.ml.config;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.ml.analysis.ClinicalCvWoundAnalyzer;
import br.org.redisus.heal.ml.analysis.WoundAnalyzer;
import br.org.redisus.heal.ml.worker.MlWorker;
import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** The worker must stay off unless enabled, and then runs the Java port of the clinical analyzer. */
class MlWorkerConfigurationTest {

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(MlWorkerProperties.class)
  static class Properties {}

  private final ApplicationContextRunner runner = new ApplicationContextRunner()
      .withUserConfiguration(Properties.class, MlWorkerConfiguration.class);

  @Test
  void disabledByDefault() {
    runner.run(context -> assertThat(context).doesNotHaveBean(MlWorker.class));
  }

  @Test
  void runsTheClinicalAnalyzerPortWhenEnabled() {
    runner
        .withPropertyValues(
            "heal.ml-worker.enabled=true",
            // Unreachable on purpose: the loop backs off and stops when the context closes.
            "heal.ml-worker.fhir-base-url=http://127.0.0.1:9/fhir",
            "heal.ml-worker.service-token=synthetic-test-token",
            "heal.ml-worker.storage.endpoint=http://127.0.0.1:9",
            "aws.accessKeyId=synthetic",
            "aws.secretAccessKey=synthetic")
        .run(context -> {
          assertThat(context).hasNotFailed().hasSingleBean(MlWorker.class);
          assertThat(context.getBean(WoundAnalyzer.class)).isInstanceOf(ClinicalCvWoundAnalyzer.class);
          assertThat(context.getBean(WoundAnalyzer.class).modelVersion()).isEqualTo(ClinicalWoundAnalyzer.VERSION);
        });
  }
}
