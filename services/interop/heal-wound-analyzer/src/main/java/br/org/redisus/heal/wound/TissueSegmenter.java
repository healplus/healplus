package br.org.redisus.heal.wound;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.imgproc.CLAHE;
import org.opencv.imgproc.Imgproc;

/**
 * Tissue segmentation of {@code _segment_clinical_v3}: colour ranges in HSV and LAB, healthy-skin
 * exclusion calibrated on the periwound, spatial zones, adaptive thresholds and texture, then
 * clinical priority (necrosis, slough, granulation, epithelialization).
 *
 * <p>Element-wise arithmetic follows NumPy's float32 rules: signals are computed in {@code float}
 * and Python-float thresholds are rounded to {@code float} before comparison.
 */
final class TissueSegmenter {

  static final int NECROSIS = 0;
  static final int SLOUGH = 1;
  static final int GRANULATION = 2;
  static final int EPITHELIALIZATION = 3;

  /**
   * Percentages over the wound area, the colour segmentation map (BGR), the wound overlaid on the
   * image and the trace of how the percentages were obtained.
   */
  record Segmentation(double[] percentages, Mat segmentationMap, String fitzpatrick, Mat overlay, Map<String, Object> trace) {}

  /** Python's {@code CLINICAL_HSV_RANGES}, in priority order. */
  private static final int[][][][] HSV_RANGES = {
      {{{0, 0, 0}, {80, 255, 40}}, {{140, 0, 0}, {180, 255, 40}}, {{5, 25, 15}, {25, 200, 60}},
          {{0, 5, 5}, {180, 30, 50}}, {{8, 15, 20}, {30, 120, 65}}},
      {{{18, 60, 140}, {35, 255, 255}}, {{0, 0, 195}, {30, 55, 255}}, {{15, 20, 130}, {35, 90, 210}},
          {{30, 40, 130}, {45, 180, 230}}, {{12, 15, 150}, {25, 80, 230}}, {{30, 18, 80}, {72, 135, 185}},
          {{32, 10, 68}, {82, 95, 170}}},
      {{{0, 130, 90}, {10, 255, 255}}, {{165, 130, 90}, {180, 255, 255}}, {{0, 100, 110}, {8, 220, 255}},
          {{170, 100, 110}, {180, 220, 255}}, {{0, 110, 60}, {10, 255, 150}}, {{162, 110, 60}, {180, 255, 150}}},
      {{{0, 15, 190}, {10, 50, 255}}, {{165, 15, 190}, {180, 50, 255}}, {{0, 8, 210}, {8, 35, 255}},
          {{168, 8, 210}, {180, 35, 255}}},
  };

  /** Python's {@code CLINICAL_LAB_RANGES} (OpenCV 8-bit LAB). */
  private static final int[][][][] LAB_RANGES = {
      {{{0, 100, 100}, {45, 150, 150}}, {{10, 128, 120}, {55, 165, 165}}, {{5, 120, 105}, {40, 145, 135}}},
      {{{150, 110, 150}, {240, 140, 200}}, {{170, 118, 135}, {250, 135, 165}}, {{105, 112, 134}, {175, 132, 155}},
          {{90, 110, 130}, {160, 128, 148}}},
      {{{40, 150, 115}, {180, 220, 165}}, {{25, 145, 110}, {100, 200, 150}}},
      {{{175, 130, 120}, {240, 150, 140}}},
  };

  private static final int[][][] DRAPE = {
      {{90, 30, 20}, {130, 255, 255}}, {{55, 60, 35}, {95, 255, 255}}, {{0, 0, 40}, {180, 22, 170}}};
  private static final int[][][] SKIN_SAMPLE_DRAPE = {
      {{90, 30, 20}, {130, 255, 255}}, {{55, 60, 35}, {95, 255, 255}}, {{0, 0, 0}, {180, 20, 100}}};

