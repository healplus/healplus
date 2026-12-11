package br.org.redisus.heal.training;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

final class SegmentationMetrics {
  private final Map<String, Counts> byThreshold = new LinkedHashMap<>();

  SegmentationMetrics(boolean validation) {
    for (int threshold = validation ? 20 : 50; threshold <= (validation ? 90 : 50); threshold += 5) {
      String label = String.format(Locale.ROOT, "%.2f", threshold / 100.0);
      byThreshold.put(label, new Counts(threshold / 100f));
    }
  }

  void add(float[] probabilities, float[] labels, int samples) {
    int pixels = labels.length / samples;
    for (Counts counts : byThreshold.values()) {
      for (int i = 0; i < samples; i++) {
        counts.add(probabilities, labels, i * pixels, (i + 1) * pixels);
      }
    }
  }

  Result result() {
    var metrics = new LinkedHashMap<String, Map<String, Double>>();
    String selected = null;
    double best = -1;
    for (var entry : byThreshold.entrySet()) {
      Map<String, Double> values = entry.getValue().metrics();
      metrics.put(entry.getKey(), values);
      double dice = values.get("macro_dice");
      if (dice > best) {
        selected = entry.getKey();
        best = dice;
      }
    }
    var chosen = new LinkedHashMap<>(metrics.get(selected));
    chosen.put("decision_threshold", Double.parseDouble(selected));
    return new Result(chosen, metrics);
  }

  private static double ratio(double dividend, double divisor) {
    return divisor == 0 ? 0 : dividend / divisor;
  }

  record Result(Map<String, Double> selected, Map<String, Map<String, Double>> byThreshold) {}

  static double binaryDiceScore(boolean[] predicted, boolean[] truth, double eps) {
    checkSameLength(predicted.length, truth.length);
    long intersection = 0;
    long predictedCount = 0;
    long truthCount = 0;
    for (int i = 0; i < predicted.length; i++) {
      if (predicted[i]) {
        predictedCount++;
      }
      if (truth[i]) {
        truthCount++;
      }
      if (predicted[i] && truth[i]) {
        intersection++;
      }
    }
    return (2.0 * intersection + eps) / (predictedCount + truthCount + eps);
  }

  static double binaryIouScore(boolean[] predicted, boolean[] truth, double eps) {
    checkSameLength(predicted.length, truth.length);
    long intersection = 0;
    long union = 0;
    for (int i = 0; i < predicted.length; i++) {
      if (predicted[i] && truth[i]) {
        intersection++;
      }
      if (predicted[i] || truth[i]) {
        union++;
      }
    }
    return (intersection + eps) / (union + eps);
  }

  static double binaryAveragePrecision(int[] labels, float[] scores) {
    checkSameLength(labels.length, scores.length);
    if (labels.length == 0) {
      return 0;
    }
    int positives = 0;
    for (int label : labels) {
      if (label == 1) {
        positives++;
      }
    }
    if (positives == 0) {
      return 0;
    }
    Integer[] order = new Integer[scores.length];
    for (int i = 0; i < order.length; i++) {
      order[i] = i;
    }
    java.util.Arrays.sort(order, (left, right) -> Float.compare(scores[right], scores[left]));
    int truePositives = 0;
    int falsePositives = 0;
    double previousRecall = 0;
    double averagePrecision = 0;
    for (int index : order) {
      if (labels[index] == 1) {
        truePositives++;
      } else {
        falsePositives++;
      }
      double precision = (double) truePositives / Math.max(truePositives + falsePositives, 1);
      double recall = (double) truePositives / positives;
      averagePrecision += (recall - previousRecall) * precision;
      previousRecall = recall;
    }
    return averagePrecision;
  }

