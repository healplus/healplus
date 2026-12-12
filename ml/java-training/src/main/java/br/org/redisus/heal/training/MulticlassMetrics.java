package br.org.redisus.heal.training;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Confusion matrix and class metrics for integer segmentation labels; 255 is ignored by default.
 */
final class MulticlassMetrics {
  private MulticlassMetrics() {}

  static long[][] confusion(int[] predictions, int[] targets, int classes) {
    return confusion(predictions, targets, classes, 255);
  }

  static long[][] confusion(int[] predictions, int[] targets, int classes, int ignoreIndex) {
    if (predictions == null
        || targets == null
        || predictions.length != targets.length
        || classes < 2)
      throw new IllegalArgumentException("Predições, alvos e número de classes inválidos.");
    long[][] matrix = new long[classes][classes];
    for (int i = 0; i < targets.length; i++) {
      int target = targets[i];
      if (target == ignoreIndex) continue;
      if (target < 0 || target >= classes || predictions[i] < 0 || predictions[i] >= classes)
        throw new IllegalArgumentException("Rótulo fora do intervalo de classes.");
      matrix[target][predictions[i]]++;
    }
    return matrix;
  }

  static Map<String, Object> calculate(long[][] matrix) {
    return calculate(matrix, 0);
  }

  static Map<String, Object> calculate(long[][] m, int background) {
    int n = m == null ? 0 : m.length;
    if (n < 2 || background < 0 || background >= n)
      throw new IllegalArgumentException("Matriz ou classe de fundo inválida.");
    long total = 0;
    long[] row = new long[n], col = new long[n];
    for (int i = 0; i < n; i++) {
      if (m[i] == null || m[i].length != n)
        throw new IllegalArgumentException("A matriz deve ser quadrada.");
      for (int j = 0; j < n; j++) {
        if (m[i][j] < 0) throw new IllegalArgumentException("Contagens negativas.");
        row[i] += m[i][j];
        col[j] += m[i][j];
        total += m[i][j];
      }
    }
    double[] dice = new double[n],
        iou = new double[n],
        precision = new double[n],
        recall = new double[n],
        specificity = new double[n];
    double weighted = 0, macroD = 0, macroI = 0, fgD = 0, fgI = 0;
    int foreground = n - 1;
    for (int i = 0; i < n; i++) {
      double tp = m[i][i], fp = col[i] - tp, fn = row[i] - tp, tn = total - tp - fp - fn;
      dice[i] = ratio(2 * tp, 2 * tp + fp + fn);
      iou[i] = ratio(tp, tp + fp + fn);
      precision[i] = ratio(tp, tp + fp);
      recall[i] = ratio(tp, tp + fn);
      specificity[i] = ratio(tn, tn + fp);
      weighted += total == 0 ? 0 : dice[i] * row[i] / total;
      macroD += dice[i];
      macroI += iou[i];
      if (i != background) {
        fgD += dice[i];
        fgI += iou[i];
      }
    }
    var result = new LinkedHashMap<String, Object>();
    result.put("confusion_matrix", m);
    result.put("dice_per_class", dice);
    result.put("iou_per_class", iou);
    result.put("precision_per_class", precision);
    result.put("recall_per_class", recall);
    result.put("specificity_per_class", specificity);
    result.put("f1_per_class", dice);
    result.put("weighted_dice", weighted);
    result.put("macro_dice_with_background", macroD / n);
    result.put("macro_iou_with_background", macroI / n);
    result.put("macro_dice_without_background", fgD / foreground);
    result.put("macro_iou_without_background", fgI / foreground);
    return result;
  }

  private static double ratio(double a, double b) {
    return b == 0 ? 0 : a / b;
  }
}
