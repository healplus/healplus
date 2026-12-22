package br.org.redisus.heal.gateway.takere;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.consent.ConsentService;
import br.org.redisus.heal.gateway.events.ClinicalEvent;
import br.org.redisus.heal.gateway.fhir.GatewayRequests;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import br.org.redisus.heal.gateway.takere.TakereDelivery.Pending;
import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import br.org.redisus.heal.platform.audit.AuditTrail;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.Task.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentMatchers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class TakereDeliveryTest {

  private final Partner partner = new Partner("https://idp.test", "test-a", "takere-a", "healplus-001",
      URI.create("https://a.test/notify"), UUID.randomUUID().toString());
  private final TakereSettings settings = new TakereSettings(List.of(partner), false);
  private final Pending item = new Pending(UUID.randomUUID(), "task01", "3", Instant.parse("2026-01-01T00:00:00Z"), 1);
  private final String correlation = item.id().toString();
  private final Task task = new Task();
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final InternalFhirClient store = mock(InternalFhirClient.class);
  private final GatewayRequests requests = mock(GatewayRequests.class);
  private final TakereSubscriptions subscriptions = mock(TakereSubscriptions.class);
  private final ConsentService consents = mock(ConsentService.class);
  private final TakereWebhook webhook = mock(TakereWebhook.class);
  private final AuditTrail audit = mock(AuditTrail.class);
  private TakereDelivery delivery;

  @BeforeEach
  void setUp() {
    var manager = mock(PlatformTransactionManager.class);
    when(manager.getTransaction(any())).thenAnswer(ignored -> mock(TransactionStatus.class));
    delivery = new TakereDelivery(jdbc, new TransactionTemplate(manager), store, requests,
        settings, subscriptions, consents, webhook, audit);

    task.setId(item.task());
    task.getMeta().setVersionId(item.version());
    task.getCode().addCoding().setSystem(HealFhir.TASK_CODE_SYSTEM).setCode(HealFhir.TASK_CODE_IMAGE_ANALYSIS);
    task.setStatus(TaskStatus.COMPLETED);
    task.setFor(new Reference("Patient/p1"));
    task.setRequester(new Reference("Organization/" + partner.requester()));
    task.setOwner(new Reference("Organization/" + partner.owner()));
    AnalysisScope.tag(task, partner.requester(), partner.owner());

    byte[] body = new byte[0];
    when(store.get("Task/" + item.task(), null, correlation))
        .thenReturn(new InternalFhirClient.Response(200, new HttpHeaders(), body));
    when(requests.parseStoreResponse(body)).thenReturn(task);
    when(subscriptions.active(partner, item.occurredAt())).thenReturn(Optional.of(UUID.randomUUID()));
    when(consents.decide("p1", partner.clientId(), Action.ACCESS, correlation)).thenReturn(Decision.PERMIT);
    when(consents.decide("p1", partner.clientId(), Action.DISCLOSE, correlation)).thenReturn(Decision.PERMIT);
  }

  @ParameterizedTest
  @EnumSource(value = TaskStatus.class, names = {"COMPLETED", "REJECTED", "FAILED"})
  void notifiesTerminalStateUsingTheSameEventId(TaskStatus status) throws Exception {
    task.setStatus(status);
    when(webhook.send(partner, item.id(), item.task(), status.toCode())).thenReturn(204);

    assertThat(delivery.dispatch(item)).isEqualTo("delivered");

    verify(webhook).send(partner, item.id(), item.task(), status.toCode());
  }

  @ParameterizedTest
  @CsvSource({"ACCESS,DENY", "DISCLOSE,DENY", "ACCESS,NO_CONSENT", "DISCLOSE,NO_CONSENT"})
  void rechecksEachConsentBeforeSending(Action action, Decision decision) throws Exception {
    when(consents.decide("p1", partner.clientId(), action, correlation)).thenReturn(decision);

    assertThat(delivery.dispatch(item)).isEqualTo("suppressed");
    verifyNoInteractions(webhook);
  }

  @Test
  void cancellationBeforeRetrySuppressesTheSecondAttempt() throws Exception {
    when(webhook.send(partner, item.id(), item.task(), "completed")).thenReturn(503);
    assertThat(delivery.dispatch(item)).isEqualTo("pending");
    when(subscriptions.active(partner, item.occurredAt())).thenReturn(Optional.empty());

    assertThat(delivery.dispatch(attempt(2))).isEqualTo("suppressed");
    verify(webhook).send(partner, item.id(), item.task(), "completed");
  }

  @Test
  void scopeMismatchOrChangedRecipientDoesNotRedirectAnEvent() throws Exception {
    task.setRequester(new Reference("Organization/takere-b"));
    assertThat(delivery.dispatch(item)).isEqualTo("suppressed");
    task.setRequester(new Reference("Organization/" + partner.requester()));
    task.setOwner(new Reference("Organization/other"));
    assertThat(delivery.dispatch(item)).isEqualTo("suppressed");
    task.setOwner(new Reference("Organization/" + partner.owner()));
    task.getMeta().getSecurity().clear();
    assertThat(delivery.dispatch(item)).isEqualTo("suppressed");
    verifyNoInteractions(subscriptions, consents, webhook);
  }

  @Test
  void ignoresStaleVersionsAndNonterminalTasks() throws Exception {
    task.getMeta().setVersionId("4");
    assertThat(delivery.dispatch(item)).isEqualTo("suppressed");
    task.getMeta().setVersionId(item.version());
    task.setStatus(TaskStatus.INPROGRESS);
    assertThat(delivery.dispatch(item)).isEqualTo("suppressed");
    verifyNoInteractions(subscriptions, consents, webhook);
  }

  @ParameterizedTest
  @CsvSource({"503,pending", "408,pending", "429,pending", "403,failed", "400,failed", "302,failed"})
  void classifiesHTTPFailures(int code, String state) throws Exception {
    when(webhook.send(partner, item.id(), item.task(), "completed")).thenReturn(code);
    assertThat(delivery.dispatch(item)).isEqualTo(state);
  }

  @Test
  void timesOutWithBackoffAndStopsAfterFiveAttempts() throws Exception {
    when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Pending>>any()))
        .thenReturn(List.of(item)).thenReturn(List.of(attempt(5))).thenReturn(List.of());
    when(webhook.send(partner, item.id(), item.task(), "completed")).thenThrow(new HttpTimeoutException("timeout"));

    delivery.drain();

    verify(jdbc).update(contains("UPDATE takere_delivery"), eq("pending"), eq(1), eq(2), eq(item.id()));
    verify(jdbc).update(contains("UPDATE takere_delivery"), eq("failed"), eq(5), eq(32), eq(item.id()));
    verify(webhook, times(2)).send(partner, item.id(), item.task(), "completed");
    verify(audit, times(2)).record(any());
  }

  @ParameterizedTest
  @CsvSource({
      "resource.updated, Task, ml-platform, 3, true",
      "resource.created, Task, ml-platform, 3, false",
      "resource.updated, Observation, ml-platform, 3, false",
      "resource.updated, Task, gateway, 3, false",
      "resource.updated, Task, ml-platform, invalid, false"
  })
  void queuesOnlyTaskChangesFromTheWorker(String change, String type, String role, String version, boolean accept) {
    var event = new ClinicalEvent(item.id(), change, type, item.task(), version, correlation, role,
        item.occurredAt().toString());
    assertThat(new TakereRoute(jdbc, settings).accepts(event)).isEqualTo(accept);
    assertThat(new TakereRoute(jdbc, new TakereSettings(List.of(), false)).accepts(event)).isFalse();
  }

  private Pending attempt(int number) {
    return new Pending(item.id(), item.task(), item.version(), item.occurredAt(), number);
  }
}
