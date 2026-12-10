package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.clinical.web.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One region of interest drawn by the professional, in coordinates normalised to the image.
 * Validation follows the Python {@code AnalyzeRoiPayload}; unknown fields are ignored and error
 * messages never echo the submitted values.
 */
record RoiPayload(
    String version,
    String tool,
    List<Point> points,
    BoundingBox boundingBox,
    Double areaRatio,
    boolean confirmed,
    int imageWidth,
    int imageHeight) {

  static final int MAX_REGIONS = 10;
  static final int MAX_POINTS = 4096;
  private static final Set<String> TOOLS = Set.of("polygon", "freehand", "circle");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  record Point(double x, double y) {}

  record BoundingBox(double x, double y, double width, double height) {}

  /** Parses the {@code roi_payload} form field: one object or a non-empty list of objects. */
  static List<RoiPayload> parse(String raw) {
    if (raw == null || raw.isEmpty()) {
      return List.of();
    }
    JsonNode root;
    try {
      root = JSON.readTree(raw);
    } catch (JacksonException e) {
      throw invalid("invalid json payload");
    }
    List<RoiPayload> regions = new ArrayList<>();
    if (root.isArray()) {
      if (root.isEmpty()) {
        throw invalid("provide at least one roi selection");
      }
      if (root.size() > MAX_REGIONS) {
        throw invalid("at most " + MAX_REGIONS + " roi selections are accepted");
      }
      for (int i = 0; i < root.size(); i++) {
        regions.add(region(root.get(i), "[" + i + "]"));
      }
    } else {
      regions.add(region(root, ""));
    }
    return regions;
  }

  private static RoiPayload region(JsonNode node, String where) {
    if (node == null || !node.isObject()) {
      throw invalid(where.isEmpty() ? "roi must be an object" : where + ": roi must be an object");
    }
    String version = text(node, "version", where).strip();
    if (version.isEmpty() || version.length() > 40) {
      throw invalid(path(where, "version") + ": must have 1 to 40 characters");
    }
    String tool = text(node, "tool", where);
    if (!TOOLS.contains(tool)) {
      throw invalid(path(where, "tool") + ": must be polygon, freehand or circle");
    }
    JsonNode rawPoints = node.get("points");
    if (rawPoints == null || !rawPoints.isArray() || rawPoints.size() < 3 || rawPoints.size() > MAX_POINTS) {
      throw invalid(path(where, "points") + ": must contain 3 to " + MAX_POINTS + " points");
    }
    List<Point> points = new ArrayList<>(rawPoints.size());
    Set<String> unique = new java.util.HashSet<>();
    for (JsonNode p : rawPoints) {
      Point point = new Point(unit(p, "x", where), unit(p, "y", where));
      points.add(point);
      unique.add(Math.rint(point.x() * 1e5) + ":" + Math.rint(point.y() * 1e5));
    }
    if (unique.size() < 3) {
      throw invalid(path(where, "points") + ": must contain at least three unique coordinates");
    }
    BoundingBox box = null;
    JsonNode rawBox = node.get("bounding_box");
    if (rawBox != null && !rawBox.isNull()) {
      box = new BoundingBox(unit(rawBox, "x", where), unit(rawBox, "y", where),
          positiveUnit(rawBox, "width", where), positiveUnit(rawBox, "height", where));
    }
    Double areaRatio = null;
    JsonNode rawArea = node.get("area_ratio");
    if (rawArea != null && !rawArea.isNull()) {
      areaRatio = unit(node, "area_ratio", where);
    }
    boolean confirmed = true;
    JsonNode rawConfirmed = node.get("confirmed");
    if (rawConfirmed != null && !rawConfirmed.isNull()) {
      if (!rawConfirmed.isBoolean()) {
        throw invalid(path(where, "confirmed") + ": must be a boolean");
      }
      confirmed = rawConfirmed.booleanValue();
    }
    return new RoiPayload(version, tool, List.copyOf(points), box, areaRatio, confirmed,
        dimension(node, "image_width", where), dimension(node, "image_height", where));
  }

  private static String text(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    if (value == null || !value.isString()) {
      throw invalid(path(where, field) + ": must be a string");
    }
    return value.asString();
  }

  private static double unit(JsonNode node, String field, String where) {
    JsonNode value = node == null ? null : node.get(field);
    if (value == null || !value.isNumber() || !Double.isFinite(value.doubleValue())
        || value.doubleValue() < 0.0 || value.doubleValue() > 1.0) {
      throw invalid(path(where, field) + ": must be a number between 0 and 1");
    }
    return value.doubleValue();
  }

  private static double positiveUnit(JsonNode node, String field, String where) {
    double value = unit(node, field, where);
    if (value <= 0.0) {
      throw invalid(path(where, field) + ": must be greater than 0");
    }
    return value;
  }

  private static int dimension(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    if (value == null || !value.isIntegralNumber() || value.longValue() < 1 || value.longValue() > 20_000) {
      throw invalid(path(where, field) + ": must be an integer between 1 and 20000");
    }
    return value.intValue();
  }

  private static String path(String where, String field) {
    return where.isEmpty() ? field : where + "." + field;
  }

  private static ApiException invalid(String detail) {
    return new ApiException(400, "roi_payload: " + detail);
  }

  /** Metadata echoed in the report: the payload plus source, confirmation and position. */
  Map<String, Object> metadata(int selectionIndex) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("version", version);
    out.put("tool", tool);
    List<Map<String, Object>> pts = new ArrayList<>();
    for (Point p : points) {
      Map<String, Object> point = new LinkedHashMap<>();
      point.put("x", p.x());
      point.put("y", p.y());
      pts.add(point);
    }
    out.put("points", pts);
    if (boundingBox != null) {
      Map<String, Object> box = new LinkedHashMap<>();
      box.put("x", boundingBox.x());
      box.put("y", boundingBox.y());
      box.put("width", boundingBox.width());
      box.put("height", boundingBox.height());
      out.put("bounding_box", box);
    } else {
      out.put("bounding_box", null);
    }
    out.put("area_ratio", areaRatio);
    out.put("confirmed", true);
    out.put("image_width", imageWidth);
    out.put("image_height", imageHeight);
    out.put("source", "manual");
    out.put("selection_index", selectionIndex);
    return out;
  }
}
