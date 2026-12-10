package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

final class BinaryDatasetManifest {
  private BinaryDatasetManifest() {}

  static Counts write(Path images, Path masks, Path output, String dataset, String license, String split)
      throws IOException {
    var imageFiles = byStem(images);
    var maskFiles = byStem(masks);
    Path target = output.toAbsolutePath().normalize();
    verifyDestination(target, imageFiles, maskFiles);
    int matched = 0;
    var lines = new StringBuilder();
    for (var entry : imageFiles.entrySet()) {
      Path mask = maskFiles.get(entry.getKey());
      if (mask == null) {
        continue;
      }
      var record = new LinkedHashMap<String, Object>();
      record.put("id", entry.getKey());
      record.put("image", entry.getValue().toString());
      record.put("mask", mask.toString());
      record.put("dataset", dataset);
      record.put("license", license);
      record.put("split", split);
      record.put("label", "wound_area");
      record.put("deidentified", true);
      record.put("professional_mask_review", "source_dataset_or_pending");
      lines.append(OfflineTools.JSON.writeValueAsString(record)).append('\n');
      matched++;
    }
    Reports.writeText(target, lines);
    return new Counts(matched, imageFiles.size() - matched);
  }

  private static void verifyDestination(Path target, Map<String, Path> images, Map<String, Path> masks) {
    for (var paths : java.util.List.of(images, masks)) {
      if (paths.values().stream().map(path -> path.toAbsolutePath().normalize()).anyMatch(target::equals)) {
        throw new ToolException("O caminho de saída precisa ser diferente de todas as imagens e máscaras.");
      }
    }
  }

  private static Map<String, Path> byStem(Path root) throws IOException {
    var files = new TreeMap<String, Path>();
    for (Path path : DatasetImages.list(root, false)) {
      String name = path.getFileName().toString();
      String stem = name.substring(0, name.lastIndexOf('.'));
      if (files.putIfAbsent(stem, path) != null) {
        throw new ToolException("Há mais de um arquivo com o mesmo nome-base na pasta de entrada.");
      }
    }
    return files;
  }

  record Counts(int paired, int missingMasks) {}
}
