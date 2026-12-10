package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

final class SegmentationEvaluation {
  private SegmentationEvaluation() {}

  static Report evaluate(Path truthRoot, Path predictedRoot) throws IOException {
    if (!Files.isDirectory(predictedRoot)) {
      throw new ToolException("A pasta de predições não foi encontrada.");
    }
    Counts total = new Counts(0, 0, 0, 0);
    int missing = 0;
    var perImage = new ArrayList<ImageMetrics>();
    for (Path truth : DatasetImages.list(truthRoot, false)) {
      Path relative = truthRoot.relativize(truth);
      Path predicted = predictedRoot.resolve(relative);
      if (!Files.isRegularFile(predicted)) {
        missing++;
        continue;
      }
      Counts counts = compare(truth, predicted);
      total = total.add(counts);
      perImage.add(new ImageMetrics(DatasetImages.portable(relative),
          counts.dice(), counts.iou(), counts.precision(), counts.recall()));
    }
    var macro = new LinkedHashMap<String, Distribution>();
    macro.put("dice", distribution(perImage, ImageMetrics::dice));
    macro.put("iou", distribution(perImage, ImageMetrics::iou));
    macro.put("precision", distribution(perImage, ImageMetrics::precision));
    macro.put("recall", distribution(perImage, ImageMetrics::recall));
    var worst = perImage.stream().sorted(Comparator.comparingDouble(ImageMetrics::dice)).limit(20).toList();
    double precision = total.precision();
    double recall = total.recall();
    var micro = new Micro(total.dice(), total.iou(), precision, recall,
        ratio(2 * precision * recall, precision + recall),
        ratio(total.fp(), total.fp() + total.tn()), ratio(total.fn(), total.fn() + total.tp()));
    return new Report(total.tp(), total.fp(), total.tn(), total.fn(), perImage.size(), missing, micro, macro, worst);
  }

  private static Counts compare(Path truthPath, Path predictionPath) throws IOException {
    var truth = DatasetImages.read(truthPath);
    int width = truth.getWidth();
    int height = truth.getHeight();
    byte[] predicted = GrayResampling.prediction(DatasetImages.read(predictionPath), width, height);
    long tp = 0;
    long fp = 0;
    long tn = 0;
    long fn = 0;
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        boolean actual = DatasetImages.luminance(truth, x, y) > 0;
        boolean prediction = predicted[y * width + x] != 0;
        if (actual && prediction) {
          tp++;
        } else if (prediction) {
          fp++;
        } else if (actual) {
          fn++;
        } else {
          tn++;
        }
      }
    }
    return new Counts(tp, fp, tn, fn);
  }

  private static Distribution distribution(List<ImageMetrics> values, ToDoubleFunction<ImageMetrics> field) {
    double[] sorted = values.stream().mapToDouble(field).sorted().toArray();
    if (sorted.length == 0) {
      return new Distribution(0, 0, 0, 0);
    }
    return new Distribution(Arrays.stream(sorted).average().orElseThrow(), percentile(sorted, 0.50),
        percentile(sorted, 0.05), percentile(sorted, 0.95));
  }

  private static double percentile(double[] sorted, double fraction) {
    double position = (sorted.length - 1) * fraction;
    int low = (int) position;
    int high = (int) Math.ceil(position);
    return sorted[low] + (sorted[high] - sorted[low]) * (position - low);
  }

  private static double ratio(double numerator, double denominator) {
    return denominator == 0 ? 0 : numerator / denominator;
  }

  private record Counts(long tp, long fp, long tn, long fn) {
    Counts add(Counts other) {
      return new Counts(tp + other.tp, fp + other.fp, tn + other.tn, fn + other.fn);
    }

    double dice() {
      return ratio(2.0 * tp, 2.0 * tp + fp + fn);
    }

    double iou() {
      return ratio(tp, tp + fp + fn);
    }

    double precision() {
      return ratio(tp, tp + fp);
    }

    double recall() {
      return ratio(tp, tp + fn);
    }
  }

  record Micro(double dice, double iou, double precision, double recall, double f1,
      double falsePositiveRate, double falseNegativeRate) {}
  record ImageMetrics(String file, double dice, double iou, double precision, double recall) {}
  record Distribution(double mean, double median, double p05, double p95) {}
  record Report(long tp, long fp, long tn, long fn, int matched, int missing, Micro micro,
      Map<String, Distribution> macro, List<ImageMetrics> worstDiceExamples) {}
}
