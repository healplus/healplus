package br.org.redisus.heal.training;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Validation artifact generation, image-level pixel metrics and bootstrap intervals. */
final class GuidedValidationMetrics {
  private GuidedValidationMetrics() {}

  static Map<String, Object> evaluate(
      GuidedWorkspace workspace,
      Set<String> validationIds,
      Path checkpoint,
      Path output,
      double threshold,
      int seed)
      throws IOException {
    if (!Double.isFinite(threshold) || threshold <= 0 || threshold >= 1) {
      throw new TrainingFailure("decision-threshold precisa ficar entre zero e um.");
    }
    if (validationIds.isEmpty()) throw new TrainingFailure("O holdout de validação está vazio.");
    Path predictions = output.resolve("prediction_masks");
    Path overlays = output.resolve("overlays");
    Files.createDirectories(predictions);
    Files.createDirectories(overlays);
    List<Map<String, Object>> rows = new ArrayList<>();
    Map<String, List<Map<String, Object>>> grouped = new java.util.TreeMap<>();
    String modelVersion;
    try (GuidedPredictor predictor = GuidedPredictor.open(checkpoint)) {
      modelVersion = predictor.version();
      for (GuidedWorkspace.Item item : workspace.items()) {
        if (!validationIds.contains(item.id())) continue;
        BufferedImage image = GuidedFiles.readImage(item.image());
        BufferedImage mask = GuidedFiles.readImage(item.humanMask());
        if (image.getWidth() != mask.getWidth() || image.getHeight() != mask.getHeight()) {
          throw new TrainingFailure("Imagem e máscara de validação têm dimensões diferentes.");
        }
        float[][] probabilities = predictor.predict(image);
        if (probabilities.length != image.getHeight()
            || probabilities[0].length != image.getWidth()) {
          throw new TrainingFailure("O modelo retornou uma máscara com dimensões incompatíveis.");
        }
        int width = image.getWidth(), height = image.getHeight();
        boolean[] truth = new boolean[width * height], predicted = new boolean[width * height];
        byte[][] thresholded = new byte[height][width];
        long tp = 0, fp = 0, fn = 0, tn = 0;
        for (int y = 0; y < height; y++)
          for (int x = 0; x < width; x++) {
            int index = y * width + x;
            truth[index] = (mask.getRGB(x, y) & 0xff) > 0;
            thresholded[y][x] = probabilities[y][x] >= threshold ? (byte) 1 : 0;
          }
        byte[][] cleaned = ImageInference.cleanBinary(thresholded);
        for (int y = 0; y < height; y++)
          for (int x = 0; x < width; x++) predicted[y * width + x] = cleaned[y][x] != 0;
        byte[] predictionPixels = new byte[width * height];
        for (int i = 0; i < predicted.length; i++) {
          predictionPixels[i] = (byte) (predicted[i] ? 255 : 0);
          if (predicted[i] && truth[i]) tp++;
          else if (predicted[i]) fp++;
          else if (truth[i]) fn++;
          else tn++;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sample_id", item.id());
        row.put("source_group", singleGroup(item.groups()));
        row.put("dice", SegmentationMetrics.binaryDiceScore(predicted, truth, 0));
        row.put("iou", SegmentationMetrics.binaryIouScore(predicted, truth, 0));
        row.put("true_positive_pixels", tp);
        row.put("false_positive_pixels", fp);
        row.put("false_negative_pixels", fn);
        row.put("true_negative_pixels", tn);
        rows.add(row);
        grouped.computeIfAbsent(singleGroup(item.groups()), ignored -> new ArrayList<>()).add(row);
        GuidedFiles.png(
            predictions.resolve(item.id() + ".png"),
            grayImage(predictionPixels, width, height),
            false);
        GuidedFiles.png(
            overlays.resolve(item.id() + ".png"), overlay(image, truth, predicted), false);
      }
    }
    rows.sort(Comparator.comparing(row -> (String) row.get("sample_id")));
    if (rows.size() != validationIds.size())
      throw new TrainingFailure("Nem todas as imagens reservadas foram avaliadas.");
    Map<String, Object> byGroup = new LinkedHashMap<>();
    for (var entry : grouped.entrySet())
      byGroup.put(entry.getKey(), summarize(entry.getValue(), seed));
    Map<String, Object> metrics = new LinkedHashMap<>();
    metrics.put("schema_version", "1.0");
    metrics.put("checkpoint", relative(output, checkpoint));
    metrics.put("checkpoint_epoch", number(TorchCheckpointFile.read(checkpoint).get("epoch")) + 1);
    metrics.put("model_version", modelVersion);
    metrics.put("threshold", threshold);
    metrics.put("postprocessing", "clean_binary_mask");
    metrics.put("overall", summarize(rows, seed));
    metrics.put("by_source_group", byGroup);
    metrics.put("validation_used_for_training", false);
    metrics.put("test_set_used", false);
    metrics.put("clinical_status", "experimental_requires_professional_review");
    metrics.put("predictions", relative(output, predictions));
    metrics.put("overlays", relative(output, overlays));
    metrics.put("metrics_file", "metrics.json");
    metrics.put("per_image_metrics", "per_image_metrics.csv");
    GuidedFiles.json(output.resolve("metrics.json"), metrics, false);
    writeCsv(output.resolve("per_image_metrics.csv"), rows);
    return metrics;
  }

  static Map<String, Object> summarize(List<Map<String, Object>> rows, int seed) {
    if (rows.isEmpty()) throw new TrainingFailure("As linhas de validação estão vazias.");
    double[] dice = new double[rows.size()], iou = new double[rows.size()];
    long tp = 0, fp = 0, fn = 0, tn = 0;
    for (int i = 0; i < rows.size(); i++) {
      dice[i] = ((Number) rows.get(i).get("dice")).doubleValue();
      iou[i] = ((Number) rows.get(i).get("iou")).doubleValue();
      tp += number(rows.get(i).get("true_positive_pixels"));
      fp += number(rows.get(i).get("false_positive_pixels"));
      fn += number(rows.get(i).get("false_negative_pixels"));
      tn += number(rows.get(i).get("true_negative_pixels"));
    }
    double diceMean = Arrays.stream(dice).average().orElse(0),
        iouMean = Arrays.stream(iou).average().orElse(0);
    Map<String, Object> confusion =
        Map.of(
            "true_positive", tp, "false_positive", fp, "false_negative", fn, "true_negative", tn);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("images", rows.size());
    result.put("macro_dice", diceMean);
    result.put("macro_iou", iouMean);
    result.put("median_dice", median(dice));
    result.put("median_iou", median(iou));
    result.put("dice_95_ci", bootstrap(dice, seed));
    result.put("iou_95_ci", bootstrap(iou, seed + 1));
    result.put("micro_dice", (2.0 * tp) / Math.max(2.0 * tp + fp + fn, 1));
    result.put("micro_iou", (double) tp / Math.max(tp + fp + fn, 1));
    result.put("precision", (double) tp / Math.max(tp + fp, 1));
    result.put("recall", (double) tp / Math.max(tp + fn, 1));
    result.put("specificity", (double) tn / Math.max(tn + fp, 1));
    result.put("confusion_pixels", confusion);
    return result;
  }

  private static Map<String, Double> bootstrap(double[] values, int seed) {
    Random random = new Random(seed);
    double[] means = new double[2_000];
    for (int i = 0; i < means.length; i++) {
      double total = 0;
      for (int j = 0; j < values.length; j++) total += values[random.nextInt(values.length)];
      means[i] = total / values.length;
    }
    Arrays.sort(means);
    return Map.of("lower_95", quantile(means, 0.025), "upper_95", quantile(means, 0.975));
  }

  private static double quantile(double[] sorted, double quantile) {
    double index = (sorted.length - 1) * quantile;
    int lower = (int) Math.floor(index), upper = (int) Math.ceil(index);
    return sorted[lower] + (sorted[upper] - sorted[lower]) * (index - lower);
  }

  private static double median(double[] values) {
    double[] sorted = values.clone();
    Arrays.sort(sorted);
    int middle = sorted.length / 2;
    return sorted.length % 2 == 0 ? (sorted[middle - 1] + sorted[middle]) / 2 : sorted[middle];
  }

  static List<int[]> splitBlocks(int[] values, int blocks) {
    List<int[]> result = new ArrayList<>();
    int base = values.length / blocks, remainder = values.length % blocks, offset = 0;
    for (int i = 0; i < blocks; i++) {
      int size = base + (i < remainder ? 1 : 0);
      result.add(Arrays.copyOfRange(values, offset, offset + size));
      offset += size;
    }
    return result;
  }

  static String singleGroup(List<String> groups) {
    return groups == null || groups.size() != 1 ? "unknown" : groups.getFirst();
  }

  private static BufferedImage grayImage(byte[] pixels, int width, int height) {
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 0; y < height; y++)
      for (int x = 0; x < width; x++) {
        image.getRaster().setSample(x, y, 0, pixels[y * width + x] & 0xff);
      }
    return image;
  }