  /** BGR colours of the map: uncertain wound bed, then each tissue. */
  static final double[] UNCLASSIFIED_BGR = {145, 92, 48};
  static final double[][] TISSUE_BGR = {{30, 30, 60}, {80, 220, 220}, {60, 60, 220}, {200, 180, 255}};

  private TissueSegmenter() {}

  record SkinTone(double l, double a, double b, String fitzpatrick) {}

  static SkinTone skinTone(Mat bgr, Mat woundMask) {
    Mat inner = Cv.dilate(woundMask, Cv.ellipse(31));
    Mat outer = Cv.dilate(woundMask, Cv.ellipse(81));
    Mat sample = Cv.and(Cv.and(outer, Cv.not(inner)), Cv.not(Cv.inRanges(Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV), SKIN_SAMPLE_DRAPE)));
    int[] mask = Arrays2.u8(sample);
    int count = Arrays2.count(mask);
    if (count < 50) {
      return new SkinTone(140.0, 128.0, 128.0, "III");
    }
    int[] lab = Arrays2.u8Interleaved(Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab));
    double l = Arrays2.median(Arrays2.select(Arrays2.channel(lab, 3, 0), mask));
    double a = Arrays2.median(Arrays2.select(Arrays2.channel(lab, 3, 1), mask));
    double b = Arrays2.median(Arrays2.select(Arrays2.channel(lab, 3, 2), mask));
    String fitz = l > 180 ? "I-II" : l > 150 ? "III" : l > 110 ? "IV" : l > 70 ? "V" : "VI";
    return new SkinTone(l, a, b, fitz);
  }

  /**
   * With a manual ROI the wound bed is authoritative: grey and olive tones inside it can be slough
   * or necrosis, so the chromatic drape exclusion applies only to an automatically detected ROI.
   */
  static Segmentation segment(Mat image, Mat wound, WoundMasks.Zones zones, boolean manualRoi) {
    int h = image.rows();
    int w = image.cols();
    int n = h * w;
    SkinTone skin = skinTone(image, wound);
    boolean darkSkin = skin.fitzpatrick().equals("V") || skin.fitzpatrick().equals("VI");
    boolean mediumSkin = skin.fitzpatrick().equals("IV") || skin.fitzpatrick().equals("V");

    Mat denoised = new Mat();
    Imgproc.bilateralFilter(image, denoised, 9, 50, 50);
    Mat labClahe = Cv.cvt(denoised, Imgproc.COLOR_BGR2Lab);
    List<Mat> planes = new ArrayList<>();
    Core.split(labClahe, planes);
    planes.set(0, clahe(planes.get(0), 3.0));
    planes.set(1, clahe(planes.get(1), 1.5));
    Core.merge(planes, labClahe);
    Mat norm = Cv.cvt(labClahe, Imgproc.COLOR_Lab2BGR);

    Mat roiImage = Cv.masked(norm, wound);
    Mat hsv = Cv.cvt(roiImage, Imgproc.COLOR_BGR2HSV);
    Mat lab = Cv.cvt(roiImage, Imgproc.COLOR_BGR2Lab);
    Mat ks = Cv.ellipse(3);
    Mat km = Cv.ellipse(5);
    Mat kl = Cv.ellipse(9);

    Mat[] masks = new Mat[4];
    for (int t = 0; t < 4; t++) {
      Mat hsvMask = colourMask(hsv, HSV_RANGES[t], wound, ks, km);
      Mat labMask = colourMask(lab, LAB_RANGES[t], wound, ks, km);
      int[] hv = Arrays2.u8(hsvMask);
      int[] lv = Arrays2.u8(labMask);
      int[] fused = new int[n];
      for (int i = 0; i < n; i++) {
        float combined = hv[i] * 0.6f + lv[i] * 0.4f;
        fused[i] = combined > 90 ? 255 : 0;
      }
      Mat m = Cv.morph(Arrays2.matU8(fused, h, w), Imgproc.MORPH_OPEN, ks);
      m = Cv.morph(m, Imgproc.MORPH_CLOSE, kl);
      masks[t] = Cv.and(m, wound);
    }

    // Healthy-skin exclusion, with narrow tolerances around the periwound colour.
    int lTol = darkSkin ? 18 : mediumSkin ? 15 : 12;
    int abTol = darkSkin ? 10 : mediumSkin ? 8 : 7;
    double[] skinLower = {(int) Math.max(0, skin.l() - lTol), (int) Math.max(0, skin.a() - abTol), (int) Math.max(0, skin.b() - abTol)};
    double[] skinUpper = {(int) Math.min(255, skin.l() + lTol), (int) Math.min(255, skin.a() + abTol), (int) Math.min(255, skin.b() + abTol)};
    Mat skinExclude = Cv.and(Cv.inRange(Cv.cvt(norm, Imgproc.COLOR_BGR2Lab), skinLower, skinUpper), wound);
    Mat grayNorm = Cv.cvt(norm, Imgproc.COLOR_BGR2GRAY);
    float[] skinVar = WoundMasks.localVariance(grayNorm, 11, true);
    int[] smooth = new int[n];
    for (int i = 0; i < n; i++) {
      smooth[i] = skinVar[i] > 50 && skinVar[i] < 400 ? 255 : 0;
    }
    skinExclude = Cv.and(skinExclude, Arrays2.matU8(smooth, h, w));
    Mat kSkin = Cv.ellipse(5);
    skinExclude = Cv.morph(skinExclude, Imgproc.MORPH_CLOSE, kSkin);
    skinExclude = Cv.morph(skinExclude, Imgproc.MORPH_OPEN, kSkin);
    masks[NECROSIS] = Cv.and(masks[NECROSIS], Cv.not(skinExclude));

    int[] core = Arrays2.u8(zones.core());
    int[] peripheral = Arrays2.u8(zones.peripheral());
    int[] woundV = Arrays2.u8(wound);
    int[] skinV = Arrays2.u8(skinExclude);
    int[] grayRoi = Arrays2.u8(Cv.cvt(Cv.masked(norm, wound), Imgproc.COLOR_BGR2GRAY));

    float peripheralWeight = darkSkin ? 0.45f : mediumSkin ? 0.5f : 0.6f;
    int necroThreshold = darkSkin ? 100 : mediumSkin ? 90 : 80;
    int[] necro = Arrays2.u8(masks[NECROSIS]);
    int[] slough = Arrays2.u8(masks[SLOUGH]);
    int[] necroOut = new int[n];
    int[] sloughOut = new int[n];
    for (int i = 0; i < n; i++) {
      float spatial = peripheral[i] > 0 ? peripheralWeight : core[i] > 0 ? 1.0f : 0f;
      float boost = grayRoi[i] < 45 && skinV[i] == 0 && woundV[i] > 0 ? 0.8f : 0f;
      spatial = Math.max(spatial, boost);
      necroOut[i] = necro[i] * spatial > necroThreshold && woundV[i] > 0 ? 255 : 0;
      float sloughBias = peripheral[i] > 0 ? 0.5f : core[i] > 0 ? 1.0f : 0f;
      sloughOut[i] = slough[i] * sloughBias > 100 && woundV[i] > 0 ? 255 : 0;
    }
    masks[NECROSIS] = Arrays2.matU8(necroOut, h, w);
    masks[SLOUGH] = Arrays2.matU8(sloughOut, h, w);

    Mat epiGradient = epithelializationGradient(norm, wound, zones.peripheral(), zones.outerRing());
    Mat epiColour = Cv.and(masks[EPITHELIALIZATION], zones.peripheral());
    masks[EPITHELIALIZATION] = Cv.and(Cv.or(epiColour, epiGradient), zones.peripheral());

    float[] localVar = WoundMasks.localVariance(grayNorm, 15, true);
    Mat notDrape = manualRoi
        ? new Mat(h, w, CvType.CV_8UC1, new org.opencv.core.Scalar(255))
        : Cv.not(Cv.inRanges(Cv.cvt(image, Imgproc.COLOR_BGR2HSV), DRAPE));

    double[] thresholds = new double[THRESHOLD_KEYS.length];
    Mat[] adaptive = adaptiveMasks(norm, hsv, lab, wound, zones, skinExclude, notDrape, localVar, ks, km, thresholds);
    int[] adaptivePixels = new int[4];
    for (int t = 0; t < 4; t++) {
      adaptivePixels[t] = Cv.countNonZero(adaptive[t]);
    }
    for (int t = 0; t < 4; t++) {
      masks[t] = Cv.and(Cv.or(masks[t], adaptive[t]), notDrape);
    }

    // Luminance and texture reinforcement, protected against residual background and skin.
    int[] gray = Arrays2.u8(grayNorm);
    int[] notDrapeV = Arrays2.u8(notDrape);
    int[] labCheck = Arrays2.u8Interleaved(Cv.cvt(image, Imgproc.COLOR_BGR2Lab));
    int[] normV = Arrays2.u8Interleaved(norm);
    int[] necroNow = Arrays2.u8(masks[NECROSIS]);
    int[] gran = Arrays2.u8(masks[GRANULATION]);
    for (int i = 0; i < n; i++) {
      float a = labCheck[i * 3 + 1] - 128f;
      float b = labCheck[i * 3 + 2] - 128f;
      float chroma = (float) Math.sqrt(a * a + b * b);
      boolean residualBackground = localVar[i] < 10 && chroma < 6 && gray[i] < 15;
      boolean inWound = woundV[i] > 0;
      boolean usable = notDrapeV[i] > 0 && skinV[i] == 0 && !residualBackground;
      boolean veryDark = gray[i] < 45 && inWound && usable;
      boolean textureDark = gray[i] < 55 && inWound && usable && localVar[i] < 200 && (core[i] > 0 || peripheral[i] > 0);
      if (veryDark || textureDark) {
        necroNow[i] = 255;
      }
    }
    for (int i = 0; i < n; i++) {
      boolean redDominant = normV[i * 3 + 2] - normV[i * 3 + 1] > 40;
      if (redDominant && woundV[i] > 0 && localVar[i] > 500 && necroNow[i] == 0) {
        gran[i] = 255;
      }
    }
    masks[NECROSIS] = Arrays2.matU8(necroNow, h, w);
    masks[GRANULATION] = Arrays2.matU8(gran, h, w);

    Mat used = Cv.zeros(h, w);
    for (int t = 0; t < 4; t++) {
      masks[t] = Cv.and(masks[t], Cv.not(used));
      used = Cv.or(used, masks[t]);
    }

    int total = Math.max(Cv.countNonZero(wound), 1);
    double[] pcts = new double[4];
    for (int t = 0; t < 4; t++) {
      pcts[t] = Cv.countNonZero(masks[t]) / (double) total * 100;
    }

    Mat map = Mat.zeros(h, w, CvType.CV_8UC3);
    map.setTo(new org.opencv.core.Scalar(UNCLASSIFIED_BGR), wound);
    for (int t = 0; t < 4; t++) {
      map.setTo(new org.opencv.core.Scalar(TISSUE_BGR[t]), masks[t]);
    }

    // Wound bed blended over the photo, wound outline in green and core zone outline in light blue.
    Mat overlay = image.clone();
    Mat blended = new Mat();
    Core.addWeighted(map, 0.45, image, 0.55, 0, blended);
    blended.copyTo(overlay, wound);
    Imgproc.drawContours(overlay, Cv.externalContours(wound), -1, new org.opencv.core.Scalar(0, 255, 0), 2);
    Imgproc.drawContours(overlay, Cv.externalContours(zones.core()), -1, new org.opencv.core.Scalar(255, 200, 100), 1);

    return new Segmentation(pcts, map, skin.fitzpatrick(), overlay, trace(pcts, thresholds, adaptivePixels));
  }

  private static final String[] THRESHOLD_KEYS = {
      "dark_l", "dark_v", "red_a", "yellow_b", "low_texture", "high_texture", "sat_soft", "pink_l"};
  private static final String[] TISSUE_KEYS = {"necrosis", "slough", "granulation", "epithelialization"};

  /** Python's rounding: the exact binary value, rounded half to even. */
  static double round2(double value) {
    return new BigDecimal(value).setScale(2, RoundingMode.HALF_EVEN).doubleValue();
  }

  private static Map<String, Object> trace(double[] pcts, double[] thresholds, int[] adaptivePixels) {
    double coverage = Math.min(pcts[0] + pcts[1] + pcts[2] + pcts[3], 100.0);
    Map<String, Object> trace = new LinkedHashMap<>();
    trace.put("coverage_pct", round2(coverage));
    trace.put("unclassified_pct", round2(Math.max(0.0, 100.0 - coverage)));
    Map<String, Object> finals = new LinkedHashMap<>();
    Map<String, Object> pixels = new LinkedHashMap<>();
    for (int t = 0; t < 4; t++) {
      finals.put(TISSUE_KEYS[t], round2(pcts[t]));
      pixels.put(TISSUE_KEYS[t], adaptivePixels[t]);
    }
    trace.put("final_tissue_percentages", finals);
    boolean adaptive = !Double.isNaN(thresholds[0]);
    trace.put("criteria", adaptive ? CRITERIA : List.of("ROI pequena: sem reforco adaptativo de cores."));
    Map<String, Object> limits = new LinkedHashMap<>();
    if (adaptive) {
      for (int i = 0; i < THRESHOLD_KEYS.length; i++) {
        limits.put(THRESHOLD_KEYS[i], round2(thresholds[i]));
      }
    }
    trace.put("adaptive_thresholds", limits);
    if (adaptive) {
      trace.put("adaptive_pixels", pixels);
    }
    return trace;
  }

  private static final List<String> CRITERIA = List.of(
      "Granulacao: vermelho relativo + a* alto + textura mais vascular dentro do leito.",
      "Esfacelo: amarelo/branco + brilho intermediario + textura menos vascular.",
      "Esfacelo oliva/acinzentado: tons amarelo-esverdeados ou cinza-oliva ainda contam como tecido desvitalizado.",
      "Necrose: baixa luminosidade + tons castanho/oliva escuros + exclusao de pele saudavel.",
      "Epitelizacao: rosa claro + baixa textura + restrita a borda interna da ferida.");

  private static Mat clahe(Mat plane, double clip) {
    CLAHE clahe = Imgproc.createCLAHE(clip, new org.opencv.core.Size(8, 8));
    Mat out = new Mat();
    clahe.apply(plane, out);
    return out;
  }

  private static Mat colourMask(Mat space, int[][][] ranges, Mat wound, Mat ks, Mat km) {
    Mat m = Cv.and(Cv.inRanges(space, ranges), wound);
    m = Cv.morph(m, Imgproc.MORPH_OPEN, ks);
    return Cv.morph(m, Imgproc.MORPH_CLOSE, km);
  }

  /** {@code _detect_epithelialization_gradient}: pink colour plus smooth surface or border proximity. */
  static Mat epithelializationGradient(Mat bgr, Mat wound, Mat peripheral, Mat outerRing) {
    int h = bgr.rows();
    int w = bgr.cols();
    int n = h * w;
    Mat epiRoi = Cv.or(peripheral, outerRing);
    Mat colour = Cv.or(Cv.inRanges(Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV), HSV_RANGES[EPITHELIALIZATION]),
        Cv.inRanges(Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab), LAB_RANGES[EPITHELIALIZATION]));
    int[] colourV = Arrays2.u8(Cv.and(colour, epiRoi));

    Mat smooth = Cv.gaussian(Cv.cvt(bgr, Imgproc.COLOR_BGR2GRAY), 5, 0);
    Mat gx = new Mat();
    Mat gy = new Mat();
    Imgproc.Scharr(smooth, gx, CvType.CV_64F, 1, 0);
    Imgproc.Scharr(smooth, gy, CvType.CV_64F, 0, 1);
    double[] dx = Arrays2.f64(gx);
    double[] dy = Arrays2.f64(gy);
    double[] magnitude = new double[n];
    for (int i = 0; i < n; i++) {
      magnitude[i] = Math.sqrt(dx[i] * dx[i] + dy[i] * dy[i]);
    }
    Mat normalized = new Mat();
    Core.normalize(Arrays2.matF64(magnitude, h, w), normalized, 0, 255, Core.NORM_MINMAX);
    double[] normValues = Arrays2.f64(normalized);
    int[] grad = new int[n];
    for (int i = 0; i < n; i++) {
      grad[i] = (int) normValues[i];
    }
    int[] roi = Arrays2.u8(epiRoi);
    int[] periGrads = Arrays2.select(grad, roi);
    double threshold = periGrads.length > 50 ? Arrays2.percentile(periGrads, 40) : 30;

    Mat dist = new Mat();
    Imgproc.distanceTransform(wound, dist, Imgproc.DIST_L2, 5);
    float[] d = Arrays2.f32(dist);
    float maxDist = Arrays2.max(d);
    float denom = maxDist > 0 ? maxDist : 1.0f;

    int[] out = new int[n];
    for (int i = 0; i < n; i++) {
      if (roi[i] == 0) {
        continue;
      }
      float weight = 1.0f - d[i] / denom;
      boolean borderStrong = (int) (weight * 255f) > 200;
      boolean lowGradient = grad[i] < threshold;
      float score = (colourV[i] / 255.0f) * 0.50f + (lowGradient ? 0.25f : 0f) + (borderStrong ? 0.25f : 0f);
      out[i] = score > 0.70f ? 255 : 0;
    }
    Mat kernel = Cv.ellipse(7);
    Mat mask = Cv.morph(Arrays2.matU8(out, h, w), Imgproc.MORPH_OPEN, kernel);
    return Cv.morph(mask, Imgproc.MORPH_CLOSE, kernel);
  }

  private static float safePercentile(float[] values, double q, double fallback) {
    int finite = 0;
    for (float v : values) {
      if (Float.isFinite(v)) {
        finite++;
      }
    }
    if (finite < 32) {
      return (float) fallback;
    }
    float[] kept = new float[finite];
    int k = 0;
    for (float v : values) {
      if (Float.isFinite(v)) {
        kept[k++] = v;
      }
    }
    return Arrays2.percentile(kept, q);
  }

  /** {@code _build_adaptive_tissue_masks}: thresholds from the wound's own colour distribution. */
  private static Mat[] adaptiveMasks(Mat norm, Mat hsv, Mat lab, Mat wound, WoundMasks.Zones zones, Mat skinExclude,
      Mat notDrape, float[] localVar, Mat ks, Mat km, double[] thresholdsOut) {
    int h = wound.rows();
    int w = wound.cols();
    int n = h * w;
    Mat[] out = new Mat[4];
    int[] roi = Arrays2.u8(wound);
    if (Arrays2.count(roi) < 80) {
      Arrays.fill(thresholdsOut, Double.NaN);
      for (int t = 0; t < 4; t++) {
        out[t] = Cv.zeros(h, w);
      }
      return out;
    }
    int[] bgr = Arrays2.u8Interleaved(norm);
    int[] hsvV = Arrays2.u8Interleaved(hsv);
    int[] labV = Arrays2.u8Interleaved(lab);
    float[] blue = new float[n];
    float[] green = new float[n];
    float[] red = new float[n];
    float[] hue = new float[n];
    float[] sat = new float[n];
    float[] val = new float[n];
    float[] light = new float[n];
    float[] aCh = new float[n];
    float[] bCh = new float[n];
    float[] redExcess = new float[n];
    float[] redGap = new float[n];
    float[] yellow = new float[n];
    float[] darkSignal = new float[n];
    float[] pink = new float[n];
    for (int i = 0; i < n; i++) {
      blue[i] = bgr[i * 3];
      green[i] = bgr[i * 3 + 1];
      red[i] = bgr[i * 3 + 2];
      hue[i] = hsvV[i * 3];
      sat[i] = hsvV[i * 3 + 1];
      val[i] = hsvV[i * 3 + 2];
      light[i] = labV[i * 3];
      aCh[i] = labV[i * 3 + 1];
      bCh[i] = labV[i * 3 + 2];
      redExcess[i] = red[i] - Math.max(green[i], blue[i]);
      redGap[i] = red[i] - green[i];
      yellow[i] = (bCh[i] - 128.0f) + 0.35f * (green[i] - blue[i]);
      darkSignal[i] = 0.70f * (255.0f - light[i]) + 0.30f * (255.0f - val[i]);
      pink[i] = 0.45f * (aCh[i] - 128.0f) + 0.35f * (light[i] - 160.0f) - 0.20f * Math.max(sat[i] - 110.0f, 0.0f);
    }
    int[] border = Arrays2.u8(zones.peripheral());
    double lowTexture = safePercentile(Arrays2.select(localVar, roi), 45, 220.0);
    double highTexture = safePercentile(Arrays2.select(localVar, roi), 62, 520.0);
    double darkL = Math.min(108.0, safePercentile(Arrays2.select(light, roi), 28, 82.0));
    double darkV = Math.min(95.0, safePercentile(Arrays2.select(val, roi), 25, 72.0) + 6.0);
    double redA = Math.max(144.0, safePercentile(Arrays2.select(aCh, roi), 60, 146.0));
    double redGapThr = Math.max(20.0, safePercentile(Arrays2.select(redGap, roi), 58, 22.0));
    double redExcessThr = Math.max(14.0, safePercentile(Arrays2.select(redExcess, roi), 55, 18.0));
    double yellowB = Math.max(142.0, safePercentile(Arrays2.select(bCh, roi), 60, 145.0));
    double yellowSig = Math.max(16.0, safePercentile(Arrays2.select(yellow, roi), 60, 18.0));
    double lightL = Math.max(105.0, safePercentile(Arrays2.select(light, roi), 40, 118.0));
    double satSoft = Math.max(55.0, Math.min(125.0, safePercentile(Arrays2.select(sat, roi), 56, 95.0) + 10.0));
    double pinkL = Math.max(165.0, safePercentile(Arrays2.select(light, roi), 66, 170.0));
    double pinkSig = safePercentile(Arrays2.select(pink, border), 55, 6.0);
    double darkSig = safePercentile(Arrays2.select(darkSignal, roi), 72, 120.0);

    double[] reported = {darkL, darkV, redA, yellowB, lowTexture, highTexture, satSoft, pinkL};
    System.arraycopy(reported, 0, thresholdsOut, 0, reported.length);

    // NumPy compares float32 arrays with Python floats in float32.
    float fDarkL = (float) darkL;
    float fDarkV = (float) darkV;
    float fDarkSig = (float) darkSig;
    float fHue8 = 8.0f;
    float fYellow08 = (float) (yellowSig * 0.8);
    float fRedA4 = (float) (redA + 4.0);
    float fRedExcess8 = (float) (redExcessThr + 8.0);
    float fDarkL4 = (float) (darkL - 4.0);
    float fLowTex90 = (float) (lowTexture + 90.0);
    float fYellowB = (float) yellowB;
    float fYellowSig = (float) yellowSig;
    float fSatSoft = (float) satSoft;
    float fLightL = (float) lightL;
    float fSatSoft28 = (float) (satSoft + 28.0);
    float fValMin = (float) Math.max(68.0, darkV - 6.0);
    float fLightMin = (float) Math.max(92.0, lightL - 18.0);
    float fLightL16 = (float) (lightL - 16.0);
    float fRedExcess20 = (float) (redExcessThr + 20.0);
    float fHighTex180 = (float) (highTexture + 180.0);
    float fRedA = (float) redA;
    float fRedExcess = (float) redExcessThr;
    float fRedGap = (float) redGapThr;
    float fHighTex = (float) highTexture;
    float fYellowSig8 = (float) (yellowSig + 8.0);
    float fPinkL = (float) pinkL;
    float fPinkSig = (float) pinkSig;

    int[] notDrapeV = Arrays2.u8(notDrape);
    int[] skinV = Arrays2.u8(skinExclude);
    int[] core = Arrays2.u8(zones.core());
    boolean[][] raw = new boolean[4][n];
    for (int i = 0; i < n; i++) {
      boolean baseRoi = roi[i] > 0 && notDrapeV[i] > 0;
      if (!baseRoi) {
        continue;
      }
      boolean notSkin = skinV[i] == 0;
      boolean inner = core[i] > 0 || border[i] > 0;
      boolean darkCandidate = light[i] <= fDarkL || val[i] <= fDarkV || darkSignal[i] >= fDarkSig;
      boolean brownOrOlive = (hue[i] >= fHue8 && hue[i] <= 55.0f && sat[i] >= 20.0f)
          || (yellow[i] >= fYellow08 && aCh[i] <= fRedA4);
      boolean neutralDark = Math.abs(aCh[i] - 128.0f) <= 20.0f && Math.abs(bCh[i] - 128.0f) <= 26.0f;
      boolean antiRedBias = redExcess[i] <= fRedExcess8 || light[i] < fDarkL4;
      raw[NECROSIS][i] = inner && notSkin && darkCandidate && antiRedBias
          && (brownOrOlive || neutralDark || localVar[i] <= fLowTex90);

      boolean yellowish = bCh[i] >= fYellowB || yellow[i] >= fYellowSig;
      boolean offWhite = sat[i] <= fSatSoft && light[i] >= fLightL;
      boolean oliveSlough = hue[i] >= 30.0f && hue[i] <= 78.0f && sat[i] >= 12.0f && sat[i] <= fSatSoft28
          && val[i] >= fValMin && light[i] >= fLightMin && green[i] >= blue[i] + 2.0f && red[i] >= blue[i] - 8.0f;
      raw[SLOUGH][i] = inner && !darkCandidate && (yellowish || offWhite || oliveSlough)
          && (light[i] >= fLightL16 || oliveSlough) && redExcess[i] < fRedExcess20 && localVar[i] <= fHighTex180;

      boolean reddish = aCh[i] >= fRedA && (redExcess[i] >= fRedExcess || redGap[i] >= fRedGap);
      raw[GRANULATION][i] = reddish && !darkCandidate && (localVar[i] >= fHighTex || sat[i] >= fSatSoft)
          && yellow[i] < fYellowSig8;

      boolean pinkish = light[i] >= fPinkL && aCh[i] >= 132.0f && sat[i] <= fSatSoft && val[i] >= fLightL;
      raw[EPITHELIALIZATION][i] = border[i] > 0 && pinkish && localVar[i] <= fHighTex && pink[i] >= fPinkSig;
    }
    for (int t = 0; t < 4; t++) {
      Mat m = Cv.morph(Arrays2.matU8(Arrays2.toMask(raw[t]), h, w), Imgproc.MORPH_OPEN, ks);
      out[t] = Cv.morph(m, Imgproc.MORPH_CLOSE, km);
    }
    return out;
  }
}