  static double binaryEce(int[] labels, float[] scores, double threshold, int bins, int maxSamples) {
    checkSameLength(labels.length, scores.length);
    if (labels.length == 0) {
      return 0;
    }
    if (bins < 1 || maxSamples < 1 || !Double.isFinite(threshold)) {
      throw new IllegalArgumentException("Os parâmetros de calibração são inválidos.");
    }
    int[] selected = sampleIndices(labels.length, maxSamples);
    double[] counts = new double[bins];
    double[] confidence = new double[bins];
    double[] correctness = new double[bins];
    for (int selectedIndex : selected) {
      double score = Math.clamp(scores[selectedIndex], 0f, 1f);
      boolean prediction = score >= threshold;
      double certainty = prediction ? score : 1 - score;
      int bin = Math.min(bins - 1, (int) Math.floor(certainty * bins));
      counts[bin]++;
      confidence[bin] += certainty;
      correctness[bin] += (prediction ? 1 : 0) == labels[selectedIndex] ? 1 : 0;
    }
    double result = 0;
    for (int bin = 0; bin < bins; bin++) {
      if (counts[bin] != 0) {
        result += counts[bin] / selected.length
            * Math.abs(correctness[bin] / counts[bin] - confidence[bin] / counts[bin]);
      }
    }
    return result;
  }

  static long[][] multiclassConfusionMatrix(int[] predictions, int[] targets, int numClasses) {
    checkSameLength(predictions.length, targets.length);
    if (numClasses < 1) {
      throw new IllegalArgumentException("O número de classes deve ser positivo.");
    }
    long[][] confusion = new long[numClasses][numClasses];
    for (int index = 0; index < targets.length; index++) {
      int target = targets[index];
      if (target >= 0 && target < numClasses) {
        int predicted = predictions[index] < 0 ? numClasses + predictions[index] : predictions[index];
        if (predicted < 0 || predicted >= numClasses) {
          throw new IllegalArgumentException("A predição contém uma classe fora da matriz.");
        }
        confusion[target][predicted]++;
      }
    }
    return confusion;
  }

  static double[] perClassRecall(long[][] confusion) {
    validateSquare(confusion);
    double[] values = new double[confusion.length];
    for (int index = 0; index < values.length; index++) {
      long truePositive = confusion[index][index];
      long falseNegative = rowSum(confusion, index) - truePositive;
      values[index] = ratio(truePositive, truePositive + falseNegative);
    }
    return values;
  }

  static double[] perClassPrecision(long[][] confusion) {
    validateSquare(confusion);
    double[] values = new double[confusion.length];
    for (int index = 0; index < values.length; index++) {
      long truePositive = confusion[index][index];
      long falsePositive = columnSum(confusion, index) - truePositive;
      values[index] = ratio(truePositive, truePositive + falsePositive);
    }
    return values;
  }

  static double[] perClassSpecificity(long[][] confusion) {
    validateSquare(confusion);
    long total = total(confusion);
    double[] values = new double[confusion.length];
    for (int index = 0; index < values.length; index++) {
      long truePositive = confusion[index][index];
      long falseNegative = rowSum(confusion, index) - truePositive;
      long falsePositive = columnSum(confusion, index) - truePositive;
      long trueNegative = total - truePositive - falseNegative - falsePositive;
      values[index] = ratio(trueNegative, trueNegative + falsePositive);
    }
    return values;
  }

  static double[] perClassIou(long[][] confusion) {
    validateSquare(confusion);
    double[] values = new double[confusion.length];
    for (int index = 0; index < values.length; index++) {
      long truePositive = confusion[index][index];
      long falseNegative = rowSum(confusion, index) - truePositive;
      long falsePositive = columnSum(confusion, index) - truePositive;
      values[index] = ratio(truePositive, truePositive + falseNegative + falsePositive);
    }
    return values;
  }

