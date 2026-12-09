package br.org.redisus.heal.ml.analysis;

import br.org.redisus.heal.ml.quality.JpegDecoder;
import br.org.redisus.heal.ml.worker.SourceImage;
import br.org.redisus.heal.ml.worker.TaskFailure;
import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the Java port of the canonical clinical analyzer on a custody-verified JPEG.
 *
 * <p>Unlike the Python worker, an image the analyzer does not accept as a wound ends the Task as
 * rejected with a stable reason code. Python completes it with an empty tissue list, which a
 * reader could take for "no tissue found" instead of "not analyzable".
 */
public final class ClinicalCvWoundAnalyzer implements WoundAnalyzer {

  private final ClinicalWoundAnalyzer analyzer = new ClinicalWoundAnalyzer();

  @Override
  public Result analyze(SourceImage image) {
    JpegDecoder.DecodedImage decoded;
    try {
      decoded = JpegDecoder.decode(image.content(), image.contentType());
    } catch (JpegDecoder.UnreadableImageException e) {
      throw TaskFailure.rejected(e.reason());
    }
    try {
      ClinicalWoundAnalyzer.Report report = analyzer.analyze(decoded.bgr());
      if (!report.valid()) {
        throw TaskFailure.rejected(report.rejection());
      }
      List<TissueShare> tissues = new ArrayList<>(report.tissues().size());
      for (ClinicalWoundAnalyzer.TissueShare share : report.tissues()) {
        tissues.add(new TissueShare(share.tissue().displayName(), share.percentage()));
      }
      return new Result(tissues, report.woundAreaPixels(), report.segmentationPng());
    } finally {
      decoded.bgr().release();
    }
  }

  @Override
  public String modelVersion() {
    return ClinicalWoundAnalyzer.VERSION;
  }
}
