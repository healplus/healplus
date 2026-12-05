package br.org.redisus.heal.gateway.web;

import br.org.redisus.heal.fhir.core.CorrelationIds;
import br.org.redisus.heal.fhir.core.HealFhir;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Accepts a well-formed {@code X-Correlation-ID} or issues one, exposes it in the response and in
 * the logging context, and forwards it to the FHIR store so the outbox event carries the same id.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String ATTRIBUTE = CorrelationIdFilter.class.getName();

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String correlationId = CorrelationIds.acceptOrGenerate(request.getHeader(HealFhir.CORRELATION_HEADER));
    request.setAttribute(ATTRIBUTE, correlationId);
    response.setHeader(HealFhir.CORRELATION_HEADER, correlationId);
    MDC.put("correlationId", correlationId);
    try {
      chain.doFilter(request, response);
    } finally {
      MDC.remove("correlationId");
    }
  }

  public static String current(HttpServletRequest request) {
    Object value = request.getAttribute(ATTRIBUTE);
    return value instanceof String id ? id : CorrelationIds.generate();
  }
}
