package br.org.redisus.heal.offline;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

final class GroupedFolds {
  private GroupedFolds() {}

  static Report create(Path root, Path manifest, MaskTaxonomy taxonomy, int folds, BigInteger seed) throws IOException {
    if (folds < 2) {
      throw blocked("informe pelo menos dois folds.");
    }
    if (!Files.isDirectory(root)) {
      throw blocked("a pasta do dataset não foi encontrada.");
    }
    var records = DatasetManifest.records(manifest, "samples", "records");
    if (records.isEmpty()) {
      throw blocked("o manifesto está vazio.");
    }
    var groups = new LinkedHashMap<String, PatientGroup>();
    var lesionOwners = new HashMap<String, String>();
    var usedIds = new HashSet<String>();
    for (int i = 0; i < records.size(); i++) {
      var row = records.get(i);
      String rawImage = DatasetManifest.first(row, "image", "image_path");
      String rawId = DatasetManifest.first(row, "id");
      if (rawId.isEmpty()) {
        rawId = rawImage.isEmpty() ? "manifest-row-" + i : rawImage;
      }
      String sampleId = DatasetManifest.sampleId(rawId);
      String patient = token(row, "patient", "patient_id", "patient");
      String lesion = token(row, "lesion", "lesion_id", "wound_id", "case_id");
      String priorOwner = lesionOwners.putIfAbsent(lesion, patient);
      if (priorOwner != null && !priorOwner.equals(patient)) {
        throw blocked("uma lesão aparece em mais de um grupo de paciente.");
      }
      if (!usedIds.add(sampleId)) {
        throw blocked("há identificadores de amostra repetidos.");
      }
      var group = groups.computeIfAbsent(patient, ignored -> new PatientGroup(taxonomy.size()));
      Path mask = DatasetManifest.resolve(root, DatasetManifest.first(row, "mask", "mask_path", "label_path"));
      group.add(sampleId, lesion, histogram(mask, taxonomy, sampleId));
    }
    if (groups.size() < folds) {
      throw blocked("o total de pacientes é menor que o número de folds.");
    }
    var total = new Counts(taxonomy.size());
    for (var group : groups.values()) {
      total.add(group.counts);
    }
    for (long pixels : total.pixels) {
      if (pixels == 0) {
        throw blocked("há classes treináveis sem pixels no conjunto completo.");
      }
    }

    var ordered = new ArrayList<>(groups.values());
    PythonShuffle.shuffle(ordered, seed);
    ordered.sort(Comparator.comparingDouble((PatientGroup group) -> group.rarity(total))
        .thenComparingInt(group -> group.ids.size()).reversed());
    var placements = distribute(ordered, total, folds, taxonomy.size());
    return report(placements, total, lesionOwners.size(), groups.size(), taxonomy, seed);
  }

  private static String token(JsonNode row, String kind, String... keys) {
    String value = DatasetManifest.first(row, keys).strip();
    if (value.isEmpty()) {
      throw blocked("todos os registros precisam de identificadores de paciente e lesão.");
    }
    return DatasetManifest.shortDigest(kind + ":" + value);
  }

  private static long[] histogram(Path path, MaskTaxonomy taxonomy, String sampleId) {
    if (!Files.isRegularFile(path)) {
      throw blocked(sampleId + " está sem máscara.");
    }
    IndexedMask mask;
    try {
      mask = IndexedMask.read(path);
    } catch (IOException failure) {
      throw blocked(sampleId + " contém máscara indexada inválida.");
    }
    long[] counts = new long[taxonomy.size()];
    for (byte pixel : mask.values()) {
      int value = Byte.toUnsignedInt(pixel);
      if (taxonomy.valid(value)) {
        counts[value]++;
      } else if (value != taxonomy.ignoreIndex()) {
        throw blocked(sampleId + " contém valores fora da taxonomia.");
      }
    }
    return counts;
  }

  private static List<Fold> distribute(List<PatientGroup> ordered, Counts total, int foldCount, int classes) {
    var folds = new ArrayList<Fold>(foldCount);
    for (int i = 0; i < foldCount; i++) {
      folds.add(new Fold(classes));
    }
    for (int i = 0; i < ordered.size(); i++) {
      var group = ordered.get(i);
      int target = i < foldCount ? i : choose(folds, group.counts, total, classes);
      var fold = folds.get(target);
      fold.groups.add(group);
      fold.counts.add(group.counts);
    }
    return folds;
  }

  private static int choose(List<Fold> folds, Counts added, Counts total, int classes) {
    int bestIndex = 0;
    double bestScore = Double.POSITIVE_INFINITY;
    double[] projected = new double[folds.size()];
    for (int i = 0; i < folds.size(); i++) {
      double pixelScore = 0;
      double imageScore = 0;
      for (int value = 0; value < classes; value++) {
        for (int j = 0; j < folds.size(); j++) {
          long raw = folds.get(j).counts.pixels[value] + (i == j ? added.pixels[value] : 0);
          projected[j] = (double) raw / total.pixels[value];
        }
        pixelScore += deviation(projected);
        for (int j = 0; j < folds.size(); j++) {
          long raw = folds.get(j).counts.images[value] + (i == j ? added.images[value] : 0);
          projected[j] = (double) raw / total.images[value];
        }
        imageScore += deviation(projected);
      }
      for (int j = 0; j < folds.size(); j++) {
        projected[j] = (double) (folds.get(j).counts.samples + (i == j ? added.samples : 0)) / total.samples;
      }
      double score = pixelScore / classes + imageScore / classes + 0.25 * deviation(projected);
      int size = folds.get(i).counts.samples;
      if (score < bestScore || (score == bestScore && size < folds.get(bestIndex).counts.samples)) {
        bestScore = score;
        bestIndex = i;
      }
    }
    return bestIndex;
  }