  static double[] perClassDice(long[][] confusion) {
    validateSquare(confusion);
    double[] values = new double[confusion.length];
    for (int index = 0; index < values.length; index++) {
      long truePositive = confusion[index][index];
      long falseNegative = rowSum(confusion, index) - truePositive;
      long falsePositive = columnSum(confusion, index) - truePositive;
      values[index] = ratio(2.0 * truePositive, 2.0 * truePositive + falseNegative + falsePositive);
    }
    return values;
  }

  static double weightedDice(long[][] confusion) {
    validateSquare(confusion);
    long support = total(confusion);
    if (support == 0) {
      return 0;
    }
    double[] dice = perClassDice(confusion);
    double weighted = 0;
    for (int index = 0; index < dice.length; index++) {
      weighted += dice[index] * rowSum(confusion, index) / support;
    }
    return weighted;
  }

  private static int[] sampleIndices(int size, int maxSamples) {
    int count = Math.min(size, maxSamples);
    int[] indices = new int[count];
    for (int index = 0; index < count; index++) {
      indices[index] = index;
    }
    if (size <= maxSamples) {
      return indices;
    }
    var random = new Random(42);
    for (int index = count; index < size; index++) {
      int selected = random.nextInt(index + 1);
      if (selected < count) {
        indices[selected] = index;
      }
    }
    return indices;
  }

  private static double ratio(long numerator, long denominator) {
    return (double) numerator / Math.max(denominator, 1);
  }

  private static void checkSameLength(int first, int second) {
    if (first != second) {
      throw new IllegalArgumentException("As matrizes precisam ter o mesmo número de elementos.");
    }
  }

  private static void validateSquare(long[][] confusion) {
    if (confusion == null) {
      throw new IllegalArgumentException("A matriz de confusão é obrigatória.");
    }
    for (long[] row : confusion) {
      if (row == null || row.length != confusion.length) {
        throw new IllegalArgumentException("A matriz de confusão precisa ser quadrada.");
      }
    }
  }

  private static long rowSum(long[][] matrix, int row) {
    long result = 0;
    for (long value : matrix[row]) {
      result += value;
    }
    return result;
  }

  private static long columnSum(long[][] matrix, int column) {
    long result = 0;
    for (long[] row : matrix) {
      result += row[column];
    }
    return result;
  }

  private static long total(long[][] matrix) {
    long result = 0;
    for (int row = 0; row < matrix.length; row++) {
      result += rowSum(matrix, row);
    }
    return result;
  }

  private static final class Counts {
    private final float threshold;
    private long tp;
    private long fp;
    private long fn;
    private long tn;
    private long samples;
    private double macroDice;
    private double macroIou;

    private Counts(float threshold) {
      this.threshold = threshold;
    }

    private void add(float[] probabilities, float[] labels, int start, int end) {
      int positive = 0;
      int missed = 0;
      int extra = 0;
      for (int i = start; i < end; i++) {
        boolean predicted = probabilities[i] >= threshold;
        boolean expected = labels[i] >= 0.5f;
        if (predicted) {
          if (expected) {
            positive++;
          } else {
            extra++;
          }
        } else if (expected) {
          missed++;
        }
      }
      tp += positive;
      fp += extra;
      fn += missed;
      tn += end - start - positive - extra - missed;
      samples++;
      macroDice += (2f * positive + 1e-6f) / (2f * positive + extra + missed + 1e-6f);
      macroIou += (positive + 1e-6f) / (positive + extra + missed + 1e-6f);
    }

    private Map<String, Double> metrics() {
      double precision = ratio(tp, tp + fp);
      double recall = ratio(tp, tp + fn);
      return Map.of("dice", ratio(2.0 * tp, 2.0 * tp + fp + fn), "iou", ratio(tp, tp + fp + fn),
          "precision", precision, "recall", recall, "f1", ratio(2 * precision * recall, precision + recall),
          "false_positive_rate", ratio(fp, fp + tn), "false_negative_rate", ratio(fn, fn + tp),
          "macro_dice", ratio(macroDice, samples), "macro_iou", ratio(macroIou, samples));
    }
  }
}
