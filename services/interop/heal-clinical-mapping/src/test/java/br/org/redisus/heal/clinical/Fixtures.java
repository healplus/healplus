package br.org.redisus.heal.clinical;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Synthetic case shared with the Python examples (no real patient data). */
final class Fixtures {

  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.ofHours(-3));

  private Fixtures() {}

  @SuppressWarnings("unchecked")
  static Map<String, Object> venousUlcerCase() {
    try (InputStream stream = Fixtures.class.getResourceAsStream("/fixtures/venous-ulcer-case.json")) {
      return (Map<String, Object>) JsonPath.parse(stream).json();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static ClinicalCaseInput input(Map<String, Object> data) {
    return new ClinicalCaseInput(
        Payload.of(data.get("patient")),
        Payload.of(data.get("evaluation")),
        Payload.of(data.get("inference_result")),
        Payload.of(data.get("care_plan")),
        Payload.of(data.get("practitioner")),
        Payload.of(data.get("encounter")),
        List.of());
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> section(Map<String, Object> data, String key) {
    Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) data.get(key));
    data.put(key, copy);
    return copy;
  }
}
