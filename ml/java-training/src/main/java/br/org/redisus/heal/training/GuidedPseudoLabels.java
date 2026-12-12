package br.org.redisus.heal.training;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** Teacher inference, pseudo-label gates and bounded human-review suggestion queues. */
final class GuidedPseudoLabels {
  private static final int IGNORE = 255;

  private GuidedPseudoLabels() {}

  static Map<String, Object> generate(
      GuidedWorkspace workspace, Path checkpoint, GuidedTraining.Config config) throws IOException {
    int accepted = 0, rejected = 0, processed = 0;
    var rows = new ArrayList<Map<String, Object>>();
    try (var predictor = GuidedPredictor.open(checkpoint)) {
      for (var item : workspace.items()) {
        if ("approved".equals(item.status()) || "skipped".equals(item.status())) continue;
        float[][] p = predictor.predict(GuidedFiles.readImage(item.image()));
        byte[][] mask = new byte[p.length][p[0].length];
        double confident = 0, foreground = 0, confidence = 0;
        for (int y = 0; y < p.length; y++)
          for (int x = 0; x < p[y].length; x++) {
            float value = p[y][x];
            confidence += Math.max(value, 1 - value);
            if (value <= config.backgroundThreshold()) {
              mask[y][x] = 0;
              confident++;
            } else if (value >= config.foregroundThreshold()) {
              mask[y][x] = 1;
              confident++;
              foreground++;
            } else mask[y][x] = (byte) IGNORE;
          }
        double ratio = confident / (p.length * p[0].length),
            fg = foreground / Math.max(1, confident),
            conf = confidence / (p.length * p[0].length);
        boolean acceptedMask =
            ratio >= config.minimumConfidentPixelRatio() && fg >= .0005 && fg <= .95;
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("pseudo_confidence", round(conf));
        metadata.put("confident_pixel_ratio", round(ratio));
        metadata.put("foreground_ratio", round(fg));
        metadata.put("teacher_version", predictor.version());
        metadata.put("pseudo_training_eligible", acceptedMask);
        metadata.put("suggestion_type", "confidence_filtered_pseudo_label");
        workspace.updatePseudo(
            item, mask, acceptedMask ? "pseudo_pending_review" : "pseudo_rejected", metadata);
        if (acceptedMask) accepted++;
        else rejected++;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sample_id", item.id());
        row.put("status", acceptedMask ? "pending_review" : "rejected");
        row.put("confidence", round(conf));
        row.put("confident_pixel_ratio", round(ratio));
        row.put("foreground_ratio", round(fg));
        rows.add(row);
        processed++;
      }
    }
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("teacher_version", readVersion(checkpoint));
    summary.put("unlabeled_images_processed", processed);
    summary.put("accepted_pseudo_labels", accepted);
    summary.put("rejected_pseudo_labels", rejected);
    summary.put("review_queue", "pseudo_label_review_queue.csv");
    summary.put(
        "thresholds",
        Map.of(
            "background",
            config.backgroundThreshold(),
            "foreground",
            config.foregroundThreshold(),
            "minimum_confident_pixel_ratio",
            config.minimumConfidentPixelRatio()));
    writeQueue(
        workspace.root().resolve("pseudo_label_review_queue.csv"),
        rows,
        List.of("sample_id", "status", "confidence", "confident_pixel_ratio", "foreground_ratio"));
    GuidedFiles.json(workspace.root().resolve("pseudo_label_summary.json"), summary, true);
    return summary;
  }

