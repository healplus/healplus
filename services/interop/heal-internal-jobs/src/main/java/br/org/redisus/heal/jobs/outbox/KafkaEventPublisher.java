package br.org.redisus.heal.jobs.outbox;

import br.org.redisus.heal.jobs.config.JobsProperties;
import java.util.concurrent.TimeUnit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Idempotent producer (acks=all); the event id is the record key, so consumers can deduplicate. */
@Component
public class KafkaEventPublisher implements EventPublisher {

  private final KafkaTemplate<String, String> kafka;
  private final JobsProperties properties;

  public KafkaEventPublisher(KafkaTemplate<String, String> kafka, JobsProperties properties) {
    this.kafka = kafka;
    this.properties = properties;
  }

  @Override
  public void publish(String key, String payload) throws Exception {
    kafka.send(properties.outbox().topic(), key, payload)
        .get(properties.outbox().sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
  }
}
