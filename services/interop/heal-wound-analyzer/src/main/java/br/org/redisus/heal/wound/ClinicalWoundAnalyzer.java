package br.org.redisus.heal.wound;

import java.util.ArrayList;
import java.util.List;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/**
 * Java port of the clinical wound analyzer currently used by the Python worker
 * ({@code ClinicalWoundAnalyzer.analyze} without a manual ROI): image validation, resize to 1024
 * px, lighting correction, lesion detection and boundary, spatial zones and tissue percentages.
 *
 * <p>This is a deterministic colour and texture heuristic, not a trained model. Its output is
 * decision support for a health professional and never a diagnosis. Thread-safe and stateless: the
 * result of one image never depends on images analyzed before it.
 */
public final class ClinicalWoundAnalyzer {

  /** Version recorded in the provenance of every result. */
  public static final String VERSION = "heal-canonical-analyzer-java/1.0.0";

  static final int MAX_EDGE = 1024;

  /** Tissue keys in clinical priority order and their Portuguese display names. */
  public enum Tissue {
    NECROSIS("Necrose de Coagulação (Escara)"),
    SLOUGH("Esfacelo (Fibrina)"),
    GRANULATION("Tecido de Granulação"),
    EPITHELIALIZATION("Epitelização");

    private final String displayName;

    Tissue(String displayName) {
      this.displayName = displayName;
    }

    public String displayName() {
      return displayName;
    }
  }

  public record TissueShare(Tissue tissue, double percentage) {}

  /**
   * Analysis outcome. When {@code valid} is false, {@code rejection} holds a stable reason code and
   * the other fields are empty.
   */
  public record Report(boolean valid, String rejection, List<TissueShare> tissues, long woundAreaPixels, byte[] segmentationPng) {
    public Report {
      tissues = List.copyOf(tissues);
    }

    static Report rejected(String reason) {
      return new Report(false, reason, List.of(), 0, null);
    }
  }

  /** Stable rejection codes, safe to store and log (they carry no image content). */
  public static final String REJECT_INPUT = "invalid_input";
  public static final String REJECT_NOT_WOUND = "not_a_wound_image";
  public static final String REJECT_EMPTY_AREA = "empty_wound_area";

  public ClinicalWoundAnalyzer() {
    OpenCv.load();
  }

  /** Analyzes an 8-bit, 3-channel BGR image. The input is not modified. */
  public Report analyze(Mat bgr) {
    Stages stages = run(bgr);
    try {
      if (stages.rejection != null) {
        return Report.rejected(stages.rejection);
      }
      List<TissueShare> tissues = new ArrayList<>(4);
      for (Tissue t : Tissue.values()) {
        tissues.add(new TissueShare(t, stages.segmentation.percentages()[t.ordinal()]));
      }
      return new Report(true, null, tissues, stages.woundArea, png(stages.segmentation.segmentationMap()));
    } finally {
      stages.release(bgr);
    }
  }

  /** Intermediate results, exposed to the parity tests. */
  static final class Stages {
    String rejection;
    Mat analysisImage;
    ImageEnhancer.Lighting lighting;
    Mat enhanced;
    List<WoundDetector.Detection> detections = List.of();
    Mat roiMask;
    Mat woundMask;
    long woundArea;
    WoundMasks.Zones zones;
    TissueSegmenter.Segmentation segmentation;

    /**
     * Frees the large native buffers now instead of waiting for the garbage collector, which does
     * not see OpenCV's native memory. The caller's input is never released.
     */
    void release(Mat input) {
      for (Mat m : new Mat[] {analysisImage, enhanced, roiMask, woundMask}) {
        if (m != null && m != input) {
          m.release();
        }
      }
      if (zones != null) {
        zones.peripheral().release();
        zones.core().release();
        zones.outerRing().release();
      }
      if (segmentation != null) {
        segmentation.segmentationMap().release();
      }
    }
  }

  static Stages run(Mat input) {
    Stages s = new Stages();
    if (input == null || input.empty() || input.depth() != CvType.CV_8U || input.channels() < 3 || input.channels() > 4) {
      s.rejection = REJECT_INPUT;
      return s;
    }
    Mat image = input.channels() == 4 ? Cv.cvt(input, Imgproc.COLOR_BGRA2BGR) : input;
    if (image.rows() < 16 || image.cols() < 16) {
      s.rejection = REJECT_INPUT;
      return s;
    }
    if (!WoundMasks.looksLikeWound(image)) {
      s.rejection = REJECT_NOT_WOUND;
      return s;
    }
    int h = image.rows();
    int w = image.cols();
    if (Math.max(h, w) > MAX_EDGE) {
      double scale = MAX_EDGE / (double) Math.max(h, w);
      Mat resized = new Mat();
      Imgproc.resize(image, resized, new Size((int) (w * scale), (int) (h * scale)), 0, 0, Imgproc.INTER_LINEAR);
      image = resized;
    }
    s.analysisImage = image;
    s.lighting = ImageEnhancer.analyze(image);
    if (!s.lighting.corrections().isEmpty()) {
      image = ImageEnhancer.correct(image, s.lighting);
    }
    s.enhanced = image;

    s.detections = WoundDetector.detect(image);
    Mat wound = WoundMasks.roiMask(image, s.detections);
    s.roiMask = wound;
    wound = WoundMasks.excludeSurgicalBackground(image, wound);
    Mat background = WoundMasks.backgroundMask(image, wound);
    Mat clean = Cv.and(wound, Cv.not(background));
    if (Cv.countNonZero(clean) > 0.05 * Cv.countNonZero(wound)) {
      wound = clean;
    }
    s.woundMask = wound;
    s.zones = WoundMasks.zones(wound);
    s.woundArea = Cv.countNonZero(wound);
    if (s.woundArea <= 0) {
      s.rejection = REJECT_EMPTY_AREA;
      return s;
    }
    s.segmentation = TissueSegmenter.segment(image, wound, s.zones);
    return s;
  }

  static byte[] png(Mat image) {
    MatOfByte buffer = new MatOfByte();
    if (!Imgcodecs.imencode(".png", image, buffer, new MatOfInt(Imgcodecs.IMWRITE_PNG_COMPRESSION, 6))) {
      throw new IllegalStateException("segmentation map could not be encoded");
    }
    return buffer.toArray();
  }
}
