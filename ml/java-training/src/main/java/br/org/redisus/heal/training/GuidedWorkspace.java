package br.org.redisus.heal.training;

import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Local, resumable human review storage with a path-free Python-compatible manifest. */
public final class GuidedWorkspace {
  private static final List<String> EXTENSIONS =
      List.of(".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff", ".webp");
  private static final String MANIFEST = "annotation_progress.json";
  private static final String[] DIRECTORIES = {"normalized_images", "human_masks", "pseudo_masks"};
  private static final java.util.Set<String> PSEUDO_METADATA_KEYS =
      java.util.Set.of(
          "pseudo_confidence",
          "confident_pixel_ratio",
          "foreground_ratio",
          "teacher_version",
          "pseudo_training_eligible",
          "suggestion_type");

  public record Item(
      String id,
      String sha256,
      Path image,
      Path humanMask,
      Path pseudoMask,
      List<String> groups,
      String status) {
    public Item {
      groups = List.copyOf(groups);
    }
  }

  private final Path root;
  private final Path manifest;
  private final Map<String, ObjectNode> records = new LinkedHashMap<>();
  private List<Item> items = List.of();

  private GuidedWorkspace(Path root) {
    this.root = root;
    this.manifest = root.resolve(MANIFEST);
  }

  public static GuidedWorkspace create(Path images, Path root) throws IOException {
    Path source = realDirectory(images, "image directory does not exist");
    Path output = GuidedFiles.destination(root);
    if (output.startsWith(source) || source.startsWith(output)) {
      throw new IOException("image directory and workspace must not overlap");
    }
    Files.createDirectories(output);
    for (String directory : DIRECTORIES) {
      Path path = output.resolve(directory);
      if (Files.isSymbolicLink(path)) throw new IOException("workspace contains an unsafe link");
      Files.createDirectories(path);
    }
    GuidedWorkspace workspace = new GuidedWorkspace(output);
    if (Files.exists(workspace.manifest, LinkOption.NOFOLLOW_LINKS)) {
      workspace.load();
      workspace.items = workspace.discover(source);
      if (workspace.items.isEmpty()) throw new IOException("no supported images were found");
      for (Item item : workspace.items) {
        ObjectNode existing = workspace.records.get(item.id());
        String storedHash = existing == null ? "" : existing.path("image_sha256").asString("");
        if (storedHash.matches("[0-9a-f]{64}") && !storedHash.equals(item.sha256()))
          throw new IOException("existing workspace does not match the selected images");
        workspace.records.put(item.id(), workspace.baseRecord(item));
      }
      workspace.validateMasks();
      workspace.writeManifest();
      return workspace;
    }
    workspace.items = workspace.discover(source);
    if (workspace.items.isEmpty()) throw new IOException("no supported images were found");
    for (Item item : workspace.items) workspace.records.put(item.id(), workspace.baseRecord(item));
    workspace.writeManifest();
    return workspace;
  }

