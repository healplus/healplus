package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class AnnotationAgreement {
  private AnnotationAgreement() {}

  static Report evaluate(Path root, Path manifest, MaskTaxonomy taxonomy) throws IOException {
    if (!Files.isDirectory(root)) {
      throw new ToolException("A pasta do dataset não foi encontrada.");
    }
    var records = DatasetManifest.records(manifest, "pairs", "samples", "records");
    var samples = new ArrayList<Map<String, Object>>();
    var blockers = new TreeMap<String, Integer>();
    var totals = new Confusion(taxonomy.size());
    int accepted = 0;
    int review = 0;
    int invalid = 0;
    for (var record : records) {
      String rawA = DatasetManifest.first(record, "mask_a", "annotator_a_mask");
      String rawB = DatasetManifest.first(record, "mask_b", "annotator_b_mask");
      String rawId = DatasetManifest.first(record, "sample_id", "id");
      if (rawId.isEmpty()) {
        rawId = rawA.isEmpty() ? Integer.toString(samples.size()) : rawA;
      }
      String sampleId = DatasetManifest.sampleId(rawId);
      Path maskA = DatasetManifest.resolve(root, rawA);
      Path maskB = DatasetManifest.resolve(root, rawB);
      PairResult pair = compare(maskA, maskB, taxonomy);
      for (String reason : pair.reasons()) {
        blockers.merge(reason, 1, Integer::sum);
      }
      if (pair.counts() == null) {
        invalid++;
      } else {
        totals.add(pair.counts());
        if (pair.reasons().isEmpty()) {
          accepted++;
        } else {
          review++;
        }
      }
      samples.add(sampleRow(sampleId, pair));
    }

    var byClass = new LinkedHashMap<String, ClassMetrics>();
    for (int i = 0; i < taxonomy.size(); i++) {
      byClass.put(Integer.toString(i), new ClassMetrics(taxonomy.trainableKeys().get(i),
          totals.dice(i), totals.iou(i), totals.rows[i], totals.columns[i]));
    }
    var summary = new Summary(samples.size(), accepted, review, invalid, totals.count, totals.kappa());
    return new Report("1.0", Instant.now().toString(), Map.of("raw_paths_in_report", false,
        "raw_identifiers_in_report", false, "clinical_previews_generated", false), taxonomy.version(),
        summary, byClass, totals.matrix, List.copyOf(blockers.keySet()), blockers, samples);
  }

  private static PairResult compare(Path pathA, Path pathB, MaskTaxonomy taxonomy) {
    var missing = new ArrayList<String>(2);
    if (!Files.isRegularFile(pathA)) {
      missing.add("missing_mask_a");
    }
    if (!Files.isRegularFile(pathB)) {
      missing.add("missing_mask_b");
    }
    if (!missing.isEmpty()) {
      return new PairResult(null, 0, missing);
    }
    IndexedMask a;
    IndexedMask b;
    try {
      a = IndexedMask.read(pathA);
      b = IndexedMask.read(pathB);
    } catch (IOException failure) {
      return new PairResult(null, 0, List.of("mask_decode_or_encoding_error"));
    }
    if (a.width() != b.width() || a.height() != b.height()) {
      return new PairResult(null, 0, List.of("mask_size_mismatch"));
    }
    var counts = new Confusion(taxonomy.size());
    boolean unexpected = false;
    for (int i = 0; i < a.values().length; i++) {
      int left = Byte.toUnsignedInt(a.values()[i]);
      int right = Byte.toUnsignedInt(b.values()[i]);
      boolean leftKnown = taxonomy.valid(left);
      boolean rightKnown = taxonomy.valid(right);
      if (leftKnown && rightKnown) {
        counts.increment(left, right);
      } else if ((!leftKnown && left != taxonomy.ignoreIndex()) || (!rightKnown && right != taxonomy.ignoreIndex())) {
        unexpected = true;
      }
    }
    return new PairResult(counts, a.values().length, unexpected ? List.of("unexpected_mask_values") : List.of());
  }

  private static Map<String, Object> sampleRow(String id, PairResult pair) {
    var row = new LinkedHashMap<String, Object>();
    Confusion counts = pair.counts();
    row.put("sample_id", id);
    row.put("status", counts == null ? "invalid" : pair.reasons().isEmpty() ? "accepted" : "review");
    row.put("valid_pixels", counts == null ? 0L : counts.count);
    row.put("ignore_ratio", counts == null ? null : rounded((double) (pair.pixels() - counts.count) / pair.pixels()));
    if (counts != null) {
      row.put("mean_present_class_dice", rounded(counts.meanDice()));
    }
    row.put("cohen_kappa", counts == null ? null : rounded(counts.kappa()));
    row.put("reason_codes", String.join(",", pair.reasons()));
    return row;
  }

  private static Double rounded(Double value) {
    return value == null ? null : Math.rint(value * 1_000_000) / 1_000_000;
  }

  static Map<String, String> write(Path destination, Report report) throws IOException {
    String json = "annotation_agreement.json";
    String csv = "annotation_agreement_samples.csv";
    String markdown = "annotation_agreement.md";
    List<String> fields = List.of("sample_id", "status", "valid_pixels", "ignore_ratio",
        "mean_present_class_dice", "cohen_kappa", "reason_codes");
    var reportCsv = new StringBuilder(String.join(",", fields)).append("\r\n");
    for (var row : report.samples()) {
      reportCsv.append(Reports.csvRow(fields.stream().map(row::get).toList()));
    }
    var reportMarkdown = new StringBuilder("""
        # Concordância entre anotadores

        Relatório agregado e pseudonimizado. O índice de exclusão da taxonomia é aplicado a ambos os anotadores.

        - Pares: %d
        - Pares inválidos: %d
        - Pixels válidos: %d
        - Kappa de Cohen agregado: %s

        | Classe | Nome | Dice | IoU |
        | --- | --- | ---: | ---: |
        """.formatted(report.summary().pairs(), report.summary().invalidPairs(),
            report.summary().validPixels(), metric(report.summary().cohenKappa())));
    report.classMetrics().forEach((value, stats) -> reportMarkdown.append("| `").append(value)
        .append("` | ").append(stats.key().replace("\\", "\\\\").replace("|", "\\|").replaceAll("\\R", " "))
        .append(" | ").append(metric(stats.dice())).append(" | ").append(metric(stats.iou())).append(" |\n"));
    reportMarkdown.append("\nInterprete as métricas com as prevalências e a adjudicação clínica.\n");
    Reports.writeText(destination.resolve(csv), reportCsv);
    Reports.writeText(destination.resolve(markdown), reportMarkdown);
    Reports.write(destination.resolve(json), report);
    return Map.of("json", json, "samples_csv", csv, "markdown", markdown);
  }

  private static String metric(Double value) {
    return value == null ? "N/A" : value.toString();
  }

  private record PairResult(Confusion counts, int pixels, List<String> reasons) {}
  record ClassMetrics(String key, Double dice, Double iou, long supportPixelsAnnotatorA, long supportPixelsAnnotatorB) {}
  record Summary(int pairs, int acceptedPairs, int reviewPairs, int invalidPairs, long validPixels, Double cohenKappa) {}
  record Report(String schemaVersion, String generatedAt, Map<String, Boolean> privacy, String taxonomyVersion,
      Summary summary, Map<String, ClassMetrics> classMetrics, long[][] pixelConfusionMatrix, List<String> blockers,
      Map<String, Integer> blockerCounts, List<Map<String, Object>> samples) {}

  private static final class Confusion {
    private final long[][] matrix;
    private final long[] rows;
    private final long[] columns;
    private long count;

    private Confusion(int size) {
      matrix = new long[size][size];
      rows = new long[size];
      columns = new long[size];
    }

    private void increment(int left, int right) {
      matrix[left][right]++;
      rows[left]++;
      columns[right]++;
      count++;
    }

    private void add(Confusion other) {
      count += other.count;
      for (int i = 0; i < rows.length; i++) {
        rows[i] += other.rows[i];
        columns[i] += other.columns[i];
        for (int j = 0; j < columns.length; j++) {
          matrix[i][j] += other.matrix[i][j];
        }
      }
    }

    private Double dice(int value) {
      long support = rows[value] + columns[value];
      return support == 0 ? null : 2.0 * matrix[value][value] / support;
    }

    private Double iou(int value) {
      long intersection = matrix[value][value];
      long union = rows[value] + columns[value] - intersection;
      return union == 0 ? null : (double) intersection / union;
    }

    private Double meanDice() {
      double sum = 0;
      int present = 0;
      for (int i = 0; i < rows.length; i++) {
        Double dice = dice(i);
        if (dice != null) {
          present++;
          sum += dice;
        }
      }
      return present == 0 ? null : sum / present;
    }

    private Double kappa() {
      if (count == 0) {
        return null;
      }
      long diagonal = 0;
      double expectedSum = 0;
      for (int i = 0; i < rows.length; i++) {
        diagonal += matrix[i][i];
        expectedSum += (double) rows[i] * columns[i];
      }
      double expected = expectedSum / ((double) count * count);
      return Math.abs(1 - expected) <= 0.00001001 ? null : ((double) diagonal / count - expected) / (1 - expected);
    }
  }
}
