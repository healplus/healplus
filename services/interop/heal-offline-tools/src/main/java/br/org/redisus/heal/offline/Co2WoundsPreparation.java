package br.org.redisus.heal.offline;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;

/** Creates compatibility manifests for the manually obtained CO2Wounds-V2 dataset. */
final class Co2WoundsPreparation {
  private static final String DATASET = "CO2Wounds-V2";
  private static final String LICENSE = "CC BY-NC 3.0 on Mendeley v2; authors' GitHub states CC BY-NC-ND";
  private static final String DOI = "10.17632/s2w7rjwz49.2";
  private static final String PAPER = "10.1109/ICIP51287.2024.10647641";
  private static final String INSTRUCTION = "Modelo resultante e experimental e nao deve ser apresentado como IA clinica validada.";

  private Co2WoundsPreparation() {}

  static Result prepare(Path requestedRoot, Path outputDir, double valRatio, String seedText, boolean accepted)
      throws IOException {
    // The license gate intentionally precedes path inspection or dataset access.
    if (!accepted) {
      throw new ToolException("CO2Wounds-V2 tem restricao nao comercial e possivel restricao ND. "
          + "Reveja a licenca e rode novamente com --accept-non-commercial-research-license "
          + "somente para uso academico/experimental.");
    }
    if (!Double.isFinite(valRatio) || valRatio < 0 || valRatio > 1) {
      throw new ToolException("--val-ratio deve estar entre 0 e 1.");
    }
    BigInteger seed;
    try {
      seed = new BigInteger(seedText);
    } catch (NumberFormatException failure) {
      throw new ToolException("Informe um inteiro para --seed.");
    }
    if (!Files.exists(requestedRoot)) {
      throw new ToolException("Dataset CO2Wounds-V2 não encontrado. Baixe-o manualmente após revisar os termos.");
    }
    Path root = locateRoot(requestedRoot);
    Path output = outputDir.toAbsolutePath().normalize();
    ensureSafeOutputs(output, root);
    List<Map<String, Object>> train = paired(root, "train");
    List<Map<String, Object>> val = paired(root, "val");
    List<Map<String, Object>> test = Files.isDirectory(root.resolve("test"))
        ? baseRecords(DatasetImages.list(root.resolve("test"), false), "unlabeled_test") : new ArrayList<>();
    String strategy = "official_train_validation_split";
    if (train.isEmpty() || val.isEmpty()) {
      Path cocoRoot = root;
      if (!Files.isDirectory(cocoRoot.resolve("annotations")) && root.getParent() != null
          && Files.isDirectory(root.getParent().resolve("annotations"))
          && Files.isDirectory(root.getParent().resolve("imgs"))) {
        cocoRoot = root.getParent();
      }
      ensureSafeOutputs(output, cocoRoot);
      CocoWoundDataset.Split split = CocoWoundDataset.masks(cocoRoot, valRatio, seed,
          output.resolve("co2wounds_v2_generated_masks"));
      train = new ArrayList<>(split.train().stream().map(sample -> fromSample(sample, "train")).toList());
      val = new ArrayList<>(split.validation().stream().map(sample -> fromSample(sample, "val")).toList());
      Path testRoot = cocoRoot.resolve("split/test");
      if (test.isEmpty() && Files.isDirectory(testRoot)) {
        test = baseRecords(DatasetImages.list(testRoot, false), "unlabeled_test");
      }
      strategy = "deterministic_image_level_fallback_no_patient_ids";
    }
    if (train.isEmpty() || val.isEmpty()) {
      throw new ToolException("Após deduplicação seria necessário manter registros nos splits train e val; "
          + "não foram escritos manifests ou relatórios. Confira o layout oficial ou COCO.");
    }

    Dedup dedup = mergeDuplicates(train, val, output.resolve("co2wounds_v2_merged_masks"));
    if (dedup.train().isEmpty() || dedup.val().isEmpty()) {
      throw new ToolException("Após deduplicação, os splits train e val precisam conter registros; "
          + "nenhum manifest ou relatório foi escrito.");
    }
    train = dedup.train();
    val = dedup.val();
    var labeledHashes = new java.util.HashSet<String>();
    for (var row : concat(train, val)) {
      labeledHashes.add(string(row.get("image_sha256")));
    }
    List<String> testOverlap = test.stream()
        .filter(record -> !string(record.get("image_sha256")).isEmpty()
            && labeledHashes.contains(string(record.get("image_sha256"))))
        .map(record -> string(record.get("id"))).sorted().toList();
    Map<String, Object> card = new LinkedHashMap<>();
    card.put("dataset", DATASET);
    card.put("dataset_doi", DOI);
    card.put("paper_doi", PAPER);
    card.put("license", LICENSE);
    card.put("use_scope", "academic_research_prototype_only");
    card.put("commercial_use_allowed", false);
    card.put("resolved_root", root.toString());
    card.put("split_strategy", strategy);
    card.put("deduplication", dedup.stats());
    card.put("train_records", train.size());
    card.put("val_records", val.size());
    card.put("unlabeled_test_records", test.size());
    card.put("labeled_test_exact_overlap_count", testOverlap.size());
    card.put("labeled_test_exact_overlap_examples", testOverlap.subList(0, Math.min(20, testOverlap.size())));
    card.put("patient_grouping_available", false);
    card.put("patient_leakage_risk", "The public files do not expose patient identifiers; the official image-level split "
        + "cannot prove patient-level separation.");
    card.put("requires_note", INSTRUCTION);

    Reports.writeText(output.resolve("co2wounds_v2_train.jsonl"), jsonLines(train));
    Reports.writeText(output.resolve("co2wounds_v2_val.jsonl"), jsonLines(val));
    Reports.writeText(output.resolve("co2wounds_v2_unlabeled_test.jsonl"), jsonLines(test));
    Reports.write(output.resolve("co2wounds_v2_dataset_card.json"), card);
    return new Result(Map.of("dataset", DATASET, "split_strategy", strategy,
        "train_records", train.size(), "val_records", val.size(), "unlabeled_test_records", test.size(),
        "labeled_test_exact_overlap_count", testOverlap.size(), "deduplication", dedup.stats()));
  }

