package br.org.redisus.heal.wound;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/**
 * Java port of the clinical wound analyzer used by the Python API and worker: image validation,
 * resize to 1024 px, lighting correction, lesion detection or manual regions of interest, spatial
 * zones, tissue percentages, periwound borders and health score.
 *
 * <p>This is a deterministic colour and texture heuristic, not a trained model. Its output is
 * decision support for a health professional and never a diagnosis. Thread-safe and stateless: the
 * result of one image never depends on images analyzed before it.
 */
public final class ClinicalWoundAnalyzer {

  /** Version recorded in the provenance of every result. */
  public static final String VERSION = "heal-canonical-analyzer-java/1.1.0";

  static final int MAX_EDGE = 1024;

  /** Tissue keys in clinical priority order, with the catalogue text shown to professionals. */
  public enum Tissue {
    NECROSIS("necrosis", "Necrose de Coagulação (Escara)", "Coagulation Necrosis (Eschar)", "#3C1E1E",
        "Tecido preto ou marrom-escuro, endurecido, seco ou úmido (couro), que indica morte celular por falta de suprimento sanguíneo. Pode estar aderido ou solto no leito da ferida.",
        "Necessita de desbridamento (autolítico, enzimático, instrumental ou cirúrgico) para remoção do tecido desvitalizado e promoção da cicatrização."),
    SLOUGH("slough", "Esfacelo (Fibrina)", "Slough (Fibrin)", "#DCC850",
        "Tecido amarelado, esbranquiçado ou acinzentado, de consistência viscosa ou fibrosa, que adere ao leito da ferida. Composto por fibrina, leucócitos, bactérias e restos celulares.",
        "Avaliar necessidade de desbridamento autolítico (hidrogel) ou enzimático. Manter o leito úmido para facilitar a remoção fisiológica."),
    GRANULATION("granulation", "Tecido de Granulação", "Granulation Tissue", "#DC3C3C",
        "Tecido vermelho vivo/brilhante, úmido, com aspecto granulado ('em amora'). Rico em neovasos e fibroblastos, indicando processo de cicatrização ativo na fase proliferativa.",
        "Proteger o tecido neoformado. Utilizar coberturas que mantenham meio úmido (espuma, alginato, hidrofibra). Evitar trauma na troca de curativos."),
    EPITHELIALIZATION("epithelialization", "Epitelização", "Epithelialization", "#FFB4C8",
        "Tecido rosa claro ou translúcido que avança das bordas para o centro da ferida, selando a superfície. Indica fase final da cicatrização com migração de queratinócitos.",
        "Proteger o epitélio neoformado com coberturas não aderentes. Evitar qualquer trauma. Monitorar fechamento completo.");

    private final String key;
    private final String displayName;
    private final String nameEn;
    private final String colorHex;
    private final String description;
    private final String clinicalAction;

    Tissue(String key, String displayName, String nameEn, String colorHex, String description, String clinicalAction) {
      this.key = key;
      this.displayName = displayName;
      this.nameEn = nameEn;
      this.colorHex = colorHex;
      this.description = description;
      this.clinicalAction = clinicalAction;
    }

    public String key() {
      return key;
    }

    public String displayName() {
      return displayName;
    }

    public String nameEn() {
      return nameEn;
    }

    public String colorHex() {
      return colorHex;
    }

    public String description() {
      return description;
    }

