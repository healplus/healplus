package br.org.redisus.heal.training;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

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
