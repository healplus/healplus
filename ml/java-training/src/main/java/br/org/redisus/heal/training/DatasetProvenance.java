package br.org.redisus.heal.training;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Records declarations, not a grant or verification of the rights to use a dataset. */
final class DatasetProvenance {
  static final String RESEARCH_SCOPE = "academic_research_non_commercial_only";
  private static final List<String> FIELDS = List.of("dataset", "dataset_version", "dataset_doi", "license");

  private DatasetProvenance() {}

  static Map<String, String> fromOptions(Map<String, String> options) {
    var values = new LinkedHashMap<String, String>();
    for (String field : FIELDS) {
      String option = switch (field) {
        case "dataset" -> "dataset-name";
        case "license" -> "dataset-license";
        default -> field.replace('_', '-');
      };
      if (options.containsKey(option)) {
        values.put(field, clean(options.get(option), field));
      }
    }
    return Map.copyOf(values);
  }

  static Map<String, String> resolve(Map<String, String> declared, Collector train, Collector validation) {
    var result = new LinkedHashMap<String, String>();
    for (String field : FIELDS) {
      String stated = declared.get(field);
      String left = train.values.get(field);
      String right = validation.values.get(field);
      String value = same(same(stated, left, field), right, field);
      if (value == null) {
        continue;
      }
      if (stated == null && (!train.complete(field) || !validation.complete(field))) {
        throw new TrainingFailure("Campo " + field + " informado apenas em parte dos manifestos. "
            + "Complete os dois manifestos ou declare o mesmo valor por opção.");
      }
      result.put(field, value);
    }
    if (!result.isEmpty() && !result.containsKey("dataset")) {
      throw new TrainingFailure("Informe o nome do dataset junto com os demais campos de procedência.");
    }
    return Map.copyOf(result);
  }

  static void write(Map<String, Object> report, Map<String, String> declaration) {
    report.put("dataset", declaration.getOrDefault("dataset", "not_declared"));
    report.put("dataset_provenance", declaration);
    report.put("license_scope", RESEARCH_SCOPE);
  }

  private static String same(String previous, String value, String field) {
    if (previous == null) {
      return value;
    }
    if (value != null && !previous.equals(value)) {
      throw new TrainingFailure("Campo " + field + " divergente na declaração ou entre registros dos manifestos.");
    }
    return previous;
  }

  private static String clean(String value, String field) {
    if (value == null || value.isBlank() || value.length() > 512 || value.codePoints().anyMatch(Character::isISOControl)) {
      throw new TrainingFailure("Campo " + field + " inválido na procedência do dataset.");
    }
    return value.strip();
  }

  static final class Collector {
    private final Map<String, String> values = new HashMap<>();
    private final Map<String, Integer> counts = new HashMap<>();
    private int records;

    void add(JsonNode row) {
      records++;
      for (String field : FIELDS) {
        if (!row.hasNonNull(field)) {
          continue;
        }
        JsonNode node = row.path(field);
        if (!node.isString()) {
          throw new TrainingFailure("Campo " + field + " deve ser textual na procedência do dataset.");
        }
        values.put(field, same(values.get(field), clean(node.asString(), field), field));
        counts.merge(field, 1, Integer::sum);
      }
    }

    private boolean complete(String field) {
      return records > 0 && counts.getOrDefault(field, 0) == records;
    }
  }
}
