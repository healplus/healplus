package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Privacy-minimized discovery of paired images and segmentation masks. */
final class SegmentationSamples {
  private static final Set<String> IMAGE_EXTENSIONS =
      Set.of("jpg", "jpeg", "png", "bmp", "tif", "tiff", "webp");
  private static final Pattern MASK_SUFFIX = Pattern.compile("(?i)(?:[_-](?:mask|label))$");

  private SegmentationSamples() {}

  static Discovery discover(Path root, String imageDir, String maskDir, Path manifest)
      throws IOException {
    Path base = root.toAbsolutePath().normalize();
    if (manifest != null) {
      var samples = new ArrayList<Sample>();
      List<JsonNode> records = DatasetManifest.records(manifest, "samples", "records");
      for (int i = 0; i < records.size(); i++) {
        JsonNode row = records.get(i);
        String image = DatasetManifest.first(row, "image", "image_path");
        String mask = DatasetManifest.first(row, "mask", "mask_path", "label_path");
        String key = DatasetManifest.first(row, "id");
        if (key.isEmpty()) key = image.isEmpty() ? "manifest-row-" + i : image;
        String patient = first(row, "patient_id", "patient");
        String lesion = first(row, "lesion_id", "wound_id", "case_id");
        String device = first(row, "device_id", "device");
        String rawSplit = DatasetManifest.first(row, "split").strip().toLowerCase(Locale.ROOT);
        String split =
            rawSplit.isEmpty()
                ? null
                : knownSplit(rawSplit)
                    ? rawSplit
                    : "split-" + DatasetManifest.shortDigest(rawSplit);
        samples.add(
            new Sample(
                DatasetManifest.sampleId(key),
                DatasetManifest.resolve(base, image),
                mask.isBlank() ? null : DatasetManifest.resolve(base, mask),
                token("patient", patient),
                token("lesion", lesion),
                split,
                token("device", device)));
      }
      return new Discovery(List.copyOf(samples), List.of());
    }

    Path imageRoot = base.resolve(imageDir);
    Path maskRoot = base.resolve(maskDir);
    List<Path> images = listFollowingFiles(imageRoot);
    List<Path> masks = listFollowingFiles(maskRoot);
    var masksByKey = new TreeMap<String, Path>();
    for (Path path : masks) masksByKey.put(pairKey(path, maskRoot), path);
    var samples = new ArrayList<Sample>();
    var matched = new java.util.HashSet<String>();
    for (Path path : images) {
      String key = pairKey(path, imageRoot);
      Path mask = masksByKey.get(key);
      if (mask != null) matched.add(key);
      samples.add(new Sample(DatasetManifest.sampleId(key), path, mask, null, null, null, null));
    }
    var orphanIds =
        masksByKey.keySet().stream()
            .filter(key -> !matched.contains(key))
            .map(key -> DatasetManifest.sampleId("orphan-mask:" + key))
            .toList();
    return new Discovery(List.copyOf(samples), orphanIds);
  }

  private static List<Path> listFollowingFiles(Path root) throws IOException {
    if (!Files.isDirectory(root)) return List.of();
    try (var paths = Files.walk(root)) {
      return paths
          .filter(Files::isRegularFile)
          .filter(path -> IMAGE_EXTENSIONS.contains(DatasetImages.extension(path)))
          .sorted()
          .toList();
    } catch (java.io.UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  private static boolean knownSplit(String value) {
    return Set.of("train", "training", "val", "valid", "validation", "dev", "test", "testing")
        .contains(value);
  }

  private static String pairKey(Path path, Path base) {
    Path relative = base.relativize(path);
    String name =
        MASK_SUFFIX
            .matcher(relative.getFileName().toString().replaceFirst("\\.[^.]*$", ""))
            .replaceFirst("");
    Path parent = relative.getParent();
    return (parent == null ? Path.of(name) : parent.resolve(name))
        .toString()
        .replace('\\', '/')
        .toLowerCase(Locale.ROOT);
  }

  private static String first(JsonNode row, String... keys) {
    String value = DatasetManifest.first(row, keys);
    return value == null ? "" : value;
  }

  private static String token(String kind, String value) {
    String normalized = value == null ? "" : value.strip();
    return normalized.isEmpty()
        ? null
        : HexFormat.of()
            .formatHex(
                ArtifactFetcher.sha256()
                    .digest((kind + ":" + normalized).getBytes(StandardCharsets.UTF_8)),
                0,
                8);
  }

  record Discovery(List<Sample> samples, List<String> orphanMaskIds) {}

  record Sample(
      String sampleId,
      Path imagePath,
      Path maskPath,
      String patientToken,
      String lesionToken,
      String split,
      String deviceToken) {}
}
