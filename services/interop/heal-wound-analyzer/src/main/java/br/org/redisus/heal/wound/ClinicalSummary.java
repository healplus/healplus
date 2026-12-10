package br.org.redisus.heal.wound;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.imgproc.Imgproc;

/** Periwound borders, the written justification and the health score, ported from the Python analyzer. */
final class ClinicalSummary {

  private ClinicalSummary() {}

  /** {@code _analyze_borders}: whitish skin, erythema and edge regularity around the wound. */
  static ClinicalWoundAnalyzer.Border borders(Mat image, Mat wound) {
    Mat hsv = Cv.cvt(image, Imgproc.COLOR_BGR2HSV);
    Mat expanded = Cv.dilate(wound, Cv.ellipse(25));
    int[] peri = Arrays2.u8(Cv.and(expanded, Cv.not(wound)));
    int[] hsvV = Arrays2.u8Interleaved(hsv);
    int count = 0;
    double sumS = 0;
    double sumV = 0;
    int red = 0;
    for (int i = 0; i < peri.length; i++) {
      if (peri[i] == 0) {
        continue;
      }
      count++;
      int hue = hsvV[i * 3];
      int sat = hsvV[i * 3 + 1];
      sumS += sat;
      sumV += hsvV[i * 3 + 2];
      if ((hue < 15 || hue > 165) && sat > 60) {
        red++;
      }
    }
    boolean maceration = count > 100 && sumS / count < 40 && sumV / count > 180;
    boolean inflammation = count > 100 && red / (double) count > 0.3;

    boolean regular = true;
    MatOfPoint largest = null;
    double largestArea = -1;
    for (MatOfPoint contour : Cv.externalContours(wound)) {
      double area = Imgproc.contourArea(contour);
      if (area > largestArea) {
        largest = contour;
        largestArea = area;
      }
    }
    if (largest != null) {
      double perimeter = Imgproc.arcLength(new MatOfPoint2f(largest.toArray()), true);
      if (largestArea > 0) {
        regular = 4 * Math.PI * largestArea / (perimeter * perimeter) > 0.4;
      }
    }

    List<String> parts = new ArrayList<>();
    if (maceration) {
      parts.add("Maceração perilesional presente (pele esbranquiçada)");
    }
    if (inflammation) {
      parts.add("Sinais de inflamação perilesional (eritema)");
    }
    if (!regular) {
      parts.add("Bordas irregulares/anfractuosas");
    }
    if (parts.isEmpty()) {
      parts.add("Bordas sem alterações significativas");
    }
    return new ClinicalWoundAnalyzer.Border(maceration, inflammation, regular, String.join("; ", parts) + ".");
  }

  /** {@code _build_justification}: text for the dominant tissue plus the relevant secondary ones. */
  static String justification(ClinicalWoundAnalyzer.Tissue dominant, double[] pcts) {
    StringBuilder text = new StringBuilder("Classificação principal: ")
        .append(dominant.displayName()).append(" (").append(oneDecimal(pcts[dominant.ordinal()])).append("%).");
    String detail = switch (dominant) {
      case NECROSIS -> "Presença predominante de tecido escurecido (preto/marrom) aderido ao leito, "
          + "consistente com necrose de coagulação. A coloração escura e a textura "
          + "endurecida são características de morte celular por isquemia.";
      case SLOUGH -> "Presença predominante de tecido amarelado/esbranquiçado aderido ao leito, "
          + "característico de esfacelo (fibrina). A consistência viscosa e a coloração "
          + "indicam acúmulo de fibrina, leucócitos e restos celulares.";
      case GRANULATION -> "Presença predominante de tecido vermelho vivo/brilhante com aspecto granulado, "
          + "indicando processo de cicatrização ativo (fase proliferativa). "
          + "O leito apresenta neovascularização compatível com tecido de granulação saudável.";
      case EPITHELIALIZATION -> "Presença predominante de tecido rosa claro/translúcido avançando das bordas, "
          + "indicando epitelização em curso (fase de maturação). A migração de "
          + "queratinócitos sugere evolução favorável da cicatrização.";
    };
    text.append(' ').append(detail);

    // Python orders by descending percentage; ties keep the clinical priority order.
    List<ClinicalWoundAnalyzer.Tissue> order = new ArrayList<>(List.of(ClinicalWoundAnalyzer.Tissue.values()));
    order.sort(Comparator.comparingDouble((ClinicalWoundAnalyzer.Tissue t) -> -pcts[t.ordinal()]));
    List<String> secondaries = new ArrayList<>();
    for (ClinicalWoundAnalyzer.Tissue tissue : order) {
      if (tissue != dominant && pcts[tissue.ordinal()] > 5) {
        secondaries.add(tissue.displayName() + " (" + oneDecimal(pcts[tissue.ordinal()]) + "%)");
      }
    }
    if (!secondaries.isEmpty()) {
      text.append(" Tecidos secundários: ").append(String.join(", ", secondaries)).append('.');
    }
    return text.toString();
  }

  /** Python's {@code f"{x:.1f}"}: exact binary value rounded half to even. */
  static String oneDecimal(double value) {
    return new BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).toPlainString();
  }

  /** {@code _compute_health_score}: reparative against devitalised tissue, 0 to 100. */
  static double healthScore(double[] pcts) {
    double necrosis = Math.max(0.0, pcts[ClinicalWoundAnalyzer.Tissue.NECROSIS.ordinal()]);
    double slough = Math.max(0.0, pcts[ClinicalWoundAnalyzer.Tissue.SLOUGH.ordinal()]);
    double granulation = Math.max(0.0, pcts[ClinicalWoundAnalyzer.Tissue.GRANULATION.ordinal()]);
    double epithelial = Math.max(0.0, pcts[ClinicalWoundAnalyzer.Tissue.EPITHELIALIZATION.ordinal()]);
    double classified = granulation + epithelial + slough + necrosis;
    if (classified < 5.0) {
      return 45.0;
    }
    double unclassified = Math.max(0.0, 100.0 - classified);
    double reparative = granulation + 1.15 * epithelial;
    double devitalised = 1.35 * necrosis + 0.85 * slough;
    double score = 55.0 + 0.55 * (reparative - devitalised) - 0.20 * unclassified;
    return Math.max(0.0, Math.min(100.0, score));
  }
}
