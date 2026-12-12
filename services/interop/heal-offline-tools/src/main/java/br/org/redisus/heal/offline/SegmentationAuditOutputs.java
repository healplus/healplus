package br.org.redisus.heal.offline;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import javax.imageio.ImageIO;
import tools.jackson.databind.JsonNode;

final class SegmentationAuditOutputs {
  private static final Map<String, String> NAMES =
      Map.of(
          "json", "segmentation_audit.json",
          "samples_csv", "segmentation_samples.csv",
          "review_csv", "segmentation_review_queue.csv",
          "markdown", "segmentation_audit.md",
          "class_distribution_plot", "class_distribution.png");

  private SegmentationAuditOutputs() {}

  static Map<String, String> write(Path directory, Map<String, Object> report) throws IOException {
    JsonNode document = OfflineTools.JSON.valueToTree(report);
    Reports.write(directory.resolve(NAMES.get("json")), report);
    var fields = new TreeSet<String>();
    for (JsonNode sample : document.path("samples")) {
      fields.addAll(sample.propertyNames());
    }
    Reports.writeText(
        directory.resolve(NAMES.get("samples_csv")),
        csv(
            document.path("samples"),
            fields.isEmpty() ? List.of("sample_id") : List.copyOf(fields)));
    Reports.writeText(
        directory.resolve(NAMES.get("review_csv")),
        csv(document.path("review_queue"), List.of("sample_id", "reason_codes")));
    Reports.writeText(directory.resolve(NAMES.get("markdown")), markdown(document));
    Reports.writeBytes(
        directory.resolve(NAMES.get("class_distribution_plot")),
        plot(document.path("class_distribution")));
    return NAMES;
  }

  static List<Path> paths(Path output) {
    return NAMES.values().stream().map(output::resolve).toList();
  }

  private static String csv(JsonNode rows, List<String> fields) {
    var output = new StringBuilder(Reports.csvRow(fields));
    for (JsonNode row : rows) {
      var values = new ArrayList<String>(fields.size());
      for (String name : fields) {
        JsonNode value = row.path(name);
        if (name.equals("reason_codes") && value.isArray() && fields.size() == 2) {
          var codes = new ArrayList<String>();
          value.forEach(code -> codes.add(code.asString()));
          values.add(String.join(",", codes));
        } else if (value.isBoolean()) {
          values.add(value.asBoolean() ? "True" : "False");
        } else if (value.isArray() || value.isObject()) {
          values.add(value.toString());
        } else {
          values.add(value.asString(""));
        }
      }
      output.append(Reports.csvRow(values));
    }
    return output.toString();
  }

  private static String markdown(JsonNode report) {
    JsonNode summary = report.path("summary");
    var output =
        new StringBuilder(
            """
            # Auditoria do dataset de segmentação

            O relatório usa identificadores pseudônimos para amostras e grupos.

            ## Resumo

            """);
    Map<String, String> labels = new LinkedHashMap<>();
    labels.put("images_discovered", "Imagens descobertas");
    labels.put("masks_discovered", "Máscaras descobertas");
    labels.put("paired_decodable_samples", "Pares decodificáveis");
    labels.put("samples_requiring_review", "Casos para revisão");
    labels.put("patient_group_coverage", "Amostras com grupo por paciente");
    labels.put("lesion_group_coverage", "Amostras com grupo por ferida");
    labels.forEach(
        (key, label) ->
            output
                .append("- ")
                .append(label)
                .append(" — ")
                .append(summary.path(key).asInt())
                .append('\n'));
    output.append(
        """

## Distribuição de pixels

| Classe | Pixels | Proporção | Imagens |
| --- | ---: | ---: | ---: |
""");
    for (var entry : report.path("class_distribution").properties()) {
      JsonNode value = entry.getValue();
      output.append(
          String.format(
              Locale.ROOT,
              "| %s | %d | %.6f | %d |%n",
              entry.getKey(),
              value.path("pixels").asLong(),
              value.path("ratio").asDouble(),
              value.path("images").asInt()));
    }
    output.append(
        """

## Integridade dos splits

| Split | Imagens | Grupos de paciente | Grupos de ferida |
| --- | ---: | ---: | ---: |
""");
    for (var entry : report.path("split_profile").properties()) {
      JsonNode value = entry.getValue();
      output.append(
          String.format(
              Locale.ROOT,
              "| %s | %d | %d | %d |%n",
              entry.getKey(),
              value.path("images").asInt(),
              value.path("patient_groups").asInt(),
              value.path("lesion_groups").asInt()));
    }
    if (report.path("split_profile").isEmpty()) {
      output.append("| Sem amostras | 0 | 0 | 0 |\n");
    }
    output.append("\n## Bloqueios para treino\n\n");
    for (JsonNode blocker : report.path("release_blockers")) {
      output.append("- `").append(blocker.asString()).append("`\n");
    }
    if (report.path("release_blockers").isEmpty()) {
      output.append("- Nenhum bloqueio técnico detectado.\n");
    }
    return output.toString();
  }

  private static byte[] plot(JsonNode distribution) throws IOException {
    int left = 40;
    int top = 75;
    int height = 260;
    int step = Math.max(64, 800 / Math.max(distribution.size(), 1));
    int width = Math.max(800, left * 2 + step * distribution.size());
    long maximum = 1;
    for (JsonNode value : distribution) {
      maximum = Math.max(maximum, value.path("pixels").asLong());
    }
    var image = new BufferedImage(width, 390, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      graphics.setColor(Color.WHITE);
      graphics.fillRect(0, 0, width, image.getHeight());
      graphics.setColor(new Color(0x172429));
      graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 24));
      graphics.drawString("Distribuição de pixels por classe", left, 39);
      graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
      graphics.drawLine(left, top + height, width - left, top + height);
      int x = left;
      for (var entry : distribution.properties()) {
        long pixels = entry.getValue().path("pixels").asLong();
        int barHeight = (int) Math.round(height * (double) pixels / maximum);
        graphics.setColor(new Color(0x0f766e));
        graphics.fillRect(x + 8, top + height - barHeight, step - 16, barHeight);
        graphics.setColor(new Color(0x172429));
        graphics.drawString(entry.getKey(), x + 8, top + height + 20);
        graphics.drawString(Long.toString(pixels), x + 8, top + height - barHeight - 5);
        x += step;
      }
    } finally {
      graphics.dispose();
    }
    try (var encoded = new ByteArrayOutputStream()) {
      if (!ImageIO.write(image, "png", encoded)) {
        throw new IOException("Codificador PNG indisponível.");
      }
      return encoded.toByteArray();
    }
  }
}