    public String clinicalAction() {
      return clinicalAction;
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

  /** Periwound and edge findings. */
  public record Border(boolean maceration, boolean inflammation, boolean regularBorders, String description) {}

  /**
   * Complete analysis, with everything the clinical API returns. Images are encoded: the detection
   * and combined views as JPEG (quality 88) and the tissue map as PNG. When {@code valid} is false
   * only {@code rejection} is meaningful.
   */
  public record Analysis(
      boolean valid,
      String rejection,
      List<TissueShare> tissues,
      Tissue primaryTissue,
      String primaryJustification,
      long woundAreaPixels,
      double healthScore,
      Border border,
      Map<String, Object> tissueTrace,
      Map<String, Object> roi,
      List<Map<String, Object>> rois,
      Map<String, Object> woundSegmentation,
      boolean manualRoi,
      byte[] detectionJpeg,
      byte[] segmentationPng,
      byte[] combinedJpeg) {

    public Analysis {
      tissues = List.copyOf(tissues);
      rois = List.copyOf(rois);
    }

    static Analysis rejected(String reason) {
      return new Analysis(false, reason, List.of(), null, "", 0, 0.0, null, Map.of(), null, List.of(), Map.of(), false,
          null, null, null);
    }
  }

  /** Stable rejection codes, safe to store and log (they carry no image content). */
  public static final String REJECT_INPUT = "invalid_input";
  public static final String REJECT_NOT_WOUND = "not_a_wound_image";
  public static final String REJECT_NO_ROI = "automatic_roi_unavailable";
  public static final String REJECT_EMPTY_AREA = "empty_wound_area";
  public static final String REJECT_UNCLASSIFIED = "no_classified_tissue";

  public ClinicalWoundAnalyzer() {
    OpenCv.load();
  }

  /** Analyzes an 8-bit, 3-channel BGR image with the automatic detector. The input is not modified. */
  public Report analyze(Mat bgr) {
    Stages stages = run(bgr, ManualRoi.NONE);
    try {
      if (stages.rejection != null) {
        return Report.rejected(stages.rejection);
      }
      return new Report(true, null, shares(stages), stages.woundArea, png(stages.segmentation.segmentationMap()));
    } finally {
      stages.release(bgr);
    }
  }

  /**
   * Full analysis. With a non-empty {@code manual} selection the regions replace the detector; the
   * masks must have the resolution of {@code bgr}. The input is not modified.
   */
  public Analysis analyzeDetailed(Mat bgr, ManualRoi manual) {
    Stages s = run(bgr, manual == null ? ManualRoi.NONE : manual);
    try {
      if (s.rejection != null) {
        return Analysis.rejected(s.rejection);
      }
      List<TissueShare> tissues = shares(s);
      double[] pcts = s.segmentation.percentages();
      Tissue dominant = s.dominantTissue;
      Border border = ClinicalSummary.borders(s.enhanced, s.woundMask);
      Map<String, Object> segmentation = new LinkedHashMap<>();
      segmentation.put("available", false);
      segmentation.put("source", "classical_cv_or_manual_roi");
      segmentation.put("reason", "module_unavailable");
      segmentation.put("initial_mask_source", s.manualRoi ? "manual_roi" : "classical_cv");
      segmentation.put("applied_to_analysis", false);
      segmentation.put("final_mask_source", s.manualRoi ? "manual_roi" : "classical_cv");

      Mat detection = detectionOverlay(s.enhanced, s.woundMask, s.boxes, s.manualRoi);
      return new Analysis(true, null, tissues, dominant, ClinicalSummary.justification(dominant, pcts), s.woundArea,
          ClinicalSummary.healthScore(pcts),
          border,
          s.segmentation.trace(), s.roi, s.rois, segmentation, s.manualRoi, jpeg(detection),
          png(s.segmentation.segmentationMap()), jpeg(s.segmentation.overlay()));
    } finally {
      s.release(bgr);
    }
  }

  private static List<TissueShare> shares(Stages stages) {
    List<TissueShare> tissues = new ArrayList<>(4);
    for (Tissue t : Tissue.values()) {
      tissues.add(new TissueShare(t, stages.segmentation.percentages()[t.ordinal()]));
    }
    return tissues;
  }

  /** Intermediate results, exposed to the parity tests. */
  static final class Stages {
    String rejection;
    Mat analysisImage;
    ImageEnhancer.Lighting lighting;
    Mat enhanced;
    List<WoundDetector.Detection> detections = List.of();
    List<ManualRoi.Box> boxes = List.of();
    boolean manualRoi;
    Mat roiMask;
    Mat woundMask;
    long woundArea;
    WoundMasks.Zones zones;
    TissueSegmenter.Segmentation segmentation;
    Tissue dominantTissue;
    Map<String, Object> roi;
    List<Map<String, Object>> rois = List.of();
    private final List<Mat> owned = new ArrayList<>();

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
      for (Mat m : owned) {
        m.release();
      }
      if (zones != null) {
        zones.peripheral().release();
        zones.core().release();
        zones.outerRing().release();
      }
      if (segmentation != null) {
        segmentation.segmentationMap().release();
        segmentation.overlay().release();
      }
    }
  }

