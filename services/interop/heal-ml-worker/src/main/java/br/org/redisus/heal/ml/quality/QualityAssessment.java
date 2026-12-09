package br.org.redisus.heal.ml.quality;

import java.util.List;
import java.util.Map;

/** Result of the technical quality heuristic; never a clinical judgement. */
public record QualityAssessment(Status status, Map<String, Double> metrics, List<Finding> findings) {

  public enum Status {
    ACCEPTED,
    INDETERMINATE,
    REJECTED
  }

  public record Finding(String code, Severity severity, String message) {}

  public enum Severity {
    WARNING,
    ERROR
  }
}
