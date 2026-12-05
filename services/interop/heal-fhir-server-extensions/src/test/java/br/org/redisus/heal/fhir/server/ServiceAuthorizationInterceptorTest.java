package br.org.redisus.heal.fhir.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.org.redisus.heal.fhir.core.ServiceRole;
import br.org.redisus.heal.fhir.core.ServiceTokenRegistry;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.IPreResourceShowDetails;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.AuthenticationException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import java.util.HashMap;
import java.util.Map;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;

class ServiceAuthorizationInterceptorTest {

  private static final String ML = "ml-platform-token-0123456789abcdefghijklmnop";
  private static final String EXPORT = "data-export-token-0123456789abcdefghijklmnop";
  private static final String GATEWAY = "gateway-token-0123456789abcdefghijklmnopqrst";

  private final ServiceAuthorizationInterceptor interceptor =
      new ServiceAuthorizationInterceptor(
          "ml-platform:" + ServiceTokenRegistry.sha256Hex(ML)
              + ",data-export:" + ServiceTokenRegistry.sha256Hex(EXPORT)
              + ",gateway:" + ServiceTokenRegistry.sha256Hex(GATEWAY));

  @Test
  void rejectsMissingOrUnknownTokens() {
    assertThatThrownBy(() -> interceptor.authorize(request(null, "Patient", null), RestOperationTypeEnum.READ))
        .isInstanceOf(AuthenticationException.class);
    assertThatThrownBy(
            () -> interceptor.authorize(request("Bearer " + ML + "x", "Task", null), RestOperationTypeEnum.READ))
        .isInstanceOf(AuthenticationException.class);
  }

  @Test
  void failsClosedWhenNoTokenIsConfigured() {
    ServiceAuthorizationInterceptor unconfigured = new ServiceAuthorizationInterceptor("");
    assertThatThrownBy(
            () -> unconfigured.authorize(request("Bearer " + ML, "Task", null), RestOperationTypeEnum.READ))
        .isInstanceOf(AuthenticationException.class);
  }

  @Test
  void mlPlatformReadsTasksButNotPatients() {
    RequestDetails task = request("Bearer " + ML, "Task", null);
    interceptor.authorize(task, RestOperationTypeEnum.SEARCH_TYPE);
    assertThat(task.getUserData()).containsEntry(HealRequestContext.ROLE_KEY, ServiceRole.ML_PLATFORM);
    assertThat(task.getUserData().get(HealRequestContext.CORRELATION_KEY)).isNotNull();

    assertThatThrownBy(
            () -> interceptor.authorize(request("Bearer " + ML, "Patient", null), RestOperationTypeEnum.READ))
        .isInstanceOf(ForbiddenOperationException.class);
    assertThatThrownBy(
            () -> interceptor.authorize(request("Bearer " + ML, "Patient", null), RestOperationTypeEnum.CREATE))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void includedPatientsAreBlockedForMlPlatform() {
    RequestDetails search = request("Bearer " + ML, "Task", null);
    interceptor.authorize(search, RestOperationTypeEnum.SEARCH_TYPE);
    IPreResourceShowDetails details = mock(IPreResourceShowDetails.class);
    when(details.size()).thenReturn(1);
    when(details.getResource(0)).thenReturn(new Patient());
    assertThatThrownBy(() -> interceptor.filterShownResources(details, search))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void onlyDataExportRunsExport() {
    assertThatCode(
            () -> interceptor.authorize(
                request("Bearer " + EXPORT, null, "$export"), RestOperationTypeEnum.EXTENDED_OPERATION_SERVER))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () -> interceptor.authorize(
                request("Bearer " + GATEWAY, null, "$export"), RestOperationTypeEnum.EXTENDED_OPERATION_SERVER))
        .isInstanceOf(ForbiddenOperationException.class);
    assertThatThrownBy(
            () -> interceptor.authorize(request("Bearer " + EXPORT, "Patient", null), RestOperationTypeEnum.READ))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void gatewayCannotDelete() {
    assertThatThrownBy(
            () -> interceptor.authorize(request("Bearer " + GATEWAY, "Patient", null), RestOperationTypeEnum.DELETE))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void internalServerWorkIsNotIntercepted() {
    assertThatCode(() -> interceptor.authorize(new SystemRequestDetails(), RestOperationTypeEnum.CREATE))
        .doesNotThrowAnyException();
  }

  static RequestDetails request(String authorization, String resourceName, String operation) {
    RequestDetails request = mock(RequestDetails.class);
    Map<Object, Object> userData = new HashMap<>();
    when(request.getUserData()).thenReturn(userData);
    when(request.getHeader("Authorization")).thenReturn(authorization);
    when(request.getResourceName()).thenReturn(resourceName);
    when(request.getOperation()).thenReturn(operation);
    return request;
  }

  static RequestDetails authenticated(ServiceRole role) {
    RequestDetails request = request(null, null, null);
    request.getUserData().put(HealRequestContext.ROLE_KEY, role);
    request.getUserData().put(HealRequestContext.CORRELATION_KEY, "corr-12345678");
    return request;
  }
}
