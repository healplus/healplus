package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;

record MaskTaxonomy(String version, int ignoreIndex, List<String> trainableKeys,
    String status, boolean clinicallyValidated, Map<Integer, Integer> colors) {
  static MaskTaxonomy load(Path path) throws IOException {
    JsonNode root = OfflineTools.JSON.readTree(path.toFile());
    String version = required(root, "taxonomy_version");
    required(root, "schema_version");
    String status = required(root, "status");
    boolean validated = root.path("clinically_validated").asBoolean(false);
    int ignore = integer(root.path("ignore_index"), 255);
    var colors = new TreeMap<Integer, Integer>();
    colors.put(ignore, readColor(root, "ignore_color_rgb", 0x9333ea));
    JsonNode classes = root.path("classes");
    if (!classes.isArray() || classes.isEmpty() || !classes.get(0).path("key").asString("").equals("background")
        || integer(classes.get(0).path("value"), 254) != 0) {
      throw invalidTaxonomy();
    }
    var seenValues = new HashSet<Integer>();
    var seenKeys = new HashSet<String>();
    var trainable = new TreeMap<Integer, String>();
    for (JsonNode definition : classes) {
      int value = integer(definition.path("value"), 254);
      String key = required(definition, "key");
      required(definition, "label_pt_br");
      required(definition, "definition");
      int color = readColor(definition, "color_rgb", 0x808080);
      if (value == ignore || !seenValues.add(value) || !seenKeys.add(key)) {
        throw invalidTaxonomy();
      }
      if (definition.path("trainable").asBoolean(true)) {
        trainable.put(value, key);
      }
      colors.put(value, color);
    }
    if (trainable.isEmpty() || trainable.firstKey() != 0 || trainable.lastKey() != trainable.size() - 1
        || (!validated && (status.equals("approved") || seenKeys.contains("epithelialization")))) {
      throw invalidTaxonomy();
    }
    return new MaskTaxonomy(version, ignore, List.copyOf(trainable.values()), status, validated, Map.copyOf(colors));
  }

  int size() {
    return trainableKeys.size();
  }

  boolean valid(int value) {
    return value >= 0 && value < size();
  }

  int color(int value) {
    return colors.getOrDefault(value, 0xff00ff);
  }

  private static int integer(JsonNode value, int max) {
    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0 || value.asInt() > max) {
      throw invalidTaxonomy();
    }
    return value.asInt();
  }

  private static String required(JsonNode node, String field) {
    String value = node.path(field).asString("").strip();
    if (value.isEmpty()) {
      throw invalidTaxonomy();
    }
    return value;
  }

  private static int readColor(JsonNode node, String field, int fallback) {
    JsonNode color = node.path(field);
    if (color.isMissingNode()) {
      return fallback;
    }
    if (!color.isArray() || color.size() != 3) {
      throw invalidTaxonomy();
    }
    return (integer(color.get(0), 255) << 16) | (integer(color.get(1), 255) << 8) | integer(color.get(2), 255);
  }

  private static ToolException invalidTaxonomy() {
    return new ToolException("A taxonomia não atende ao formato ou às regras de aprovação.");
  }
}
