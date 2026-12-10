package br.org.redisus.heal.clinical.web;

import br.org.redisus.heal.clinical.security.AuthenticationFilter;
import br.org.redisus.heal.clinical.security.RateLimiter;
import br.org.redisus.heal.clinical.security.SecurityEvents;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.tomcat.util.http.fileupload.impl.SizeLimitExceededException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Turns every failure into the problem envelope; unexpected errors never echo their message. */
@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

  private final SecurityEvents events;
  private final RateLimiter rateLimiter;

  public ApiExceptionHandler(SecurityEvents events, RateLimiter rateLimiter) {
    this.events = events;
    this.rateLimiter = rateLimiter;
  }

  @ExceptionHandler(ApiException.class)
  ResponseEntity<Map<String, Object>> handle(ApiException problem, HttpServletRequest request) {
    String requestId = RequestIds.current(request);
    if (problem.status() == 401 || problem.status() == 403) {
      events.record(AuthenticationFilter.current(request), "authorization_denied", "denied", problem.code(),
          request.getRequestURI(), requestId);
    }
    ResponseEntity.BodyBuilder response = ResponseEntity.status(problem.status())
        .contentType(MediaType.parseMediaType(Problems.CONTENT_TYPE));
    if (problem.status() == 429) {
      response.header(HttpHeaders.RETRY_AFTER, Long.toString(rateLimiter.windowSeconds()));
    }
    return response.body(Problems.body(problem, request.getRequestURI(), requestId));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  ResponseEntity<Map<String, Object>> notFound(HttpServletRequest request) {
    return handle(new ApiException(404, "The requested URL was not found on the server. If you entered the URL manually please check your spelling and try again."), request);
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  ResponseEntity<Map<String, Object>> methodNotAllowed(HttpServletRequest request) {
    return handle(new ApiException(405, "The method is not allowed for the requested URL."), request);
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<Map<String, Object>> unsupportedMedia(HttpServletRequest request) {
    return handle(new ApiException(415, "content-type must be application/json"), request);
  }

  /** Upload limits are enforced by the servlet container before the controller runs. */
  @ExceptionHandler({MaxUploadSizeExceededException.class, SizeLimitExceededException.class})
  ResponseEntity<Map<String, Object>> tooLarge(HttpServletRequest request) {
    return handle(new ApiException(413, "uploaded image exceeds maximum size"), request);
  }

  @ExceptionHandler(MultipartException.class)
  ResponseEntity<Map<String, Object>> badMultipart(HttpServletRequest request) {
    return handle(new ApiException(400, "malformed multipart request"), request);
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<Map<String, Object>> unexpected(Exception error, HttpServletRequest request) {
    String requestId = RequestIds.current(request);
    // Type only: messages of unexpected errors can carry request content.
    LOG.error("unexpected API error {} request_id={}", error.getClass().getSimpleName(), requestId);
    return handle(new ApiException(500, "unexpected backend error"), request);
  }
}
