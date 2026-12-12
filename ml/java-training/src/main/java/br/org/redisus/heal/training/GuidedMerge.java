package br.org.redisus.heal.training;

import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.node.ObjectNode;

/** Builds a combined, path-free review workspace from authorized source directories. */
public final class GuidedMerge {
  private GuidedMerge() {}

  public static int run(String[] args) {
    try {
      if (args.length == 2
          && "merge-guided-workspaces".equals(args[0])
          && "--help".equals(args[1])) {
        System.out.println(
            "merge-guided-workspaces --image-group LABEL=PATH... --reviewed-workspace PATH..."
                + " --output PATH --confirm-authorized-data");
        return 0;
      }
      Options options = parse(args);
      if (!options.confirmed()) {
        System.err.println("Combinação bloqueada sem --confirm-authorized-data.");
        return 2;
      }
      Map<String, Path> groups = new LinkedHashMap<>();
      for (var entry : options.groups())
        if (groups.putIfAbsent(entry.getKey(), entry.getValue()) != null) {
          System.err.println("Os rótulos de --image-group devem ser únicos.");
          return 2;
        }
      var result = build(groups, options.reviewed(), options.output());
      System.out.println(
          TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result));
      return 0;
    } catch (TrainingFailure | IllegalArgumentException | IOException failure) {
      System.err.println(
          "Combinação interrompida com segurança. Confira as opções, imagens, manifestos e"
              + " permissões.");
      return 1;
    }
  }

  private static Map<String, Object> build(
      Map<String, Path> imageGroups, List<Path> reviewedRoots, Path outputPath) throws IOException {
    if (imageGroups.isEmpty() || reviewedRoots.isEmpty())
      throw new IllegalArgumentException(
          "informe ao menos um grupo de imagens e um workspace revisado");
    Path output = GuidedFiles.destination(outputPath);
    for (Path path : imageGroups.values()) {
      Path source = requireDirectory(path, "image group does not exist");
      if (output.startsWith(source) || source.startsWith(output))
        throw new IllegalArgumentException("output and image group must not overlap");
    }
    for (Path path : reviewedRoots) {
      Path source = requireDirectory(path, "reviewed workspace does not exist");
      if (output.startsWith(source) || source.startsWith(output))
        throw new IllegalArgumentException("output and reviewed workspace must not overlap");
    }
    if (Files.exists(output.resolve("annotation_progress.json"), LinkOption.NOFOLLOW_LINKS))
      throw new IllegalArgumentException("combined workspace already exists");
    if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
      if (Files.isSymbolicLink(output) || !Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS))
        throw new IllegalArgumentException("output workspace path is unsafe");
      try (var existing = Files.list(output)) {
        if (existing.findAny().isPresent())
          throw new IllegalArgumentException("output workspace directory must be empty");
      }
    }

    var approved = approvedMasks(reviewedRoots);
    Path normalizedDir = output.resolve("normalized_images");
    Path masksDir = output.resolve("human_masks");
    Path pseudoDir = output.resolve("pseudo_masks");
    Files.createDirectories(normalizedDir);
    Files.createDirectories(masksDir);
    Files.createDirectories(pseudoDir);
    var discovered = new LinkedHashMap<String, MergeItem>();
    long inputCount = 0;
    for (var group : imageGroups.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
      Path root = requireDirectory(group.getValue(), "image group does not exist");
      List<Path> paths = imagePaths(root);
      if (paths.isEmpty())
        throw new IllegalArgumentException("image group is empty: " + group.getKey());
      for (Path imagePath : paths) {
        inputCount++;
        String hash = GuidedFiles.sha256(imagePath);
        MergeItem existing = discovered.get(hash);
        if (existing != null) {
          existing.groups().add(group.getKey());
          continue;
        }
        String id = "sample-" + hash.substring(0, 16);
        BufferedImage oriented = MulticlassDatasetAccess.readRgb(imagePath);
        Path destination = normalizedDir.resolve(id + ".png");
        GuidedFiles.png(destination, oriented, false);
        var groups = new LinkedHashSet<String>();
        groups.add(group.getKey());
        discovered.put(hash, new MergeItem(id, hash, groups));
      }
    }
    var records = TrainingCli.JSON.createArrayNode();
    int approvedCount = 0;
    for (MergeItem value :
        discovered.values().stream().sorted(Comparator.comparing(MergeItem::sha256)).toList()) {
      ObjectNode record = TrainingCli.JSON.createObjectNode();
      record.put("sample_id", value.id());
      record.put("image_sha256", value.sha256());
      record.put("normalized_image", "normalized_images/" + value.id() + ".png");
      record.set(
          "source_groups", TrainingCli.JSON.valueToTree(value.groups().stream().sorted().toList()));
      record.put("status", "unlabeled");
      record.put("updated_at", Instant.now().toString());
      Path approvedMask = approved.get(value.sha256());
      if (approvedMask != null) {
        BufferedImage mask = GuidedFiles.readImage(approvedMask);
        if (mask == null) throw new IOException("a reviewed mask could not be decoded");
        Path destination = masksDir.resolve(value.id() + ".png");
        Path normalizedImage = normalizedDir.resolve(value.id() + ".png");
        BufferedImage normalized = GuidedFiles.readImage(normalizedImage);
        if (normalized == null
            || normalized.getWidth() != mask.getWidth()
            || normalized.getHeight() != mask.getHeight())
          throw new IllegalArgumentException("reviewed mask dimensions do not match the image");
        BufferedImage gray =
            new BufferedImage(mask.getWidth(), mask.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < mask.getHeight(); y++)
          for (int x = 0; x < mask.getWidth(); x++)
            gray.getRaster()
                .setSample(
                    x,
                    y,
                    0,
                    mask.getRaster().getNumBands() > 1
                        ? (mask.getRGB(x, y) & 255)
                        : mask.getRaster().getSample(x, y, 0));
        GuidedFiles.png(destination, gray, false);
        record.put("human_mask", "human_masks/" + value.id() + ".png");
        record.put("status", "approved");
        record.put("provenance", "human_reviewed_import");
        approvedCount++;
      }
      records.add(record);
    }
    ObjectNode manifest = TrainingCli.JSON.createObjectNode();
    manifest.put("schema_version", "1.0");
    manifest.put("updated_at", Instant.now().toString());
    ObjectNode privacy = manifest.putObject("privacy");
    privacy.put("raw_source_paths_stored", false);
    privacy.put("raw_identifiers_stored", false);
    privacy.put("normalized_images_have_exif", false);
    manifest.set(
        "source_groups",
        TrainingCli.JSON.valueToTree(imageGroups.keySet().stream().sorted().toList()));
    manifest.set("records", records);
    Path manifestPath = output.resolve("annotation_progress.json");
    GuidedFiles.json(manifestPath, manifest, false);
    return Map.of(
        "workspace",
        "created",
        "source_groups",
        imageGroups.keySet().stream().sorted().toList(),
        "unique_images",
        discovered.size(),
        "approved_human_masks",
        approvedCount,
        "unlabeled_images",
        discovered.size() - approvedCount,
        "duplicate_images_removed",
        inputCount - discovered.size());
  }

  private static Map<String, Path> approvedMasks(List<Path> roots) throws IOException {
    var result = new LinkedHashMap<String, Path>();
    for (Path path : roots) {
      GuidedWorkspace workspace = GuidedWorkspace.open(path);
      for (GuidedWorkspace.Item item : workspace.items()) {
        if (!"approved".equals(item.status())
            || !item.sha256().matches("[0-9a-f]{64}")
            || !Files.isRegularFile(item.humanMask(), LinkOption.NOFOLLOW_LINKS)) continue;
        Path previous = result.putIfAbsent(item.sha256(), item.humanMask());
        if (previous != null && !sameMask(previous, item.humanMask()))
          throw new IllegalArgumentException(
              "conflicting reviewed masks for image " + item.sha256().substring(0, 16));
      }
    }
    return result;
  }

  private static boolean sameMask(Path first, Path second) throws IOException {
    BufferedImage a = GuidedFiles.readImage(first), b = GuidedFiles.readImage(second);
    if (a == null || b == null || a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight())
      return false;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++)
        if ((a.getRaster().getSample(x, y, 0) > 0) != (b.getRaster().getSample(x, y, 0) > 0))
          return false;
    return true;
  }

  private static List<Path> imagePaths(Path root) throws IOException {
    var paths = new ArrayList<Path>();
    try (var walk = Files.walk(root)) {
      walk.filter(
              p ->
                  !Files.isSymbolicLink(p)
                      && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                      && supported(p))
          .forEach(paths::add);
    }
    paths.sort(Comparator.comparing(p -> root.relativize(p).toString().toLowerCase(Locale.ROOT)));
    return paths;
  }

  private static boolean supported(Path path) {
    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
    return List.of(".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff", ".webp").stream()
        .anyMatch(name::endsWith);
  }

  private static Path requireDirectory(Path path, String message) throws IOException {
    if (path == null
        || Files.isSymbolicLink(path)
        || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
      throw new IllegalArgumentException(message);
    return path.toRealPath(LinkOption.NOFOLLOW_LINKS);
  }

  private static Options parse(String[] args) {
    if (args.length == 0 || !"merge-guided-workspaces".equals(args[0]))
      throw new IllegalArgumentException(
          "uso: merge-guided-workspaces --image-group LABEL=PATH --reviewed-workspace PATH --output"
              + " PATH --confirm-authorized-data");
    var groups = new ArrayList<Map.Entry<String, Path>>();
    var reviewed = new ArrayList<Path>();
    Path output = null;
    boolean confirmed = false;
    for (int i = 1; i < args.length; i++) {
      String arg = args[i];
      if (arg.equals("--confirm-authorized-data")) {
        confirmed = true;
        continue;
      }
      if (i + 1 >= args.length) throw new IllegalArgumentException("faltou valor para " + arg);
      String value = args[++i];
      switch (arg) {
        case "--image-group" -> {
          int split = value.indexOf('=');
          if (split < 1 || split == value.length() - 1)
            throw new IllegalArgumentException("use LABEL=PATH para --image-group");
          groups.add(
              Map.entry(
                  GuidedFiles.groupLabel(value.substring(0, split).strip()),
                  Path.of(value.substring(split + 1).strip())));
        }
        case "--reviewed-workspace" -> reviewed.add(Path.of(value));
        case "--output" -> {
          if (output != null)
            throw new IllegalArgumentException("--output pode ser informado apenas uma vez");
          output = Path.of(value);
        }
        default -> throw new IllegalArgumentException("opção desconhecida: " + arg);
      }
    }
    if (output == null) throw new IllegalArgumentException("--output é obrigatório");
    if (groups.isEmpty() || reviewed.isEmpty())
      throw new IllegalArgumentException("--image-group e --reviewed-workspace são obrigatórios");
    return new Options(groups, reviewed, output, confirmed);
  }

  private record Options(
      List<Map.Entry<String, Path>> groups, List<Path> reviewed, Path output, boolean confirmed) {}

  private record MergeItem(String id, String sha256, LinkedHashSet<String> groups) {}
}
