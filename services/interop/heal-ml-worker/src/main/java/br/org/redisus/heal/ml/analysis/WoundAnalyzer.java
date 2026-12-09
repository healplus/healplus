package br.org.redisus.heal.ml.analysis;

import br.org.redisus.heal.ml.worker.SourceImage;
import java.util.List;

/**
 * Image analysis model behind the worker. It receives only the verified image bytes: no patient
 * reference or demographic data. Implementations must not log image content or results.
 *
 * <p>The default implementation is {@link ClinicalCvWoundAnalyzer}, the Java port of the canonical
 * clinical analyzer. Implementations end a Task as rejected by throwing
 * {@link br.org.redisus.heal.ml.worker.TaskFailure#rejected(String)}.
 */
public interface WoundAnalyzer {

  /** Estimated tissue share; {@code percentage} in [0, 100]. */
  record TissueShare(String name, double percentage) {}

  /**
   * Preliminary analysis of one image.
   *
   * @param maskPng segmentation map as PNG bytes, or {@code null} when the model produced none
   */
  record Result(List<TissueShare> tissues, long woundAreaPixels, byte[] maskPng) {
    public Result {
      tissues = List.copyOf(tissues);
    }
  }

  Result analyze(SourceImage image);

  /** Model identifier recorded in the {@code Provenance} of every result. */
  String modelVersion();
}
