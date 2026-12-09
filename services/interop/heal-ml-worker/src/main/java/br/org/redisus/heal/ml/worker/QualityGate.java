package br.org.redisus.heal.ml.worker;

import br.org.redisus.heal.ml.quality.ImageQualityAssessor;
import br.org.redisus.heal.ml.quality.JpegDecoder;
import br.org.redisus.heal.ml.quality.QualityAssessment;

/** Technical quality check run before analysis; a rejected image ends the Task as rejected. */
@FunctionalInterface
public interface QualityGate {

  QualityAssessment.Status assess(SourceImage image);

  /** The ported {@code healplus-iqa} heuristic; unreadable images are rejected with a stable code. */
  static QualityGate heuristic() {
    ImageQualityAssessor assessor = new ImageQualityAssessor();
    return image -> {
      JpegDecoder.DecodedImage decoded;
      try {
        decoded = JpegDecoder.decode(image.content(), image.contentType());
      } catch (JpegDecoder.UnreadableImageException e) {
        throw TaskFailure.rejected(e.reason());
      }
      try {
        return assessor.assess(decoded).status();
      } finally {
        decoded.bgr().release();
      }
    };
  }
}
