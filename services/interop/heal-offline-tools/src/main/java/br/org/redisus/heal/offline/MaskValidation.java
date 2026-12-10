package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

final class MaskValidation {
  private MaskValidation() {}

  static Report validate(Path manifest, double min, double max) throws IOException {
    int records = 0;
    int failures = 0;
    var examples = new ArrayList<Failure>();
    try (var reader = Files.newBufferedReader(manifest)) {
      String line;
      while ((line = reader.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        records++;
        Failure failure = check(line, min, max);
        if (failure != null) {
          failures++;
          if (examples.size() < 20) {
            examples.add(failure);
          }
        }
      }
    }
    return new Report(records, failures, examples);
  }

  private static Failure check(String line, double min, double max) {
    JsonNode record;
    try {
      record = OfflineTools.JSON.readTree(line);
    } catch (JacksonException failure) {
      return new Failure(null, "invalid_record", null, null, null);
    }
    if (!record.isObject() || !record.path("image").isString() || !record.path("mask").isString()) {
      return new Failure(null, "invalid_record", null, null, null);
    }
    JsonNode id = record.get("id");
    if (id != null && !id.isString() && !id.isNumber()) {
      id = null;
    }
    try {
      Path imagePath = Path.of(record.get("image").asString());
      Path maskPath = Path.of(record.get("mask").asString());
      if (!Files.isRegularFile(imagePath) || !Files.isRegularFile(maskPath)) {
        return new Failure(id, "missing_file", null, null, null);
      }

      var image = DatasetImages.read(imagePath);
      var mask = DatasetImages.read(maskPath);
      int width = image.getWidth();
      int height = image.getHeight();
      if (width != mask.getWidth() || height != mask.getHeight()) {
        return new Failure(id, "size_mismatch", List.of(width, height), List.of(mask.getWidth(), mask.getHeight()), null);
      }

      long positives = 0;
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          if (DatasetImages.luminance(mask, x, y) > 0) {
            positives++;
          }
        }
      }
      double ratio = (double) positives / ((long) width * height);
      if (ratio < min || ratio > max) {
        return new Failure(id, ratio < min ? "mask_too_small" : "mask_too_large", null, null, ratio);
      }
      return null;
    } catch (java.nio.file.InvalidPathException failure) {
      return new Failure(id, "invalid_record", null, null, null);
    } catch (IOException failure) {
      return new Failure(id, "undecodable_image", null, null, null);
    }
  }

  record Report(int records, int failures, List<Failure> failureExamples) {}

  record Failure(JsonNode id, String error,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      List<Integer> image,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      List<Integer> mask,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      Double positiveRatio) {}
}
