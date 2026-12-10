package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

final class DatasetManifest {
  private DatasetManifest() {}

  static List<JsonNode> records(Path manifest, String... wrapperKeys) throws IOException {
    String name = manifest.getFileName().toString().toLowerCase(Locale.ROOT);
    String content = Files.readString(manifest);
    if (content.startsWith("\uFEFF")) {
      content = content.substring(1);
    }
    if (name.endsWith(".csv")) {
      return csvRecords(content);
    }
    if (name.endsWith(".jsonl")) {
      return content.lines().filter(line -> !line.isBlank()).map(OfflineTools.JSON::readTree)
          .map(DatasetManifest::requireRecord).toList();
    }
    if (name.endsWith(".json")) {
      JsonNode payload = OfflineTools.JSON.readTree(content);
      if (payload.isArray()) {
        return arrayRecords(payload);
      }
      if (payload.isObject()) {
        for (String key : wrapperKeys) {
          JsonNode rows = payload.path(key);
          if (rows.isArray()) {
            return arrayRecords(rows);
          }
        }
      }
    }
    throw new ToolException("Use um manifesto CSV, JSONL ou JSON com registros.");
  }

  private static List<JsonNode> arrayRecords(JsonNode array) {
    var rows = new ArrayList<JsonNode>();
    for (JsonNode row : array) {
      rows.add(requireRecord(row));
    }
    return rows;
  }

  private static JsonNode requireRecord(JsonNode node) {
    if (!node.isObject()) {
      throw new ToolException("Cada registro do manifesto deve ser um objeto.");
    }
    return node;
  }

  private static List<JsonNode> csvRecords(String content) {
    List<List<String>> rows = parseCsv(content);
    if (rows.isEmpty()) {
      return List.of();
    }
    var header = rows.getFirst();
    if (header.stream().distinct().count() != header.size()) {
      throw new ToolException("O cabeçalho CSV contém colunas repetidas.");
    }
    var records = new ArrayList<JsonNode>();
    for (var row : rows.subList(1, rows.size())) {
      if (row.size() > header.size()) {
        throw new ToolException("Um registro CSV tem mais campos que o cabeçalho.");
      }
      var record = OfflineTools.JSON.createObjectNode();
      for (int i = 0; i < row.size(); i++) {
        record.put(header.get(i), row.get(i));
      }
      records.add(record);
    }
    return records;
  }

  private static List<List<String>> parseCsv(String text) {
    var rows = new ArrayList<List<String>>();
    var row = new ArrayList<String>();
    var field = new StringBuilder();
    boolean quoted = false;
    boolean closedQuote = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted) {
        if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
          field.append(c);
          i++;
        } else if (c == '"') {
          quoted = false;
          closedQuote = true;
        } else {
          field.append(c);
        }
      } else if (c == ',' || c == '\n' || c == '\r') {
        if (c == ',' || closedQuote || !row.isEmpty() || !field.isEmpty()) {
          row.add(field.toString());
        }
        field.setLength(0);
        closedQuote = false;
        if (c != ',') {
          if (!row.isEmpty()) {
            rows.add(row);
            row = new ArrayList<>();
          }
          if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
            i++;
          }
        }
      } else if (c == '"' && field.isEmpty() && !closedQuote) {
        quoted = true;
      } else if (closedQuote) {
        throw new ToolException("Campo CSV inválido após aspas de fechamento.");
      } else {
        field.append(c);
      }
    }
    if (quoted) {
      throw new ToolException("Há um campo CSV entre aspas sem fechamento.");
    }
    if (closedQuote || !field.isEmpty() || !row.isEmpty()) {
      row.add(field.toString());
      rows.add(row);
    }
    return rows;
  }

  static String first(JsonNode row, String... keys) {
    for (String key : keys) {
      JsonNode value = row.path(key);
      if (value.isString() && !value.asString().isEmpty()) {
        return value.asString();
      }
      if (value.isNumber() && value.asDouble() != 0) {
        return value.asString();
      }
    }
    return "";
  }

  static Path resolve(Path root, String value) {
    return root.resolve(value.strip());
  }

  static String sampleId(String value) {
    return "sample-" + shortDigest(value);
  }

  static String shortDigest(String value) {
    byte[] digest = ArtifactFetcher.sha256().digest(value.getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(digest, 0, 8);
  }
}
