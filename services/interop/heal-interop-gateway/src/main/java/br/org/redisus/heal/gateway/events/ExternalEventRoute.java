package br.org.redisus.heal.gateway.events;

/**
 * Forwards a clinical event to an external destination (for example an RNDS dispatcher). No route
 * is active by default: each one needs an approved profile mapping, consent rule and destination.
 */
public interface ExternalEventRoute {

  /** Whether this route handles the event. Must not perform I/O. */
  boolean accepts(ClinicalEvent event);

  /** Delivers the event; failures propagate so the message is retried by the consumer. */
  void deliver(ClinicalEvent event);

  /** Short technical name recorded in the audit trail. */
  String name();
}