  private static Map<String, Object> fromSample(CocoWoundDataset.Sample sample, String split) {
    var record = base(sample.id(), sample.image(), sample.mask(), split);
    record.put("coco_annotations", sample.annotations().toString());
    return record;
  }

  private static Path locateRoot(Path root) throws IOException {
    var candidates = new ArrayList<Path>();
    candidates.add(root);
    candidates.add(root.resolve("split"));
    List<Path> children;
    try (var paths = Files.list(root)) {
      children = paths.filter(Files::isDirectory).sorted().toList();
    }
    if (children.size() == 1) {
      candidates.add(children.getFirst());
      candidates.add(children.getFirst().resolve("split"));
    }
    for (Path candidate : candidates) {
      if (Files.isDirectory(candidate.resolve("train")) && Files.isDirectory(candidate.resolve("train_anns"))) {
        return candidate;
      }
    }
    for (Path candidate : candidates) {
      if (Files.isDirectory(candidate.resolve("annotations")) && Files.isDirectory(candidate.resolve("imgs"))) {
        return candidate;
      }
    }
    return root;
  }

  private static List<Map<String, Object>> paired(Path root, String split) throws IOException {
    Path images = root.resolve(split), masks = root.resolve(split + "_anns");
    if (!Files.isDirectory(images) || !Files.isDirectory(masks)) return new ArrayList<>();
    var byStem = new TreeMap<String, Path>();
    for (Path mask : DatasetImages.list(masks, false)) {
      byStem.put(stem(mask), mask);
    }
    var records = new ArrayList<Map<String, Object>>();
    for (Path image : DatasetImages.list(images, false)) {
      Path mask = byStem.get(stem(image));
      if (mask != null) {
        records.add(base(stem(image), image, mask, split));
      }
    }
    return records;
  }

  private static List<Map<String, Object>> baseRecords(List<Path> images, String split) throws IOException {
    var records = new ArrayList<Map<String, Object>>();
    for (Path image : images) {
      records.add(base(stem(image), image, null, split));
    }
    return records;
  }

  private static Map<String, Object> base(String id, Path image, Path mask, String split) {
    var record = new LinkedHashMap<String, Object>();
    record.put("id", id);
    record.put("image", image.toString());
    record.put("dataset", DATASET);
    record.put("license", LICENSE);
    record.put("dataset_doi", DOI);
    record.put("paper_doi", PAPER);
    record.put("split", split);
    record.put("label", "wound_area");
    record.put("deidentified", true);
    record.put("use_scope", "academic_research_prototype_only");
    record.put("commercial_use_allowed", false);
    record.put("model_output_allowed", "experimental_segmentation_only");
    try {
      record.put("image_sha256", sha256(image));
      if (mask != null) {
        record.put("mask", mask.toString());
        record.put("mask_sha256", sha256(mask));
      }
    } catch (IOException failure) {
      throw new ToolException("Não foi possível calcular os hashes do dataset.");
    }
    return record;
  }