  public static GuidedWorkspace open(Path root) throws IOException {
    Path workspaceRoot = realDirectory(root, "existing annotation workspace is incomplete");
    GuidedWorkspace workspace = new GuidedWorkspace(workspaceRoot);
    if (!Files.isRegularFile(workspace.manifest, LinkOption.NOFOLLOW_LINKS)
        || !Files.isDirectory(
            workspaceRoot.resolve("normalized_images"), LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("existing annotation workspace is incomplete");
    }
    for (String directory : DIRECTORIES) {
      Path path = workspaceRoot.resolve(directory);
      if (Files.isSymbolicLink(path)) throw new IOException("workspace contains an unsafe link");
    }
    workspace.load();
    workspace.items = workspace.existingItems();
    if (workspace.items.isEmpty())
      throw new IOException("existing workspace has no normalized images");
    workspace.validateMasks();
    return workspace;
  }

  public Path root() {
    return root;
  }

  public synchronized List<Item> items() {
    return List.copyOf(items);
  }

  public synchronized int approvedCount() {
    return (int)
        items.stream()
            .filter(
                item -> "approved".equals(item.status()) && Files.isRegularFile(item.humanMask()))
            .count();
  }

  public synchronized Map<String, Object> record(String sampleId) {
    ObjectNode record = records.get(sampleId);
    if (record == null) return Map.of();
    var result = new LinkedHashMap<String, Object>();
    record
        .properties()
        .forEach(
            entry ->
                result.put(
                    entry.getKey(), TrainingCli.JSON.convertValue(entry.getValue(), Object.class)));
    return result;
  }

  public synchronized void approve(Item item, byte[][] binaryMask) throws IOException {
    saveHuman(item, binaryMask, true, "human");
  }

  public synchronized void saveHuman(Item item, byte[][] mask, boolean approved, String provenance)
      throws IOException {
    requireCurrent(item);
    BufferedImage image = GuidedFiles.readImage(item.image());
    BufferedImage result = GuidedFiles.binaryMask(mask, image.getWidth(), image.getHeight());
    if (approved) {
      long foreground = 0;
      for (int y = 0; y < result.getHeight(); y++)
        for (int x = 0; x < result.getWidth(); x++)
          if (result.getRaster().getSample(x, y, 0) > 0) foreground++;
      double ratio = (double) foreground / (result.getWidth() * (long) result.getHeight());
      if (ratio < 0.0005 || ratio > 0.95)
        throw new IllegalArgumentException(
            "approved mask must cover between 0.05% and 95% of the image");
    }
    GuidedFiles.png(item.humanMask(), result, true);
    ObjectNode record = baseRecord(item);
    record.put("human_mask", "human_masks/" + item.id() + ".png");
    record.put("status", approved ? "approved" : "pending");
    if (record.has("pseudo_training_eligible")) record.put("pseudo_training_eligible", false);
    record.put("provenance", Objects.requireNonNullElse(provenance, "human"));
    record.put("updated_at", Instant.now().toString());
    records.put(item.id(), record);
    writeManifest();
    updateStatus(item, record);
  }

  public synchronized void updatePseudo(
      Item item, byte[][] labels, String status, Map<String, Object> metadata) throws IOException {
    requireCurrent(item);
    if ("approved".equals(record(item.id()).get("status")))
      throw new IOException("An approved mask cannot become a pseudo-label.");
    if (!"pseudo_pending_review".equals(status) && !"pseudo_rejected".equals(status))
      throw new IllegalArgumentException("invalid pseudo-label status");
    for (String key : metadata.keySet())
      if (!PSEUDO_METADATA_KEYS.contains(key))
        throw new IllegalArgumentException("pseudo metadata contains an unsupported field");
    BufferedImage image = GuidedFiles.readImage(item.image());
    BufferedImage mask = GuidedFiles.labelMask(labels, image.getWidth(), image.getHeight());
    if ("pseudo_pending_review".equals(status)) GuidedFiles.png(item.pseudoMask(), mask, true);
    else deletePseudoMask(item);
    ObjectNode record = existingRecord(item);
    record.put("sample_id", item.id());
    record.put("image_sha256", item.sha256());
    record.put("normalized_image", "normalized_images/" + item.id() + ".png");
    if ("pseudo_pending_review".equals(status))
      record.put("pseudo_mask", "pseudo_masks/" + item.id() + ".png");
    else record.remove("pseudo_mask");
    record.put("status", status);
    for (var entry : metadata.entrySet()) {
      record.set(entry.getKey(), TrainingCli.JSON.valueToTree(entry.getValue()));
    }
    if ("pseudo_rejected".equals(status)
        || !Boolean.TRUE.equals(metadata.get("pseudo_training_eligible")))
      record.put("pseudo_training_eligible", false);
    record.put("updated_at", Instant.now().toString());
    records.put(item.id(), record);
    writeManifest();
    updateStatus(item, record);
  }

  public synchronized void rejectPseudo(Item item) throws IOException {
    setPseudoStatus(item, "pseudo_rejected");
  }

  public synchronized void approvePseudo(Item item) throws IOException {
    requireCurrent(item);
    if (!"pseudo_pending_review".equals(record(item.id()).get("status")))
      throw new IOException("No pending pseudo-label.");
    BufferedImage pseudo = GuidedFiles.readImage(item.pseudoMask());
    BufferedImage image = GuidedFiles.readImage(item.image());
    if (pseudo.getWidth() != image.getWidth() || pseudo.getHeight() != image.getHeight())
      throw new IOException("saved mask is invalid");
    byte[][] binary = new byte[pseudo.getHeight()][pseudo.getWidth()];
    for (int y = 0; y < binary.length; y++)
      for (int x = 0; x < binary[y].length; x++)
        binary[y][x] = (byte) (pseudo.getRaster().getSample(x, y, 0) == 1 ? 1 : 0);
    saveHuman(item, binary, true, "human_reviewed_pseudo");
  }

  public synchronized GuidedWorkspace cloneForValidation(Path destination) throws IOException {
    var excluded = new java.util.HashSet<String>();
    for (Item item : items)
      if (!"approved".equals(item.status()) || !Files.isRegularFile(item.humanMask()))
        excluded.add(item.id());
    return cloneForTraining(destination, excluded);
  }

  public synchronized GuidedWorkspace cloneForTraining(
      Path destination, java.util.Set<String> excludedIds) throws IOException {
    Path target = GuidedFiles.destination(destination);
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("validation workspace already exists");
    Files.createDirectories(target);
    for (String directory : DIRECTORIES) Files.createDirectories(target.resolve(directory));
    GuidedWorkspace clone = new GuidedWorkspace(target);
    int copied = 0;
    for (Item item : items) {
      if (excludedIds.contains(item.id())) continue;
      Path image = target.resolve("normalized_images").resolve(item.id() + ".png");
      Files.copy(item.image(), image);
      Item copy =
          new Item(
              item.id(),
              item.sha256(),
              image,
              target.resolve("human_masks").resolve(item.id() + ".png"),
              target.resolve("pseudo_masks").resolve(item.id() + ".png"),
              item.groups(),
              item.status());
      ObjectNode record = clone.baseRecord(copy);
      if ("approved".equals(item.status()) && Files.isRegularFile(item.humanMask())) {
        Path mask = target.resolve("human_masks").resolve(item.id() + ".png");
        Files.copy(item.humanMask(), mask);
        record.put("human_mask", "human_masks/" + item.id() + ".png");
        record.put("provenance", "human_reviewed_import");
        record.put("status", "approved");
      } else {
        record.remove("pseudo_mask");
        record.remove("human_mask");
        record.put("status", "unlabeled");
      }
      record.put("updated_at", Instant.now().toString());
      clone.records.put(item.id(), record);
      copied++;
    }
    if (copied == 0) throw new IOException("no images are available for this workspace");
    clone.writeManifest();
    return open(target);
  }

  private void setPseudoStatus(Item item, String status) throws IOException {
    requireCurrent(item);
    ObjectNode record = existingRecord(item);
    if ("pseudo_pending_review".equals(status)
        && !Files.isRegularFile(item.pseudoMask(), LinkOption.NOFOLLOW_LINKS))
      throw new IOException("pseudo mask is missing");
    record.put("status", status);
    if ("pseudo_rejected".equals(status)) {
      deletePseudoMask(item);
      record.remove("pseudo_mask");
      record.put("pseudo_training_eligible", false);
    }
    record.put("updated_at", Instant.now().toString());
    records.put(item.id(), record);
    writeManifest();
    updateStatus(item, record);
  }

  private List<Item> discover(Path source) throws IOException {
    var paths = new ArrayList<Path>();
    Files.walkFileTree(
        source,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            if (attrs.isRegularFile() && !Files.isSymbolicLink(file) && supported(file))
              paths.add(file);
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            return Files.isSymbolicLink(dir)
                ? FileVisitResult.SKIP_SUBTREE
                : FileVisitResult.CONTINUE;
          }
        });
    paths.sort(
        Comparator.comparing(path -> source.relativize(path).toString().toLowerCase(Locale.ROOT)));
    var result = new ArrayList<Item>();
    var hashes = new java.util.HashSet<String>();
    var identifiers = new LinkedHashMap<String, String>();
    for (Path path : paths) {
      String hash = GuidedFiles.sha256(path);
      if (!hashes.add(hash)) continue;
      String id = "sample-" + hash.substring(0, 16);
      String previousHash = identifiers.putIfAbsent(id, hash);
      if (previousHash != null && !previousHash.equals(hash))
        throw new IOException("sample identifier collision");
      Path image = root.resolve("normalized_images").resolve(id + ".png");
      if (!Files.isRegularFile(image, LinkOption.NOFOLLOW_LINKS))
        GuidedFiles.png(image, MulticlassDatasetAccess.readRgb(path), true);
      var groups = new ArrayList<String>();
      JsonNode groupNode = records.containsKey(id) ? records.get(id).path("source_groups") : null;
      if (groupNode != null && groupNode.isArray())
        for (JsonNode group : groupNode)
          if (group.isString()) groups.add(GuidedFiles.groupLabel(group.asString()));
      result.add(
          new Item(
              id,
              hash,
              image,
              root.resolve("human_masks").resolve(id + ".png"),
              root.resolve("pseudo_masks").resolve(id + ".png"),
              groups,
              records.containsKey(id)
                  ? records.get(id).path("status").asString("unlabeled")
                  : "unlabeled"));
    }
    return List.copyOf(result);
  }

  private List<Item> existingItems() throws IOException {
    var result = new ArrayList<Item>();
    Path images = root.resolve("normalized_images");
    try (var stream = Files.newDirectoryStream(images, "sample-*.png")) {
      for (Path path : stream) {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
          throw new IOException("workspace contains an unsafe image path");
        String id = path.getFileName().toString().replaceFirst("\\.png$", "");
        if (!id.matches("sample-[0-9a-f]{16}"))
          throw new IOException("workspace contains an invalid sample id");
        ObjectNode record = records.get(id);
        String hash =
            record == null
                ? id.replaceFirst("^sample-", "")
                : record.path("image_sha256").asString(id.replaceFirst("^sample-", ""));
        List<String> groups = new ArrayList<>();
        JsonNode groupNode = record == null ? null : record.path("source_groups");
        if (groupNode != null && groupNode.isArray())
          for (JsonNode group : groupNode)
            if (group.isString()) groups.add(GuidedFiles.groupLabel(group.asString()));
        result.add(
            new Item(
                id,
                hash,
                path.toAbsolutePath().normalize(),
                root.resolve("human_masks").resolve(id + ".png"),
                root.resolve("pseudo_masks").resolve(id + ".png"),
                groups,
                record == null ? "unlabeled" : record.path("status").asString("unlabeled")));
      }
    }
    result.sort(Comparator.comparing(Item::id));
    return List.copyOf(result);
  }

  private void load() throws IOException {
    records.clear();
    if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)
        || Files.size(manifest) > 64L * 1024 * 1024)
      throw new IOException("Invalid progress manifest");
    JsonNode payload = TrainingCli.JSON.readTree(manifest.toFile());
    if (!payload.isObject() || !payload.path("records").isArray())
      throw new IOException("annotation manifest is invalid");
    for (JsonNode value : payload.path("records")) {
      if (!value.isObject() || !value.path("sample_id").isString())
        throw new IOException("Invalid annotation record");
      String id = value.path("sample_id").asString();
      if (!id.matches("sample-[0-9a-f]{16}"))
        throw new IOException("annotation manifest contains an invalid sample id");
      if (records.containsKey(id))
        throw new IOException("annotation manifest contains duplicate sample ids");
      String hash = value.path("image_sha256").asString("");
      if (!hash.isEmpty()
          && ((!hash.matches("[0-9a-f]{64}") && !hash.matches("[0-9a-f]{16}"))
              || !id.equals("sample-" + hash.substring(0, 16))))
        throw new IOException("annotation manifest contains an invalid image hash");
      String status = value.path("status").asString("unlabeled");
      if (!List.of("unlabeled", "pending", "approved", "pseudo_pending_review", "pseudo_rejected")
          .contains(status))
        throw new IOException("annotation manifest contains an invalid status");
      if ("approved".equals(status) && !value.path("human_mask").isString())
        throw new IOException("approved mask is missing");
      validateManifestPath(value, "normalized_image", "normalized_images/" + id + ".png");
      if (value.has("human_mask"))
        validateManifestPath(value, "human_mask", "human_masks/" + id + ".png");
      if (value.has("pseudo_mask"))
        validateManifestPath(value, "pseudo_mask", "pseudo_masks/" + id + ".png");
      records.put(id, (ObjectNode) value.deepCopy());
    }
  }

  private void validateMasks() throws IOException {
    for (Item item : items) {
      BufferedImage image = GuidedFiles.readImage(item.image());
      for (Path mask : List.of(item.humanMask(), item.pseudoMask())) {
        if (!Files.exists(mask, LinkOption.NOFOLLOW_LINKS)) {
          if (mask.equals(item.humanMask()) && "approved".equals(item.status()))
            throw new IOException("approved mask is missing");
          continue;
        }
        if (Files.isSymbolicLink(mask)
            || !Files.isRegularFile(mask, LinkOption.NOFOLLOW_LINKS)
            || Files.size(mask) > 64L * 1024 * 1024) throw new IOException("saved mask is invalid");
        BufferedImage pixels = GuidedFiles.readImage(mask);
        if (pixels.getWidth() != image.getWidth() || pixels.getHeight() != image.getHeight())
          throw new IOException("saved mask is invalid");
        if (pixels.getRaster().getNumBands() != 1) throw new IOException("saved mask is invalid");
        boolean human = mask.equals(item.humanMask());
        if (human && "approved".equals(item.status())) {
          long foreground = 0;
          for (int y = 0; y < pixels.getHeight(); y++)
            for (int x = 0; x < pixels.getWidth(); x++) {
              int value = pixels.getRaster().getSample(x, y, 0);
              if (value != 0 && value != 255) throw new IOException("approved mask is invalid");
              if (value == 255) foreground++;
            }
          double coverage = (double) foreground / (pixels.getWidth() * (long) pixels.getHeight());
          if (coverage < 0.0005 || coverage > 0.95)
            throw new IOException("approved mask is empty or invalid");
        }
        if (!human)
          for (int y = 0; y < pixels.getHeight(); y++)
            for (int x = 0; x < pixels.getWidth(); x++) {
              int value = pixels.getRaster().getSample(x, y, 0);
              if (value != 0 && value != 1 && value != 255)
                throw new IOException("pseudo mask is invalid");
            }
      }
    }
  }

  private void validateManifestPath(JsonNode record, String key, String expected)
      throws IOException {
    String value = record.path(key).asString("");
    if (!expected.equals(value)
        || Path.of(value).isAbsolute()
        || value.contains("..")
        || value.contains("\\"))
      throw new IOException("annotation manifest contains an unsafe path");
    Path resolved = root.resolve(value).normalize();
    if (!resolved.startsWith(root) || Files.isSymbolicLink(resolved))
      throw new IOException("annotation manifest contains an unsafe path");
  }

  private void writeManifest() throws IOException {
    ObjectNode payload = TrainingCli.JSON.createObjectNode();
    payload.put("schema_version", "1.0");
    payload.put("updated_at", Instant.now().toString());
    ObjectNode privacy = payload.putObject("privacy");
    privacy.put("raw_source_paths_stored", false);
    privacy.put("raw_identifiers_stored", false);
    privacy.put("normalized_images_have_exif", false);
    ArrayNode rows = payload.putArray("records");
    records.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(entry -> rows.add(entry.getValue()));
    GuidedFiles.json(manifest, payload, true);
  }

  private void updateStatus(Item item, ObjectNode record) {
    var updated = new ArrayList<>(items);
    for (int i = 0; i < updated.size(); i++) {
      if (updated.get(i).id().equals(item.id())) {
        updated.set(
            i,
            new Item(
                item.id(),
                item.sha256(),
                item.image(),
                item.humanMask(),
                item.pseudoMask(),
                item.groups(),
                record.path("status").asString()));
        items = List.copyOf(updated);
        return;
      }
    }
    throw new IllegalStateException("Unknown sample");
  }

  private static void deletePseudoMask(Item item) throws IOException {
    if (Files.isSymbolicLink(item.pseudoMask()))
      throw new IOException("refusing to delete an unsafe pseudo mask");
    Files.deleteIfExists(item.pseudoMask());
  }

  private ObjectNode baseRecord(Item item) {
    ObjectNode record = existingRecord(item);
    record.put("status", item.status());
    record.put("sample_id", item.id());
    record.put("image_sha256", item.sha256());
    record.put("normalized_image", "normalized_images/" + item.id() + ".png");
    if (!item.groups().isEmpty())
      record.set("source_groups", TrainingCli.JSON.valueToTree(item.groups()));
    return record;
  }

  private ObjectNode existingRecord(Item item) {
    ObjectNode old = records.get(item.id());
    return old == null ? TrainingCli.JSON.createObjectNode() : old.deepCopy();
  }

  private void requireCurrent(Item item) throws IOException {
    boolean belongs =
        items.stream()
            .anyMatch(
                current ->
                    current.id().equals(item.id())
                        && current.sha256().equals(item.sha256())
                        && current.image().equals(item.image())
                        && current.humanMask().equals(item.humanMask())
                        && current.pseudoMask().equals(item.pseudoMask()));
    if (!belongs) throw new IOException("item does not belong to this workspace");
  }

  private static boolean supported(Path path) {
    String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
    return EXTENSIONS.stream().anyMatch(lower::endsWith);
  }

  private static Path realDirectory(Path path, String message) throws IOException {
    if (path == null
        || Files.isSymbolicLink(path)
        || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException(message);
    return path.toRealPath(LinkOption.NOFOLLOW_LINKS);
  }
}