  private static double deviation(double[] values) {
    double sum = 0;
    for (double value : values) {
      sum += value;
    }
    double mean = sum / values.length;
    double variance = 0;
    for (double value : values) {
      double delta = value - mean;
      variance += delta * delta;
    }
    return Math.sqrt(variance / values.length);
  }

  private static Report report(List<Fold> folds, Counts total, int lesions, int patients,
      MaskTaxonomy taxonomy, BigInteger seed) {
    var assignments = new ArrayList<Assignment>();
    var warnings = new ArrayList<String>();
    var perFold = new LinkedHashMap<String, FoldSummary>();
    for (int i = 0; i < folds.size(); i++) {
      String name = "fold_" + i;
      Fold fold = folds.get(i);
      var lesionIds = new HashSet<String>();
      for (var group : fold.groups) {
        lesionIds.addAll(group.lesions);
        for (String id : group.ids) {
          assignments.add(new Assignment(id, i));
        }
      }
      var pixels = new LinkedHashMap<String, Long>();
      var images = new LinkedHashMap<String, Long>();
      var missing = new ArrayList<Integer>();
      for (int value = 0; value < taxonomy.size(); value++) {
        String key = Integer.toString(value);
        long amount = fold.counts.pixels[value];
        pixels.put(key, amount);
        images.put(key, fold.counts.images[value]);
        if (amount == 0) {
          missing.add(value);
        }
      }
      if (!missing.isEmpty()) {
        warnings.add(name + "_missing_classes");
      }
      perFold.put(name, new FoldSummary(fold.counts.samples, fold.groups.size(), lesionIds.size(),
          pixels, images, missing));
    }
    assignments.sort(Comparator.comparing(Assignment::sampleId));
    warnings.sort(Comparator.naturalOrder());
    return new Report("1.0", seed, folds.size(), taxonomy.version(),
        Map.of("raw_paths_in_report", false, "raw_group_identifiers_in_report", false),
        new Summary(total.samples, patients, lesions), perFold, warnings, assignments);
  }

  static Map<String, String> write(Path output, Report report) throws IOException {
    String json = "grouped_folds.json";
    String csv = "grouped_fold_assignments.csv";
    var content = new StringBuilder("sample_id,fold\r\n");
    for (Assignment row : report.assignments()) {
      content.append(Reports.csvRow(List.of(row.sampleId(), row.fold())));
    }
    Reports.writeText(output.resolve(csv), content);
    Reports.write(output.resolve(json), report);
    return Map.of("json", json, "assignments_csv", csv);
  }

  private static ToolException blocked(String reason) {
    return new ToolException("Split bloqueado. " + reason);
  }

  record Assignment(String sampleId, int fold) {}
  record Summary(int images, int patientGroups, int lesionGroups) {}
  record FoldSummary(int images, int patientGroups, int lesionGroups, Map<String, Long> classPixels,
      Map<String, Long> classImages, List<Integer> missingClassValues) {}
  record Report(String schemaVersion, BigInteger seed, int nSplits, String taxonomyVersion,
      Map<String, Boolean> privacy, Summary summary, Map<String, FoldSummary> folds, List<String> warnings,
      List<Assignment> assignments) {}

  private static final class Counts {
    private final long[] pixels;
    private final long[] images;
    private int samples;

    private Counts(int classes) {
      pixels = new long[classes];
      images = new long[classes];
    }

    private void add(Counts other) {
      samples += other.samples;
      for (int i = 0; i < pixels.length; i++) {
        pixels[i] += other.pixels[i];
        images[i] += other.images[i];
      }
    }
  }

  private static final class PatientGroup {
    private final Counts counts;
    private final List<String> ids = new ArrayList<>();
    private final HashSet<String> lesions = new HashSet<>();

    private PatientGroup(int classes) {
      counts = new Counts(classes);
    }

    private void add(String id, String lesion, long[] pixels) {
      ids.add(id);
      lesions.add(lesion);
      counts.samples++;
      for (int i = 0; i < pixels.length; i++) {
        counts.pixels[i] += pixels[i];
        if (pixels[i] > 0) {
          counts.images[i]++;
        }
      }
    }

    private double rarity(Counts total) {
      double score = 0;
      for (int i = 1; i < counts.images.length; i++) {
        score += (double) counts.images[i] / total.images[i];
      }
      return score;
    }
  }

  private static final class Fold {
    private final Counts counts;
    private final List<PatientGroup> groups = new ArrayList<>();

    private Fold(int classes) {
      counts = new Counts(classes);
    }
  }
}
