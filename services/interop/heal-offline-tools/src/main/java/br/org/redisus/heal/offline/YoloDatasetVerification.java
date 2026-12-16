package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Audits the YOLO detection layout without decoding photos or reporting names and paths. */
final class YoloDatasetVerification {
  private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "bmp", "tif", "tiff", "webp");
  private static final int MAX_LABEL_BYTES = 1024 * 1024;
  private static final int MAX_DIRECTORY_ENTRIES = 100_000;
  private static final double ROUNDING_TOLERANCE = 1e-6;
  private static final Pattern CLASS_ID = Pattern.compile("[0-9]{1,10}");
  private static final Pattern DECIMAL = Pattern.compile("[+]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?");

  private YoloDatasetVerification() {}

  static Report verify(Path root, int classes, boolean includeTest) throws IOException {
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
      throw new ToolException("Informe a raiz local autorizada do dataset YOLO.");
    }
    Path directory = root.toRealPath();
    var splits = new LinkedHashMap<String, Split>();
    for (String name : includeTest ? List.of("train", "val", "test") : List.of("train", "val")) {
      splits.put(name, verifySplit(directory.resolve(name), classes));
    }
    return new Report(classes, splits, splits.values().stream().allMatch(Split::valid));
  }

  private static Split verifySplit(Path split, int classes) throws IOException {
    Index images = index(split.resolve("images"), IMAGE_EXTENSIONS);
    Index labels = index(split.resolve("labels"), Set.of("txt"));
    int missingLabels = 0;
    int missingImages = 0;
    int caseMismatches = 0;
    int validPairs = 0;
    int invalidLabels = 0;
    int negativeImages = 0;
    for (var entry : images.files.entrySet()) {
      String key = entry.getKey();
      Entry annotation = labels.files.get(key);
      if (annotation == null) {
        missingLabels++;
      } else if (images.duplicates.contains(key) || labels.duplicates.contains(key)) {
        continue;
      } else if (!entry.getValue().stem.equals(annotation.stem)) {
        caseMismatches++;
      } else {
        int boxes = boxes(annotation.path, classes);
        if (boxes < 0) {
          invalidLabels++;
        } else {
          validPairs++;
          if (boxes == 0) {
            negativeImages++;
          }
        }
      }
    }
    for (String key : labels.files.keySet()) {
      if (!images.files.containsKey(key)) {
        missingImages++;
      }
    }
    int blockedEntries = images.blocked + labels.blocked;
    int duplicates = images.duplicates.size() + labels.duplicates.size();
    boolean valid = images.available && labels.available && blockedEntries == 0 && duplicates == 0
        && validPairs > 0 && invalidLabels == 0 && caseMismatches == 0 && missingImages == 0 && missingLabels == 0;
    return new Split(images.available, labels.available, images.count, labels.count, validPairs,
        negativeImages, missingLabels, missingImages, duplicates, caseMismatches, blockedEntries, invalidLabels, valid);
  }

  private static Index index(Path directory, Set<String> extensions) throws IOException {
    var files = new HashMap<String, Entry>();
    var duplicates = new HashSet<String>();
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !directory.toRealPath().equals(directory)) {
      return new Index(false, files, duplicates, 0, 0);
    }
    int count = 0;
    int blocked = 0;
    int seen = 0;
    try (var entries = Files.newDirectoryStream(directory)) {
      for (Path path : entries) {
        if (++seen > MAX_DIRECTORY_ENTRIES) {
          throw new ToolException("Uma pasta do dataset YOLO excede 100 mil entradas.");
        }
        String file = path.getFileName().toString();
        int dot = file.lastIndexOf('.');
        if (dot < 1 || !extensions.contains(file.substring(dot + 1).toLowerCase(Locale.ROOT))) {
          continue;
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          blocked++;
          continue;
        }
        count++;
        String stem = file.substring(0, dot);
        String key = stem.toLowerCase(Locale.ROOT);
        if (files.putIfAbsent(key, new Entry(stem, path)) != null) {
          duplicates.add(key);
        }
      }
    }
    return new Index(true, files, duplicates, count, blocked);
  }

  private static int boxes(Path label, int classes) {
    try (var channel = Files.newByteChannel(label, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
      byte[] bytes = Channels.newInputStream(channel).readNBytes(MAX_LABEL_BYTES + 1);
      if (bytes.length > MAX_LABEL_BYTES) {
        return -1;
      }
      String body = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
      int count = 0;
      for (String line : body.split("\\R")) {
        if (line.isBlank()) {
          continue;
        }
        String[] columns = line.strip().split("\\s+");
        if (columns.length != 5 || !CLASS_ID.matcher(columns[0]).matches()
            || Long.parseLong(columns[0]) >= classes
            || !validAxis(columns[1], columns[3]) || !validAxis(columns[2], columns[4])) {
          return -1;
        }
        count++;
      }
      return count;
    } catch (IOException | NumberFormatException failure) {
      return -1;
    }
  }

  private static boolean validAxis(String center, String extent) {
    if (center.length() > 64 || extent.length() > 64
        || !DECIMAL.matcher(center).matches() || !DECIMAL.matcher(extent).matches()) {
      return false;
    }
    double coordinate = Double.parseDouble(center);
    double size = Double.parseDouble(extent);
    return coordinate >= 0 && coordinate <= 1 && size > 0 && size <= 1
        && coordinate - size / 2 >= -ROUNDING_TOLERANCE && coordinate + size / 2 <= 1 + ROUNDING_TOLERANCE;
  }

  record Report(int classes, Map<String, Split> splits, boolean valid) {}
  record Split(boolean imagesDirectory, boolean labelsDirectory, int images, int labels, int validPairs,
      int negativeImages, int imagesWithoutLabel, int labelsWithoutImage, int duplicateStems, int caseMismatches,
      int blockedEntries, int invalidLabels, boolean valid) {}
  private record Entry(String stem, Path path) {}
  private record Index(boolean available, Map<String, Entry> files, Set<String> duplicates, int count, int blocked) {}
}