  private static BufferedImage overlay(BufferedImage source, boolean[] truth, boolean[] predicted) {
    int width = source.getWidth(), height = source.getHeight();
    BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < height; y++)
      for (int x = 0; x < width; x++) {
        int index = y * width + x, rgb = source.getRGB(x, y);
        int red = (rgb >>> 16) & 0xff, green = (rgb >>> 8) & 0xff, blue = rgb & 0xff;
        if (truth[index]) {
          red = (int) (0.55 * red);
          green = (int) (0.55 * green + 81);
          blue = (int) (0.55 * blue);
        }
        if (predicted[index]) {
          red = (int) (0.55 * red + 107.55);
          green = (int) (0.55 * green + 30.6);
          blue = (int) (0.55 * blue + 30.6);
        }
        result.setRGB(x, y, (red << 16) | (green << 8) | blue);
      }
    return result;
  }

  private static void writeCsv(Path path, List<Map<String, Object>> rows) throws IOException {
    StringBuilder csv =
        new StringBuilder(
            "sample_id,source_group,dice,iou,true_positive_pixels,false_positive_pixels,false_negative_pixels,true_negative_pixels\n");
    for (Map<String, Object> row : rows) {
      csv.append(csvCell(row.get("sample_id")))
          .append(',')
          .append(csvCell(row.get("source_group")));
      for (String field :
          List.of(
              "dice",
              "iou",
              "true_positive_pixels",
              "false_positive_pixels",
              "false_negative_pixels",
              "true_negative_pixels")) {
        csv.append(',').append(row.get(field));
      }
      csv.append('\n');
    }
    GuidedFiles.write(
        path, false, temporary -> Files.writeString(temporary, csv, StandardCharsets.UTF_8));
  }

  private static String csvCell(Object value) {
    String text = String.valueOf(value);
    return "\"" + text.replace("\"", "\"\"") + "\"";
  }

  private static long number(Object value) {
    return value instanceof Number number ? number.longValue() : 0;
  }

  static String relative(Path root, Path path) {
    return root.toAbsolutePath()
        .normalize()
        .relativize(path.toAbsolutePath().normalize())
        .toString()
        .replace('\\', '/');
  }
}
