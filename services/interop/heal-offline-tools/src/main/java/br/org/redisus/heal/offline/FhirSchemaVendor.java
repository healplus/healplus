package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class FhirSchemaVendor {
  private static final String URL = "https://hl7.org/fhir/R4/fhir.schema.json.zip";
  private static final String SHA256 = "2230406893b4cf002a4ee1e5e2bbeca22ac5d2d4931b3e9ef7b9594bbc376a01";
  private static final String PREFIX = "#/definitions/";
  private static final int MAX_ARCHIVE_BYTES = 8 * 1024 * 1024;
  private static final int MAX_SCHEMA_BYTES = 16 * 1024 * 1024;
  private static final List<String> KINDS = List.of("Patient", "Practitioner", "Condition", "Media", "Observation",
      "DiagnosticReport", "CarePlan", "Procedure", "Device", "DeviceUseStatement", "Provenance");

  private FhirSchemaVendor() {}

  static int vendor(String archive, Path output) throws IOException {
    JsonNode schema;
    if (archive == null) {
      Path localCopy = Files.createTempFile("heal-fhir-r4-", ".zip");
      try {
        try (var source = ArtifactFetcher.open(ArtifactFetcher.sourceUri(URL, false))) {
          byte[] bytes = source.readNBytes(MAX_ARCHIVE_BYTES + 1);
          if (bytes.length > MAX_ARCHIVE_BYTES) {
            throw new ToolException("O ZIP oficial do FHIR excede o limite de tamanho.");
          }
          Files.write(localCopy, bytes);
        }
        schema = extract(localCopy);
      } finally {
        Files.deleteIfExists(localCopy);
      }
    } else {
      schema = extract(Path.of(archive));
    }
    if (!matchesExistingOutput(output, schema)) {
      Reports.write(output, schema);
    }
    return schema.path("definitions").size();
  }

  private static boolean matchesExistingOutput(Path output, JsonNode schema) {
    try {
      return Files.isRegularFile(output) && schema.equals(OfflineTools.JSON.readTree(output.toFile()));
    } catch (JacksonException invalidPreviousOutput) {
      return false;
    }
  }

  private static JsonNode extract(Path archive) throws IOException {
    try (var zip = new ZipFile(archive.toFile())) {
      var entry = zip.getEntry("fhir.schema.json");
      if (entry == null || entry.isDirectory()) {
        throw new ToolException("O ZIP não contém o esquema FHIR R4.");
      }
      byte[] raw;
      try (var schema = zip.getInputStream(entry)) {
        raw = schema.readNBytes(MAX_SCHEMA_BYTES + 1);
      }
      if (raw.length > MAX_SCHEMA_BYTES) {
        throw new ToolException("O esquema FHIR R4 excede o limite de tamanho.");
      }
      var expected = HexFormat.of().parseHex(SHA256);
      if (!MessageDigest.isEqual(expected, ArtifactFetcher.sha256().digest(raw))) {
        throw new ToolException("O SHA-256 do esquema oficial FHIR R4 diverge do valor registrado.");
      }
      return select(OfflineTools.JSON.readTree(raw));
    }
  }

  private static JsonNode select(JsonNode source) {
    var definitions = (ObjectNode) source.required("definitions");
    var choices = definitions.putObject("ResourceList").putArray("oneOf");
    for (String kind : KINDS) {
      choices.addObject().put("$ref", PREFIX + kind);
    }
    var result = OfflineTools.JSON.createObjectNode();
    result.set("$schema", source.required("$schema"));
    result.put("$comment", "HL7 FHIR R4 4.0.1; source " + URL + "; original SHA256 " + SHA256
        + ". ResourceList restricted to sprint export resources; other definitions unchanged.");
    var selected = result.putObject("definitions");
    var pending = new ArrayDeque<String>();
    pending.add("Bundle");
    pending.add("ResourceList");
    pending.addAll(KINDS);
    while (!pending.isEmpty()) {
      String name = pending.removeLast();
      if (!selected.has(name)) {
        JsonNode definition = definitions.required(name);
        selected.set(name, definition);
        collectReferences(definition, pending);
      }
    }
    return result;
  }

  private static void collectReferences(JsonNode node, ArrayDeque<String> pending) {
    JsonNode ref = node.get("$ref");
    if (ref != null && ref.isString() && ref.asString().startsWith(PREFIX)) {
      pending.add(ref.asString().substring(PREFIX.length()));
    }
    for (JsonNode child : node) {
      collectReferences(child, pending);
    }
  }
}
