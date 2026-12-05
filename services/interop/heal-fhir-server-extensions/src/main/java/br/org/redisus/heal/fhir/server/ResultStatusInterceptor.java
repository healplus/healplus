package br.org.redisus.heal.fhir.server;

import br.org.redisus.heal.fhir.core.PolicyViolationException;
import br.org.redisus.heal.fhir.core.ResultStatusPolicy;
import br.org.redisus.heal.fhir.core.ServiceRole;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.exceptions.AuthenticationException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Component;

/**
 * Applies the write rules at storage time, so they also hold for each entry of a transaction:
 * resource types per role and {@link ResultStatusPolicy} (ML writes preliminary only, finalization
 * needs professional review recorded by the clinical core).
 */
@Component
@Interceptor
public class ResultStatusInterceptor {

  @Hook(Pointcut.STORAGE_PRESTORAGE_RESOURCE_CREATED)
  public void onCreate(IBaseResource resource, RequestDetails request) {
    enforce(request, null, resource);
  }

  @Hook(Pointcut.STORAGE_PRESTORAGE_RESOURCE_UPDATED)
  public void onUpdate(IBaseResource previous, IBaseResource next, RequestDetails request) {
    enforce(request, previous, next);
  }

  @Hook(Pointcut.STORAGE_PRESTORAGE_RESOURCE_DELETED)
  public void onDelete(IBaseResource resource, RequestDetails request) {
    if (HealRequestContext.isInternal(request)) {
      return;
    }
    // Clinical records are corrected with entered-in-error, never physically deleted by callers.
    throw new ForbiddenOperationException("Exclusão de registros clínicos não é permitida.");
  }

  private static void enforce(RequestDetails request, IBaseResource previous, IBaseResource next) {
    if (HealRequestContext.isInternal(request)) {
      return;
    }
    ServiceRole role =
        HealRequestContext.role(request)
            .orElseThrow(() -> new AuthenticationException("Credencial de serviço ausente ou inválida."));
    if (!RoleAccessMatrix.allowsWrite(role, next.fhirType())) {
      throw new ForbiddenOperationException("Tipo de recurso não gravável por este serviço.");
    }
    try {
      ResultStatusPolicy.check(role, (Resource) previous, (Resource) next);
    } catch (PolicyViolationException violation) {
      throw new UnprocessableEntityException(violation.getMessage());
    }
  }
}