  private static Dedup mergeDuplicates(List<Map<String, Object>> train, List<Map<String, Object>> val, Path maskDir)
      throws IOException {
    var groups = new TreeMap<String, List<Map<String, Object>>>();
    for (var row : concat(train, val)) {
      groups.computeIfAbsent(string(row.get("image_sha256")), ignored -> new ArrayList<>()).add(row);
    }
    var outTrain = new ArrayList<Map<String, Object>>();
    var outVal = new ArrayList<Map<String, Object>>();
    int duplicateGroups = 0, crossSplit = 0, merged = 0;
    for (var entry : groups.entrySet()) {
      String digest = entry.getKey();
      List<Map<String, Object>> group = entry.getValue();
      boolean toVal = group.stream().anyMatch(row -> "val".equals(row.get("split")));
      long splitCount = group.stream().map(row -> row.get("split")).distinct().count();
      Map<String, Object> representative = new LinkedHashMap<>(group.stream()
          .min(Comparator.comparing(row -> string(row.get("id")))).orElseThrow());
      if (group.size() > 1) {
        duplicateGroups++;
        merged += group.size() - 1;
        if (splitCount > 1) {
          crossSplit++;
        }
        BufferedImage union = null;
        for (var row : group) {
          BufferedImage current = DatasetImages.read(Path.of(string(row.get("mask"))));
          if (union == null) {
            union = new BufferedImage(current.getWidth(), current.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
          }
          if (current.getWidth() != union.getWidth() || current.getHeight() != union.getHeight()) {
            throw new ToolException("Máscaras de imagens duplicadas têm dimensões incompatíveis.");
          }
          for (int y = 0; y < union.getHeight(); y++) {
            for (int x = 0; x < union.getWidth(); x++) {
              int old = union.getRaster().getSample(x, y, 0);
              int value = DatasetImages.luminance(current, x, y);
              union.getRaster().setSample(x, y, 0, Math.max(old, value));
            }
          }
        }
        Path mask = maskDir.resolve(digest + ".png");
        var png = new ByteArrayOutputStream();
        if (!ImageIO.write(union, "png", png)) {
          throw new IOException("PNG writer unavailable");
        }
        Reports.writeBytes(mask, png.toByteArray());
        representative.put("id", string(representative.get("id")) + "_merged");
        representative.put("mask", mask.toString());
        representative.put("mask_sha256", sha256(mask));
        representative.put("split", toVal ? "val" : "train");
        representative.put("source_ids", group.stream().map(row -> string(row.get("id"))).sorted().toList());
        representative.put("merged_annotation_count", group.size());
        representative.put("deduplication_group", digest);
      } else {
        representative.put("split", toVal ? "val" : "train");
        representative.put("deduplication_group", digest);
      }
      (toVal ? outVal : outTrain).add(representative);
    }
    var stats = new LinkedHashMap<String, Object>();
    stats.put("input_records", train.size() + val.size());
    stats.put("output_unique_images", groups.size());
    stats.put("duplicate_image_groups", duplicateGroups);
    stats.put("cross_split_duplicate_groups", crossSplit);
    stats.put("merged_annotation_records", merged);
    stats.put("policy", "union_masks_and_assign_cross_split_groups_to_validation");
    return new Dedup(outTrain, outVal, stats);
  }

  private static void ensureSafeOutputs(Path output, Path inputRoot) throws IOException {
    var inputDirs = new ArrayList<Path>();
    for (String name : List.of("train", "train_anns", "val", "val_anns", "test", "imgs", "annotations")) {
      Path input = inputRoot.resolve(name);
      if (Files.isDirectory(input)) {
        inputDirs.add(input.toRealPath());
      }
    }
    Path nestedTest = inputRoot.resolve("split/test");
    if (Files.isDirectory(nestedTest)) {
      inputDirs.add(nestedTest.toRealPath());
    }
    var destinations = List.of(
        output.resolve("co2wounds_v2_train.jsonl"),
        output.resolve("co2wounds_v2_val.jsonl"),
        output.resolve("co2wounds_v2_unlabeled_test.jsonl"),
        output.resolve("co2wounds_v2_dataset_card.json"),
        output.resolve("co2wounds_v2_generated_masks"),
        output.resolve("co2wounds_v2_merged_masks"));
    for (Path destination : destinations) {
      Path resolved = prospective(destination);
      for (Path input : inputDirs) {
        if (resolved.startsWith(input) || input.startsWith(resolved)) {
          throw new ToolException("A saída não pode sobrescrever pastas de entrada do dataset.");
        }
      }
    }
  }

  private static String jsonLines(List<Map<String, Object>> records) {
    var lines = new StringBuilder();
    for (var record : records) lines.append(OfflineTools.JSON.writeValueAsString(record)).append('\n');
    return lines.toString();
  }

  private static Path prospective(Path path) throws IOException {
    Path absolute = path.toAbsolutePath().normalize();
    Path existing = absolute;
    while (existing != null && !Files.exists(existing)) existing = existing.getParent();
    if (existing == null) return absolute;
    return existing.toRealPath().resolve(existing.relativize(absolute)).normalize();
  }

  private static String sha256(Path path) throws IOException {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      try (var in = Files.newInputStream(path)) {
        byte[] buffer = new byte[1024 * 1024];
        for (int read; (read = in.read(buffer)) >= 0;) if (read > 0) digest.update(buffer, 0, read);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static List<Map<String, Object>> concat(List<Map<String, Object>> a, List<Map<String, Object>> b) {
    var result = new ArrayList<Map<String, Object>>(a);
    result.addAll(b);
    return result;
  }
  private static String stem(Path path) {
    String name = path.getFileName().toString();
    return name.substring(0, name.lastIndexOf('.'));
  }
  private static String string(Object value) {
    return value == null ? "" : value.toString();
  }

  record Result(Map<String, Object> summary) {}
  private record Dedup(List<Map<String, Object>> train, List<Map<String, Object>> val, Map<String, Object> stats) {}
}
