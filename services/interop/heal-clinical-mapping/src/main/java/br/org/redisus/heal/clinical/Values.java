package br.org.redisus.heal.clinical;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Normalization rules shared by the mapper and the case exporter. */
public final class Values {

  /** FHIR R4 {@code id}: 1 to 64 of {@code [A-Za-z0-9\-.]}. */
  public static final Pattern FHIR_ID = Pattern.compile("[A-Za-z0-9\\-.]{1,64}");

  private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
  private static final Pattern DATE_TIME_WITH_ZONE =
      Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?(Z|[+-]\\d{2}:\\d{2})");
  private static final Pattern DATE_TIME_WITHOUT_ZONE =
      Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");

  private Values() {}

  /** Trimmed text, or {@code null} for null, blank or container values. Integral numbers drop ".0". */
  public static String text(Object value) {
    if (value == null || value instanceof Map<?, ?> || value instanceof Collection<?>) {
      return null;
    }
    if (value instanceof Double || value instanceof Float) {
      double number = ((Number) value).doubleValue();
      if (number == Math.rint(number) && !Double.isInfinite(number)) {
        return Long.toString((long) number);
      }
    }
    String text = value.toString().trim();
    return text.isEmpty() ? null : text;
  }

  /** First value that is not null, blank, or an empty container. */
  public static Object firstNonEmpty(Object... values) {
    for (Object value : values) {
      if (value instanceof String text) {
        if (!text.isBlank()) {
          return value;
        }
      } else if (value instanceof Map<?, ?> map) {
        if (!map.isEmpty()) {
          return value;
        }
      } else if (value instanceof Collection<?> collection) {
        if (!collection.isEmpty()) {
          return value;
        }
      } else if (value != null) {
        return value;
      }
    }
    return null;
  }

  public static String firstText(Object... values) {
    for (Object value : values) {
      String text = text(value);
      if (text != null) {
        return text;
      }
    }
    return null;
  }

  /** Finite number, or {@code null} for absent or non-numeric values. */
  public static Double number(Object value) {
    if (value instanceof Number number) {
      double result = number.doubleValue();
      return Double.isFinite(result) ? result : null;
    }
    String text = text(value);
    if (text == null) {
      return null;
    }
    try {
      double result = Double.parseDouble(text.replace(',', '.'));
      return Double.isFinite(result) ? result : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  public static Double firstNumber(Object... values) {
    for (Object value : values) {
      Double number = number(value);
      if (number != null) {
        return number;
      }
    }
    return null;
  }

  /** Decimal rounded like the clinical record (two places) without scientific notation. */
  public static BigDecimal decimal(double value, int scale) {
    BigDecimal rounded = BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_EVEN).stripTrailingZeros();
    return rounded.scale() < 0 ? rounded.setScale(0) : rounded;
  }

  /** ASCII lowercase with runs of other characters collapsed to one underscore. */
  public static String slugify(Object value) {
    String raw = value == null ? "" : value.toString();
    String ascii = Normalizer.normalize(raw, Normalizer.Form.NFKD).replaceAll("[^\\p{ASCII}]", "");
    StringBuilder slug = new StringBuilder();
    boolean lastSeparator = false;
    for (char c : ascii.toLowerCase(Locale.ROOT).toCharArray()) {
      if (Character.isLetterOrDigit(c)) {
        slug.append(c);
        lastSeparator = false;
      } else if (!lastSeparator) {
        slug.append('_');
        lastSeparator = true;
      }
    }
    return strip(slug.toString(), '_');
  }

  public static String resourceSlug(Object value) {
    return slugify(value).replace('_', '-');
  }

  /**
   * Deterministic resource id from the first usable value, so re-exporting the same case
   * produces the same ids (a transaction PUT is then an update, not a duplicate).
   */
  public static String stableId(String prefix, Object... candidates) {
    String normalizedPrefix = resourceSlug(prefix).isEmpty() ? prefix : resourceSlug(prefix);
    int maxLength = Math.max(1, 64 - normalizedPrefix.length() - 1);
    for (Object candidate : candidates) {
      String slug = resourceSlug(candidate);
      if (!slug.isEmpty()) {
        if (slug.startsWith(normalizedPrefix + "-")) {
          return truncate(slug, 64);
        }
        return normalizedPrefix + "-" + strip(truncate(slug, maxLength), '-');
      }
    }
    return normalizedPrefix + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
  }

  /** The value itself when it is a valid FHIR id; otherwise a stable id derived from it. */
  public static String fhirId(String prefix, Object... candidates) {
    for (Object candidate : candidates) {
      String text = text(candidate);
      if (text != null) {
        return FHIR_ID.matcher(text).matches() ? text : stableId(prefix, text);
      }
    }
    return stableId(prefix);
  }

  /**
   * Normalizes to a FHIR dateTime. A date stays a date; a time must carry its offset, because
   * FHIR R4 forbids local times and guessing the zone would move the clinical event.
   *
   * @return {@code null} when absent
   * @throws MappingException when present but not a FHIR date or zoned dateTime
   */
  public static String dateTime(Object value, String field) {
    String text = text(value);
    if (text == null) {
      return null;
    }
    if (DATE.matcher(text).matches() || DATE_TIME_WITH_ZONE.matcher(text).matches()) {
      return text;
    }
    if (DATE_TIME_WITHOUT_ZONE.matcher(text).matches()) {
      throw new MappingException(
          "datetime_without_offset", "O campo " + field + " precisa informar o fuso horário (por exemplo, -03:00).");
    }
    throw new MappingException("invalid_datetime", "O campo " + field + " não é uma data FHIR válida.");
  }

  /** True when the value is a full instant (FHIR {@code instant} requires seconds and offset). */
  public static boolean isInstant(String value) {
    return value != null
        && DATE_TIME_WITH_ZONE.matcher(value).matches()
        && value.length() >= "2026-01-01T00:00:00Z".length();
  }

  public static String titleCase(String value) {
    String spaced = value == null ? "" : value.replace('-', ' ').replace('_', ' ').trim();
    StringBuilder out = new StringBuilder();
    boolean start = true;
    for (char c : spaced.toCharArray()) {
      out.append(start ? Character.toUpperCase(c) : Character.toLowerCase(c));
      start = c == ' ';
    }
    return out.toString();
  }

  private static String truncate(String value, int length) {
    return value.length() <= length ? value : value.substring(0, length);
  }

  private static String strip(String value, char c) {
    int start = 0;
    int end = value.length();
    while (start < end && value.charAt(start) == c) {
      start++;
    }
    while (end > start && value.charAt(end - 1) == c) {
      end--;
    }
    return value.substring(start, end);
  }
}