  static Stages run(Mat input) {
    return run(input, ManualRoi.NONE);
  }

  static Stages run(Mat input, ManualRoi manual) {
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
    List<Mat> masks = ManualRoi.normalizeAll(manual.masks(), image.rows(), image.cols());
    if (masks.size() != manual.masks().size()) {
      s.rejection = REJECT_EMPTY_AREA;
      return s;
    }
    Mat combined = ManualRoi.combine(masks);
    // A manual region is judged on its own: what lies outside it is blurred and darkened first.
    Mat validation = combined == null ? image : ManualRoi.focus(image, combined);
    if (!WoundMasks.looksLikeWound(validation)) {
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
      masks = ManualRoi.normalizeAll(masks, image.rows(), image.cols());
      if (masks.size() != manual.masks().size()) {
        s.rejection = REJECT_EMPTY_AREA;
        return s;
      }
      combined = ManualRoi.combine(masks);
    }
    s.analysisImage = image;
    s.lighting = ImageEnhancer.analyze(image);
    if (!s.lighting.corrections().isEmpty()) {
      image = ImageEnhancer.correct(image, s.lighting);
    }
    s.enhanced = image;

    s.manualRoi = combined != null;
    Mat wound;
    if (s.manualRoi) {
      wound = combined.clone();
      List<ManualRoi.Box> boxes = ManualRoi.boxes(masks);
      if (boxes.isEmpty()) {
        ManualRoi.Box single = ManualRoi.boxOf(wound, 1);
        boxes = single == null ? List.of() : List.of(single);
      }
      s.boxes = boxes;
      s.roiMask = wound;
      // The professional's region is authoritative: grey or olive inside it can be slough or necrosis,
      // so the automatic background clean-up does not run.
    } else {
      s.detections = WoundDetector.detect(image);
      // A plausible colour distribution alone does not delimit a lesion. Never use the
      // whole frame as a substitute for a missing boundary.
      if (s.detections.isEmpty()) {
        s.rejection = REJECT_NO_ROI;
        return s;
      }
      List<ManualRoi.Box> boxes = new ArrayList<>();
      int index = 1;
      for (WoundDetector.Detection d : s.detections) {
        boxes.add(new ManualRoi.Box(d.x1(), d.y1(), d.x2(), d.y2(), d.confidence(), index++));
      }
      s.boxes = boxes;
      wound = WoundMasks.roiMask(image, s.detections);
      s.roiMask = wound;
      wound = WoundMasks.excludeSurgicalBackground(image, wound);
      Mat background = WoundMasks.backgroundMask(image, wound);
      Mat clean = Cv.and(wound, Cv.not(background));
      if (Cv.countNonZero(clean) > 0.05 * Cv.countNonZero(wound)) {
        wound = clean;
      }
    }
    s.woundMask = wound;
    s.zones = WoundMasks.zones(wound);
    describeRegions(s, masks, wound, image, manual);
    s.woundArea = Cv.countNonZero(wound);
    if (s.woundArea <= 0) {
      s.rejection = REJECT_EMPTY_AREA;
      return s;
    }
    s.segmentation = TissueSegmenter.segment(image, wound, s.zones, s.manualRoi);
    // A geometric region is not evidence of any tissue. Never let the first enum win a 0% tie.
    double best = 0.0;
    for (Tissue t : Tissue.values()) {
      double share = s.segmentation.percentages()[t.ordinal()];
      if (share > best) {
        best = share;
        s.dominantTissue = t;
      }
    }
    if (s.dominantTissue == null) {
      s.rejection = REJECT_UNCLASSIFIED;
    }
    return s;
  }

