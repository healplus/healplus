package br.org.redisus.heal.ml.config;

import static org.assertj.core.api.Assertions.assertThat;

import br.org.redisus.heal.ml.worker.MlWorker;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** The worker must stay off unless enabled, and must not start without an analyzer. */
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
  void refusesToStartWithoutAnAnalyzer() {
    runner
        .withPropertyValues(
            "heal.ml-worker.enabled=true",
            "heal.ml-worker.fhir-base-url=http://fhir-server:8080/fhir",
            "heal.ml-worker.service-token=synthetic-test-token",
            "heal.ml-worker.storage.endpoint=http://127.0.0.1:9",
            "aws.accessKeyId=synthetic",
            "aws.secretAccessKey=synthetic")
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(context.getStartupFailure()).hasRootCauseMessage(
              "No WoundAnalyzer is configured; keep heal.ml-worker.enabled=false until the analyzer is available");
        });
  }
}
