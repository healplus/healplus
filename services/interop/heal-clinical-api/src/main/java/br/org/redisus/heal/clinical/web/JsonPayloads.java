package br.org.redisus.heal.clinical.web;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict JSON bodies, mirroring {@code validate_json_request} and the Pydantic
 * {@code StrictPayloadModel}: JSON object only, unknown fields refused, strings stripped.
 */
public final class JsonPayloads {

  /** Same request ceiling as Flask's {@code MAX_CONTENT_LENGTH}. */
  public static final int MAX_BODY_BYTES = 20 * 1024 * 1024;

  private static final JsonMapper JSON = JsonMapper.builder().build();
  /** Identifiers end up in PostgREST filters, so only a conservative alphabet is accepted. */
  private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z0-9._:-]{1,80}$");

  private JsonPayloads() {}

  public static JsonNode readObject(HttpServletRequest request, Set<String> allowedFields) {
    String contentType = request.getContentType();
    MediaType mediaType;
    try {
      mediaType = contentType == null ? null : MediaType.parseMediaType(contentType);
    } catch (IllegalArgumentException e) {
      mediaType = null;
    }
    if (mediaType == null || !MediaType.APPLICATION_JSON.equalsTypeAndSubtype(mediaType)) {
      throw new ApiException(415, "content-type must be application/json");
    }
    if (request.getContentLengthLong() > MAX_BODY_BYTES) {
      throw new ApiException(413, "request body exceeds maximum size");
    }
    JsonNode payload;
    try (InputStream in = request.getInputStream()) {
      byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
      if (body.length > MAX_BODY_BYTES) {
        throw new ApiException(413, "request body exceeds maximum size");
      }
      payload = body.length == 0 ? null : JSON.readTree(body);
    } catch (IOException | JacksonException e) {
      payload = null;
    }
    if (payload == null || payload.isMissingNode() || payload.isNull()) {
      throw new ApiException(400, "invalid or empty json payload");
    }
    if (!payload.isObject()) {
      throw new ApiException(400, "json payload must be an object");
    }
    List<String> unexpected = new ArrayList<>();
    payload.propertyNames().forEach(name -> {
      if (!allowedFields.contains(name)) {
        unexpected.add(name);
      }
    });
    if (!unexpected.isEmpty()) {
      throw new ApiException(400, unexpected.getFirst() + ": Extra inputs are not permitted");
    }
    return payload;
  }

  /** Required string, stripped, with length bounds applied after stripping as Pydantic does. */
  public static String requiredText(JsonNode payload, String field, int maxLength) {
    String value = optionalText(payload, field, maxLength);
    if (value == null) {
      throw new ApiException(400, field + ": Field required");
    }
    if (value.isEmpty()) {
      throw new ApiException(400, field + ": String should have at least 1 character");
    }
    return value;
  }

  public static String optionalText(JsonNode payload, String field, int maxLength) {
    JsonNode node = payload.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isString()) {
      throw new ApiException(400, field + ": Input should be a valid string");
    }
    String value = node.asString().strip();
    if (value.length() > maxLength) {
      throw new ApiException(400, field + ": String should have at most " + maxLength + " characters");
    }
    return value;
  }

  /** Optional identifier: UUIDs are normalized, other values must stay in a safe alphabet. */
  public static String optionalIdentifier(JsonNode payload, String field) {
    String value = optionalText(payload, field, 80);
    if (value == null || value.isEmpty()) {
      return null;
    }
    try {
      return UUID.fromString(value).toString();
    } catch (IllegalArgumentException e) {
      if (!IDENTIFIER.matcher(value).matches()) {
        throw new ApiException(400, field + ": Value error, " + field + " must be a valid identifier");
      }
      return value;
    }
  }

  /** Path identifiers follow the same alphabet before reaching a PostgREST filter. */
  public static String pathIdentifier(String value) {
    if (value == null || !IDENTIFIER.matcher(value).matches()) {
      throw new ApiException(404, "conversation not found");
    }
    return value;
  }
}
