package br.org.redisus.heal.clinical;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only view of a loosely typed JSON object coming from the clinical core (Supabase rows and
 * analysis results). Missing or mistyped members read as empty instead of failing, as in the
 * Python mapper this replaces; the mapper decides which absences are errors.
 */
public final class Payload {

  private static final Payload EMPTY = new Payload(Map.of());

  private final Map<String, Object> values;

  private Payload(Map<String, Object> values) {
    this.values = values;
  }

  @SuppressWarnings("unchecked")
  public static Payload of(Object value) {
    if (value instanceof Map<?, ?> map && !map.isEmpty()) {
      Map<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (entry.getKey() instanceof String key) {
          copy.put(key, entry.getValue());
        }
      }
      return new Payload(Collections.unmodifiableMap(copy));
    }
    return EMPTY;
  }

  public static Payload empty() {
    return EMPTY;
  }

  public Object get(String key) {
    return values.get(key);
  }

  /** Trimmed text of the member, or {@code null} when absent or blank. */
  public String text(String key) {
    return Values.text(values.get(key));
  }

  public Payload child(String key) {
    return of(values.get(key));
  }

  public Payload metadata() {
    return child("metadata");
  }

  public boolean isMap(String key) {
    return values.get(key) instanceof Map<?, ?>;
  }

  public List<?> list(String key) {
    return values.get(key) instanceof List<?> list ? list : List.of();
  }

  public boolean isEmpty() {
    return values.isEmpty();
  }

  public Map<String, Object> asMap() {
    return values;
  }

  /** Copy with one member replaced; used to enrich an evaluation with lesion context. */
  public Payload with(String key, Object value) {
    Map<String, Object> copy = new LinkedHashMap<>(values);
    copy.put(key, value);
    return new Payload(Collections.unmodifiableMap(copy));
  }
}