  static Map<String, Object> suggest(
      GuidedWorkspace workspace, Path checkpoint, GuidedTraining.Config config, int count)
      throws IOException {
    if (count < 1 || count > 1000)
      throw new IllegalArgumentException("review suggestion count must be between 1 and 1000");
    var selected =
        new PriorityQueue<Suggestion>(
            Comparator.comparingDouble(Suggestion::uncertainty)
                .thenComparing(s -> s.item().id(), Comparator.reverseOrder()));
    String version;
    try (var predictor = GuidedPredictor.open(checkpoint)) {
      version = predictor.version();
      for (var item : workspace.items()) {
        if ("approved".equals(item.status()) || "skipped".equals(item.status())) continue;
        float[][] p = predictor.predict(GuidedFiles.readImage(item.image()));
        double uncertainty = 0, confidence = 0;
        for (float[] row : p)
          for (float probability : row) {
            double value = Math.clamp(probability, 1e-6, 1 - 1e-6);
            uncertainty +=
                -(value * Math.log(value) + (1 - value) * Math.log(1 - value)) / Math.log(2);
            confidence += Math.max(value, 1 - value);
          }
        double pixels = (double) p.length * p[0].length;
        var suggestion = new Suggestion(uncertainty / pixels, item, confidence / pixels, version);
        if (selected.size() < count) selected.add(suggestion);
        else if (suggestion.uncertainty() > selected.peek().uncertainty()
            || (suggestion.uncertainty() == selected.peek().uncertainty()
                && suggestion.item().id().compareTo(selected.peek().item().id()) < 0)) {
          selected.remove();
          selected.add(suggestion);
        }
      }
      var ordered =
          selected.stream()
              .sorted(
                  Comparator.comparingDouble(Suggestion::uncertainty)
                      .reversed()
                      .thenComparing(s -> s.item().id()))
              .toList();
      var rows = new ArrayList<Map<String, Object>>();
      for (Suggestion suggestion : ordered) {
        float[][] p = predictor.predict(GuidedFiles.readImage(suggestion.item().image()));
        byte[][] raw = new byte[p.length][p[0].length];
        for (int y = 0; y < p.length; y++)
          for (int x = 0; x < p[y].length; x++) if (p[y][x] >= .5) raw[y][x] = 1;
        byte[][] mask = ImageInference.cleanBinary(raw);
        double foreground = 0;
        for (byte[] row : mask) for (byte pixel : row) if (pixel != 0) foreground++;
        foreground /= (double) p.length * p[0].length;
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("pseudo_confidence", round(suggestion.confidence()));
        metadata.put("confident_pixel_ratio", 1.0);
        metadata.put("foreground_ratio", round(foreground));
        metadata.put("teacher_version", version);
        metadata.put("pseudo_training_eligible", false);
        metadata.put("suggestion_type", "review_only_threshold_0_5");
        workspace.updatePseudo(suggestion.item(), mask, "pseudo_pending_review", metadata);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sample_id", suggestion.item().id());
        row.put("mean_uncertainty", round(suggestion.uncertainty()));
        row.put("confidence", round(suggestion.confidence()));
        row.put("foreground_ratio", round(foreground));
        row.put("training_eligible", false);
        rows.add(row);
      }
      Path queue = workspace.root().resolve("human_review_suggestions.csv");
      writeQueue(
          queue,
          rows,
          List.of(
              "sample_id",
              "mean_uncertainty",
              "confidence",
              "foreground_ratio",
              "training_eligible"));
      return Map.of(
          "suggestions",
          rows.size(),
          "teacher_version",
          version,
          "selection",
          "highest_mean_binary_entropy",
          "mask_threshold",
          .5,
          "training_eligible_before_human_review",
          false,
          "queue",
          queue.getFileName().toString());
    }
  }

  private static double round(double value) {
    return Math.round(value * 1e6) / 1e6;
  }

  private static String readVersion(Path path) throws IOException {
    return String.valueOf(TorchCheckpointFile.read(path).get("model_version"));
  }

  private static void writeQueue(Path target, List<Map<String, Object>> rows, List<String> fields)
      throws IOException {
    GuidedFiles.write(
        target,
        true,
        temporary -> {
          try (var writer =
              Files.newBufferedWriter(temporary, java.nio.charset.StandardCharsets.UTF_8)) {
            writer.write(String.join(",", fields));
            writer.newLine();
            for (Map<String, Object> row : rows) {
              for (int i = 0; i < fields.size(); i++) {
                if (i > 0) writer.write(',');
                Object value = row.get(fields.get(i));
                String text = String.valueOf(value == null ? "" : value);
                if (text.contains(",") || text.contains("\"") || text.contains("\n"))
                  text = "\"" + text.replace("\"", "\"\"") + "\"";
                writer.write(text);
              }
              writer.newLine();
            }
          }
        });
  }

  private record Suggestion(
      double uncertainty, GuidedWorkspace.Item item, double confidence, String version) {}
}
