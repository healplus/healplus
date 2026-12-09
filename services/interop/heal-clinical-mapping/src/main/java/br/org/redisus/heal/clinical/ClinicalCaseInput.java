package br.org.redisus.heal.clinical;

import java.util.List;

/**
 * One wound evaluation with its context, as the clinical core stores it. Every part except the
 * patient is optional; absent data is omitted from the bundle, never filled with defaults.
 */
public record ClinicalCaseInput(
    Payload patient,
    Payload evaluation,
    Payload inferenceResult,
    Payload carePlan,
    Payload practitioner,
    Payload encounter,
    List<?> images) {

  public ClinicalCaseInput {
    patient = patient == null ? Payload.empty() : patient;
    evaluation = evaluation == null ? Payload.empty() : evaluation;
    inferenceResult = inferenceResult == null ? Payload.empty() : inferenceResult;
    carePlan = carePlan == null ? Payload.empty() : carePlan;
    practitioner = practitioner == null ? Payload.empty() : practitioner;
    encounter = encounter == null ? Payload.empty() : encounter;
    images = images == null ? List.of() : List.copyOf(images);
  }
}
