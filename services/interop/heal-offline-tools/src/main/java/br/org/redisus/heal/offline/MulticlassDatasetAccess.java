package br.org.redisus.heal.offline;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Audited dataset boundary shared with the experimental native Java trainer. */
public final class MulticlassDatasetAccess {
  private MulticlassDatasetAccess() {}

  public record Sample(
      String sampleId, Path image, Path mask, String patientToken, String lesionToken) {}

  public record Pixels(BufferedImage image, byte[][] mask) {}

  public record Palette(int classes, int ignoreIndex, String version, int[] colors) {}

  public record Prepared(
      List<Sample> training,
      List<Sample> validation,
      int classes,
      int ignoreIndex,
      String taxonomyVersion,
      List<String> classNames,
      Map<String, Object> audit) {}

  public static Palette palette(Path file) throws IOException {
    var taxonomy = MaskTaxonomy.load(file);
    int[] colors = new int[256];
    for (int i = 0; i < colors.length; i++) colors[i] = taxonomy.color(i);
    return new Palette(taxonomy.size(), taxonomy.ignoreIndex(), taxonomy.version(), colors);
  }

  public static List<Sample> discover(Path root, Path manifest) throws IOException {
    return SegmentationSamples.discover(root, "images", "masks", manifest).samples().stream()
        .map(MulticlassDatasetAccess::sample)
        .toList();
  }

  private static Sample sample(SegmentationSamples.Sample sample) {
    return new Sample(
        sample.sampleId(),
        sample.imagePath(),
        sample.maskPath(),
        sample.patientToken(),
        sample.lesionToken());
  }

  /** Shared bounded decoder for training, annotation and local review. */
  public static BufferedImage readRgb(Path path) throws IOException {
    return SegmentationMaskReview.orient(
        SegmentationMaskReview.rgb(DatasetImages.read(path)),
        SegmentationAuditProperties.exifOrientation(path));
  }

  public static Pixels load(Sample sample) throws IOException {
    if (sample.mask() == null) throw new IOException("Máscara ausente.");
    BufferedImage original = readRgb(sample.image());
    IndexedMask indexed = IndexedMask.read(sample.mask());
    if (indexed.width() != original.getWidth() || indexed.height() != original.getHeight())
      throw new IOException("Imagem e máscara precisam ter as mesmas dimensões.");
    byte[][] pixels = new byte[indexed.height()][indexed.width()];
    for (int y = 0; y < pixels.length; y++)
      System.arraycopy(indexed.values(), y * indexed.width(), pixels[y], 0, indexed.width());
    return new Pixels(original, pixels);
  }

  public static Prepared prepare(
      Path root, Path manifest, Path taxonomyFile, Path folds, int validationFold)
      throws IOException {
    var taxonomy = MaskTaxonomy.load(taxonomyFile);
    if (!taxonomy.clinicallyValidated())
      throw new IOException("A taxonomia requer validação clínica antes do treino.");
    var discovery = SegmentationSamples.discover(root, "images", "masks", manifest);
    var report = SegmentationDatasetAudit.audit(discovery, taxonomy);
    if (!((List<?>) report.get("release_blockers")).isEmpty())
      throw new IOException("A auditoria identificou impedimentos para o treino.");
    var assignments = new HashMap<String, Integer>();
    for (var row : DatasetManifest.records(folds)) {
      String id = row.path("sample_id").asString("");
      int fold;
      try {
        fold = Integer.parseInt(row.path("fold").asString(""));
      } catch (NumberFormatException failure) {
        throw new IOException("Arquivo de folds inválido.");
      }
      if (fold < 0 || assignments.putIfAbsent(id, fold) != null)
        throw new IOException("Folds repetidos ou inválidos.");
    }
    Set<String> ids = new HashSet<>();
    discovery.samples().forEach(item -> ids.add(item.sampleId()));
    if (ids.size() != discovery.samples().size() || !ids.equals(assignments.keySet()))
      throw new IOException("Os folds precisam cobrir exatamente as amostras auditadas.");
    var train = new ArrayList<Sample>();
    var validation = new ArrayList<Sample>();
    var groups = new HashMap<String, Integer>();
    for (var item : discovery.samples()) {
      int fold = assignments.get(item.sampleId());
      for (String group :
          List.of("patient:" + item.patientToken(), "lesion:" + item.lesionToken())) {
        Integer previous = groups.putIfAbsent(group, fold);
        if (previous != null && previous != fold) throw new IOException("Um grupo cruza folds.");
      }
      (fold == validationFold ? validation : train).add(sample(item));
    }
    var json = OfflineTools.JSON.valueToTree(report).path("duplicates");
    for (var group : json.path("exact_duplicate_groups")) {
      var assigned = new HashSet<Integer>();
      group.forEach(id -> assigned.add(assignments.get(id.asString())));
      if (assigned.size() > 1) throw new IOException("Duplicatas exatas cruzam folds.");
    }
    for (var pair : json.path("near_duplicate_pairs")) {
      if (!assignments
          .get(pair.path("left_sample_id").asString())
          .equals(assignments.get(pair.path("right_sample_id").asString())))
        throw new IOException("Possíveis duplicatas próximas cruzam folds.");
    }
    if (train.isEmpty() || validation.isEmpty())
      throw new IOException("Treino e validação precisam conter amostras.");
    return new Prepared(
        List.copyOf(train),
        List.copyOf(validation),
        taxonomy.size(),
        taxonomy.ignoreIndex(),
        taxonomy.version(),
        taxonomy.trainableKeys(),
        report);
  }
}
