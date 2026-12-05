package br.org.redisus.heal.fhir.server;

import br.org.redisus.heal.fhir.core.CorrelationIds;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.ServiceRole;
import br.org.redisus.heal.fhir.core.ServiceTokenRegistry;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.IPreResourceShowDetails;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.exceptions.AuthenticationException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Authenticates internal callers of the clinical FHIR store and applies {@link RoleAccessMatrix}.
 *
 * <p>The store is reachable only on the internal network, but network placement is not treated as
 * authentication: every request needs a service token. Fails closed when no token is configured.
 */
@Component
@Interceptor
public class ServiceAuthorizationInterceptor {

  private final ServiceTokenRegistry registry;

  public ServiceAuthorizationInterceptor(@Value("${heal.fhir.service-tokens:}") String serviceTokens) {
    this.registry = ServiceTokenRegistry.parse(serviceTokens);
  }

  @Hook(Pointcut.SERVER_INCOMING_REQUEST_PRE_HANDLED)
  public void authorize(RequestDetails request, RestOperationTypeEnum operation) {
    if (HealRequestContext.isInternal(request)) {
      return;
    }
    ServiceRole role =
        ServiceTokenRegistry.bearerToken(request.getHeader("Authorization"))
            .flatMap(registry::authenticate)
            .orElseThrow(() -> new AuthenticationException("Credencial de serviço ausente ou inválida."));
    request.getUserData().put(HealRequestContext.ROLE_KEY, role);
    request
        .getUserData()
        .put(
            HealRequestContext.CORRELATION_KEY,
            CorrelationIds.acceptOrGenerate(request.getHeader(HealFhir.CORRELATION_HEADER)));

    if (!RoleAccessMatrix.allowsOperation(role, operation, request.getOperation())) {
      throw new ForbiddenOperationException("Operação não permitida para este serviço.");
    }
    String resourceType = request.getResourceName();
    boolean write =
        operation == RestOperationTypeEnum.CREATE
            || operation == RestOperationTypeEnum.UPDATE
            || operation == RestOperationTypeEnum.PATCH;
    if (write && resourceType != null && !RoleAccessMatrix.allowsWrite(role, resourceType)) {
      throw new ForbiddenOperationException("Tipo de recurso não gravável por este serviço.");
    }
    if (!write
        && operation != RestOperationTypeEnum.TRANSACTION
        && operation != RestOperationTypeEnum.METADATA
        && !RoleAccessMatrix.allowsRead(role, resourceType)) {
      throw new ForbiddenOperationException("Tipo de recurso não legível por este serviço.");
    }
  }

  /** Second line of defence: covers _include, _revinclude and transaction/batch read entries. */
  @Hook(Pointcut.STORAGE_PRESHOW_RESOURCES)
  public void filterShownResources(IPreResourceShowDetails details, RequestDetails request) {
    if (HealRequestContext.isInternal(request)) {
      return;
    }
    ServiceRole role =
        HealRequestContext.role(request)
            .orElseThrow(() -> new AuthenticationException("Credencial de serviço ausente ou inválida."));
    for (int i = 0; i < details.size(); i++) {
      IBaseResource resource = details.getResource(i);
      if (resource != null && !RoleAccessMatrix.allowsRead(role, resource.fhirType())) {
        throw new ForbiddenOperationException("Tipo de recurso não legível por este serviço.");
      }
    }
  }
}
