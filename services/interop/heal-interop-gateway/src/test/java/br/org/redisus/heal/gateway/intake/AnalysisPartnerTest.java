package br.org.redisus.heal.gateway.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Action;
import br.org.redisus.heal.gateway.consent.ConsentEvaluator.Decision;
import br.org.redisus.heal.gateway.consent.ConsentService;
import br.org.redisus.heal.gateway.fhir.AccessPolicy;
import br.org.redisus.heal.gateway.fhir.CareRelationshipService;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.PatientCompartment;
import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.takere.TakereSettings;
import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import ca.uhn.fhir.context.FhirContext;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;

class AnalysisPartnerTest {
  private final TakereSettings settings = new TakereSettings(List.of(route("a"), route("b")), false);
  private final ConsentService consents = mock(ConsentService.class);
  private final AccessPolicy policy = new AccessPolicy(
      new PatientCompartment(FhirContext.forR4Cached()), mock(CareRelationshipService.class), consents, settings);
  private final IntakeBatch batch = new IntakeBatch("p1", Optional.empty(), List.of());

  @Test
  void unregisteredSubmissionHasNoRoutingIdentity() {
    Task task = ImageIntakeService.newTask(batch, "key", "hash", Optional.empty());
    assertThat(task.hasRequester()).isFalse();
    assertThat(task.hasOwner()).isFalse();
    assertThat(AnalysisScope.present(task)).isFalse();
  }

  @Test
  void samePatientAccessDoesNotGrantAnotherOrganizationItsTasksImagesOrOutputs() {
    SmartAccess a = partner("a");
    SmartAccess b = partner("b");
    Task task = ImageIntakeService.newTask(batch, "key", "hash", policy.analysisPartner(a));
    assertThat(task.getRequester().getReference()).isEqualTo("Organization/a");
    assertThat(task.getOwner().getReference()).isEqualTo("Organization/heal");
    assertThat(AnalysisScope.matches(task, "a", "heal")).isTrue();
    assertThatThrownBy(() -> policy.authorizeAnalysis(b, task)).isInstanceOf(AccessDeniedProblem.class);

    for (Resource resource : List.<Resource>of(
        new Media().setSubject(task.getFor().copy()),
        new Observation().setSubject(task.getFor().copy()),
        new DiagnosticReport().setSubject(task.getFor().copy()))) {
      assertThatThrownBy(() -> policy.authorizeAnalysis(a, resource)).isInstanceOf(AccessDeniedProblem.class);
      AnalysisScope.propagate(task, resource);
      for (Interaction interaction : List.of(Interaction.READ, Interaction.SEARCH)) {
        assertThatCode(() -> authorize(a, resource, interaction)).doesNotThrowAnyException();
        assertThatThrownBy(() -> authorize(b, resource, interaction)).isInstanceOf(AccessDeniedProblem.class);
      }
    }
    authorize(a, task, Interaction.READ);
    when(consents.decide("p1", "a", Action.ACCESS, "test")).thenReturn(Decision.DENY);
    assertThatThrownBy(() -> authorize(a, task, Interaction.READ)).isInstanceOf(AccessDeniedProblem.class);
  }

  @Test
  void searchCannotSelectAnotherOrganizationsLabelOrProjectItAway() {
    SmartAccess a = partner("a");
    var query = new LinkedMultiValueMap<String, String>();
    query.add("_security", AnalysisScope.SYSTEM + "|b:heal");
    policy.restrictAnalysisSearch(a, "Task", query);
    assertThat(query.get("_security")).containsExactly(AnalysisScope.SYSTEM + "|a:heal");
    query.add("_elements", "subject");
    assertThatThrownBy(() -> policy.restrictAnalysisSearch(a, "Media", query)).isInstanceOf(FhirProblem.class);
  }

  @Test
  void invalidOrAmbiguousAssignmentFailsClosed() {
    SmartAccess a = partner("a");
    Task task = ImageIntakeService.newTask(batch, "key", "hash", policy.analysisPartner(a));
    task.setRequester(new Reference("Organization/b"));
    assertThatThrownBy(() -> policy.authorizeAnalysis(a, task)).isInstanceOf(AccessDeniedProblem.class);
    task.setRequester(new Reference("Organization/a"));
    AnalysisScope.tag(task, "b", "heal");
    assertThatThrownBy(() -> policy.authorizeAnalysis(a, task)).isInstanceOf(AccessDeniedProblem.class);
  }

  private SmartAccess partner(String client) {
    SmartAccess access = new SmartAccess(client, client, "system", "system-client",
        SmartScope.parse(List.of("system/*.rs")), Optional.empty(), Optional.empty(), false, "https://idp.test");
    when(consents.decide("p1", client, Action.ACCESS, "test")).thenReturn(Decision.PERMIT);
    return access;
  }

  private static Partner route(String client) {
    return new Partner("https://idp.test", client, client, "heal", URI.create("https://" + client + ".test/hook"),
        java.util.UUID.randomUUID().toString());
  }

  private void authorize(SmartAccess access, Resource resource, Interaction interaction) {
    policy.authorizeResult(access, Context.SYSTEM, resource, interaction, "test", new AccessPolicy.Decisions());
  }
}
