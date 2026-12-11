package br.org.redisus.heal.offline;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import tools.jackson.databind.JsonNode;

/** COCO fallback reader for the archived CO2Wounds-V2 preparation script. */
final class CocoWoundDataset {
  private CocoWoundDataset() {}

  record Split(List<Sample> train, List<Sample> validation) {}
  record Sample(String id, Path image, Path mask, Path annotations) {}

  static Split masks(Path root, double valRatio, BigInteger seed, Path generatedMaskDir) throws IOException {
    Path dataset = root.toAbsolutePath().normalize();
    Path annotationsDir = dataset.resolve("annotations");
    Path imageDir = dataset.resolve("imgs");
    if (!Files.isDirectory(annotationsDir) || !Files.isDirectory(imageDir)) {
      return new Split(List.of(), List.of());
    }

    List<Path> jsonFiles;
    try (var paths = Files.list(annotationsDir)) {
      jsonFiles = paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
          .filter(p -> p.getFileName().toString().endsWith(".json"))
          .sorted().toList();
    }
    if (jsonFiles.isEmpty()) {
      return new Split(List.of(), List.of());
    }
    Path annotationFile = jsonFiles.stream()
        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).contains("merged"))
        .findFirst().orElse(jsonFiles.getFirst());
    Path output = generatedMaskDir.toAbsolutePath().normalize();
    ensureSafeOutput(output, annotationsDir, imageDir);

    JsonNode payload = OfflineTools.JSON.readTree(annotationFile.toFile());
    Map<Object, List<JsonNode>> byImage = new HashMap<>();
    for (JsonNode annotation : payload.path("annotations")) {
      byImage.computeIfAbsent(key(annotation.path("image_id")), ignored -> new ArrayList<>()).add(annotation);
    }

    List<Sample> records = new ArrayList<>();
    Set<String> outputStems = new HashSet<>();
    Path realImages = imageDir.toRealPath();
    for (JsonNode item : payload.path("images")) {
      String filename = item.path("file_name").asString("");
      if (filename.isBlank()) {
        continue;
      }
      Path image = safeImagePath(imageDir, realImages, filename);
      JsonNode idNode = item.path("id");
      List<JsonNode> imageAnnotations = byImage.getOrDefault(key(idNode), List.of());
      if (!Files.isRegularFile(image) || imageAnnotations.isEmpty()) {
        continue;
      }
      String stem = stem(image);
      String id = idNode.isNumber() && idNode.decimalValue().signum() == 0 ? stem : idNode.asString(stem);
      if (!outputStems.add(stem.toLowerCase(Locale.ROOT))) {
        throw new ToolException("Há imagens COCO com o mesmo nome-base para a máscara gerada.");
      }
      Path mask = output.resolve(stem + ".png");
      int[] dimensions = dimensions(item, image);
      writeMask(imageAnnotations, dimensions[0], dimensions[1], mask);
      records.add(new Sample(id, image, mask, annotationFile));
    }

    PythonShuffle.shuffle(records, seed);
    int count = records.isEmpty() ? 0 : Math.max(1, (int) (records.size() * valRatio));
    count = Math.min(count, records.size());
    List<Sample> validation = List.copyOf(records.subList(0, count));
    List<Sample> train = List.copyOf(records.subList(count, records.size()));
    return new Split(train, validation);
  }

  private static Path safeImagePath(Path imageDir, Path realImages, String filename) throws IOException {
    Path supplied;
    try {
      supplied = Path.of(filename);
    } catch (InvalidPathException invalid) {
      throw new ToolException("Nome de imagem COCO inválido.");
    }
    Path image = imageDir.resolve(supplied).normalize();
    if (supplied.isAbsolute() || !image.startsWith(imageDir)
        || (Files.exists(image) && !image.toRealPath().startsWith(realImages))) {
      throw new ToolException("As imagens COCO precisam ficar dentro da pasta imgs.");
    }
    return image;
  }

  private static void ensureSafeOutput(Path output, Path annotations, Path images) throws IOException {
    Path resolved = resolveProspective(output);
    if (overlaps(resolved, annotations.toRealPath()) || overlaps(resolved, images.toRealPath())) {
      throw new IOException("generated mask directory overlaps COCO source data");
    }
  }

  private static Path resolveProspective(Path path) throws IOException {
    Path existing = path;
    while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
      existing = existing.getParent();
    }
    if (existing == null) {
      return path;
    }
    Path real = existing.toRealPath();
    return real.resolve(existing.relativize(path)).normalize();
  }

  private static boolean overlaps(Path a, Path b) {
    return a.startsWith(b) || b.startsWith(a);
  }

  private static int[] dimensions(JsonNode item, Path image) throws IOException {
    int width = item.path("width").asInt(0);
    int height = item.path("height").asInt(0);
    if (width == 0 || height == 0) {
      BufferedImage decoded = DatasetImages.read(image);
      return new int[] {decoded.getWidth(), decoded.getHeight()};
    }
    DatasetImages.validateSize(width, height);
    return new int[] {width, height};
  }

  private static void writeMask(List<JsonNode> annotations, int width, int height, Path target) throws IOException {
    BufferedImage mask = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    for (JsonNode annotation : annotations) {
      JsonNode segmentation = annotation.get("segmentation");
      // Legacy Python path ignores compressed/uncompressed COCO RLE objects.
      if (segmentation == null || !segmentation.isArray()) {
        continue;
      }
      for (JsonNode polygonNode : segmentation) {
        int coordinateCount = polygonNode.isArray() ? polygonNode.size() - polygonNode.size() % 2 : 0;
        if (coordinateCount < 6) {
          continue;
        }
        double[] coordinates = new double[coordinateCount];
        for (int i = 0; i < coordinates.length; i++) {
          coordinates[i] = polygonNode.get(i).asDouble(Double.NaN);
        }
        CocoPolygonRasterizer.fill(mask, coordinates);
      }
    }
    try (var encoded = new ByteArrayOutputStream()) {
      if (!ImageIO.write(mask, "png", encoded)) {
        throw new IOException("PNG writer unavailable");
      }
      Reports.writeBytes(target, encoded.toByteArray());
    }
  }

  private static Object key(JsonNode id) {
    if (id.isNumber()) {
      return id.decimalValue().stripTrailingZeros();
    }
    return id.asString(null);
  }

  private static String stem(Path path) {
    String name = path.getFileName().toString();
    int dot = name.lastIndexOf('.');
    return dot > 0 ? name.substring(0, dot) : name;
  }
}
