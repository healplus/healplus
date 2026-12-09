package br.org.redisus.heal.clinical.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.regex.Pattern;

/** Request correlation id: the caller's {@code X-Request-ID} when well formed, otherwise a UUID. */
public final class RequestIds {

  public static final String HEADER = "X-Request-ID";
  private static final String ATTRIBUTE = RequestIds.class.getName();
  private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9._:-]{8,128}$");

  private RequestIds() {}

  public static String current(HttpServletRequest request) {
    Object existing = request.getAttribute(ATTRIBUTE);
    if (existing instanceof String id) {
      return id;
    }
    String supplied = request.getHeader(HEADER);
    // Only safe values are echoed, so the header cannot inject content into logs or responses.
    String id = supplied != null && SAFE.matcher(supplied).matches() ? supplied : UUID.randomUUID().toString();
    request.setAttribute(ATTRIBUTE, id);
    return id;
  }
}
