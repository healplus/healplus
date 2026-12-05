package br.org.redisus.heal.jobs.outbox;

/** Publishes one serialized event; returns only after the broker acknowledged it. */
@FunctionalInterface
public interface EventPublisher {
  void publish(String key, String payload) throws Exception;
}