  /** Builds {@code roi} and {@code rois} as the Python report does. */
  private static void describeRegions(Stages s, List<Mat> masks, Mat wound, Mat image, ManualRoi manual) {
    if (!s.manualRoi) {
      s.roi = regionEntry("automatic", wound, image, manual.summary());
      return;
    }
    List<Map<String, Object>> entries = new ArrayList<>();
    for (int i = 0; i < masks.size(); i++) {
      Map<String, Object> metadata = i < manual.metadataList().size()
          ? manual.metadataList().get(i)
          : i == 0 ? manual.summary() : null;
      entries.add(regionEntry("manual", masks.get(i), image, metadata));
    }
    s.rois = entries;
    if (entries.size() == 1) {
      s.roi = new LinkedHashMap<>(entries.get(0));
    } else {
      Map<String, Object> summary = new LinkedHashMap<>(manual.summary());
      summary.put("selection_count", entries.size());
      List<String> tools = new ArrayList<>();
      for (Map<String, Object> entry : entries) {
        Object tool = entry.get("tool");
        if (tool != null && !String.valueOf(tool).isEmpty()) {
          tools.add(String.valueOf(tool));
        }
      }
      summary.put("tools", tools);
      s.roi = regionEntry("manual", wound, image, summary);
    }
  }

  /** {@code _build_roi_report_entry}. */
  private static Map<String, Object> regionEntry(String source, Mat mask, Mat image, Map<String, Object> metadata) {
    int height = image.rows();
    int width = image.cols();
    int area = Cv.countNonZero(mask);
    Map<String, Object> entry = new LinkedHashMap<>(metadata == null ? Map.of() : metadata);
    entry.put("source", source);
    Object confirmed = entry.get("confirmed");
    entry.put("confirmed", confirmed == null ? source.equals("manual") : truthy(confirmed));
    entry.put("analysis_width", width);
    entry.put("analysis_height", height);
    entry.put("area_px", area);
    entry.put("area_ratio", round(area / (double) Math.max(height * width, 1), 6));
    ManualRoi.Box box = ManualRoi.boxOf(mask, 1);
    if (box != null) {
      int maxX = Math.max(width - 1, 1);
      int maxY = Math.max(height - 1, 1);
      Map<String, Object> bounding = new LinkedHashMap<>();
      bounding.put("x", round(box.x1() / (double) maxX, 6));
      bounding.put("y", round(box.y1() / (double) maxY, 6));
      bounding.put("width", round((box.x2() - box.x1()) / (double) Math.max(width, 1), 6));
      bounding.put("height", round((box.y2() - box.y1()) / (double) Math.max(height, 1), 6));
      entry.put("analysis_bounding_box", bounding);
    }
    return entry;
  }

  private static boolean truthy(Object value) {
    if (value instanceof Boolean b) {
      return b;
    }
    if (value instanceof Number n) {
      return n.doubleValue() != 0;
    }
    return value != null && !String.valueOf(value).isEmpty();
  }

  /** Python's {@code round(x, digits)}: exact binary value, half to even. */
  static double round(double value, int digits) {
    return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
  }

  /** Outline of the wound and one labelled box per region. */
  private static Mat detectionOverlay(Mat image, Mat wound, List<ManualRoi.Box> boxes, boolean manual) {
    Mat overlay = image.clone();
    Scalar colour = manual ? new Scalar(16, 185, 129) : new Scalar(0, 255, 0);
    Imgproc.drawContours(overlay, Cv.externalContours(wound), -1, colour, 2);
    for (ManualRoi.Box box : boxes) {
      // Detector scores are not calibrated probabilities and must not be shown as such.
      String label = manual && boxes.size() > 1 ? "ROI " + box.roiIndex() : manual ? "ROI manual" : "ROI auto";
      Imgproc.rectangle(overlay, new Point(box.x1(), box.y1()), new Point(box.x2(), box.y2()), colour, 2);
      Imgproc.putText(overlay, label, new Point(box.x1(), Math.max(18, box.y1() - 6)),
          Imgproc.FONT_HERSHEY_SIMPLEX, 0.45, colour, 1);
    }
    return overlay;
  }

  static byte[] png(Mat image) {
    MatOfByte buffer = new MatOfByte();
    if (!Imgcodecs.imencode(".png", image, buffer, new MatOfInt(Imgcodecs.IMWRITE_PNG_COMPRESSION, 6))) {
      throw new IllegalStateException("segmentation map could not be encoded");
    }
    return buffer.toArray();
  }

  static byte[] jpeg(Mat image) {
    MatOfByte buffer = new MatOfByte();
    if (!Imgcodecs.imencode(".jpg", image, buffer, new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 88))) {
      throw new IllegalStateException("overlay could not be encoded");
    }
    return buffer.toArray();
  }
}
