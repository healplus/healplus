package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;

record MaskTaxonomy(String version, int ignoreIndex, List<String> trainableKeys) {
  static MaskTaxonomy load(Path path) throws IOException {
    JsonNode root = OfflineTools.JSON.readTree(path.toFile());
    String version = required(root, "taxonomy_version");
    required(root, "schema_version");
    String status = required(root, "status");
    boolean validated = root.path("clinically_validated").asBoolean(false);
    int ignore = integer(root.path("ignore_index"), 255);
    validateColor(root, "ignore_color_rgb");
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
      validateColor(definition, "color_rgb");
      if (value == ignore || !seenValues.add(value) || !seenKeys.add(key)) {
        throw invalidTaxonomy();
      }
      if (definition.path("trainable").asBoolean(true)) {
        trainable.put(value, key);
      }
    }
    if (trainable.isEmpty() || trainable.firstKey() != 0 || trainable.lastKey() != trainable.size() - 1
        || (!validated && (status.equals("approved") || seenKeys.contains("epithelialization")))) {
      throw invalidTaxonomy();
    }
    return new MaskTaxonomy(version, ignore, List.copyOf(trainable.values()));
  }

  int size() {
    return trainableKeys.size();
  }

  boolean valid(int value) {
    return value < size();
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

  private static void validateColor(JsonNode node, String field) {
    JsonNode color = node.path(field);
    if (color.isMissingNode()) {
      return;
    }
    if (!color.isArray() || color.size() != 3) {
      throw invalidTaxonomy();
    }
    for (JsonNode channel : color) {
      integer(channel, 255);
    }
  }

  private static ToolException invalidTaxonomy() {
    return new ToolException("A taxonomia não atende ao formato ou às regras de aprovação.");
  }
}
