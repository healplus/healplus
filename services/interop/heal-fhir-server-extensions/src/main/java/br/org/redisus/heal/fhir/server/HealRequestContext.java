package br.org.redisus.heal.fhir.server;

import br.org.redisus.heal.fhir.core.CorrelationIds;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.ServiceRole;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import java.util.Optional;

/** Request-scoped values set by {@link ServiceAuthorizationInterceptor}. */
final class HealRequestContext {

  static final String ROLE_KEY = HealRequestContext.class.getName() + ".role";
  static final String CORRELATION_KEY = HealRequestContext.class.getName() + ".correlation";

  private HealRequestContext() {}

  /**
   * Internal server work (package installation, bulk export batch steps) runs with {@link
   * SystemRequestDetails} or without request details and is not subject to caller policy.
   */
  static boolean isInternal(RequestDetails request) {
    return request == null || request instanceof SystemRequestDetails;
  }

  static Optional<ServiceRole> role(RequestDetails request) {
    if (request == null) {
      return Optional.empty();
    }
    Object value = request.getUserData().get(ROLE_KEY);
    return value instanceof ServiceRole role ? Optional.of(role) : Optional.empty();
  }

  static String correlationId(RequestDetails request) {
    if (request == null) {
      return null;
    }
    Object stored = request.getUserData().get(CORRELATION_KEY);
    if (stored instanceof String value) {
      return value;
    }
    String inbound = request.getHeader(HealFhir.CORRELATION_HEADER);
    return CorrelationIds.isValid(inbound) ? inbound : null;
  }
}
