package br.org.redisus.heal.gateway.takere;

import br.org.redisus.heal.gateway.audit.RequestAudit;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.GatewayRequests;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.takere.TakereSettings.Partner;
import br.org.redisus.heal.gateway.web.CorrelationIdFilter;
import br.org.redisus.heal.platform.audit.AuditTrail;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.hl7.fhir.r4.model.Subscription;
import org.hl7.fhir.r4.model.Subscription.SubscriptionChannelType;
import org.hl7.fhir.r4.model.Subscription.SubscriptionStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Restricted R4 rest-hook facade. Outbound requests are built from operator configuration only. */
@RestController
@ConditionalOnProperty(name = "heal.gateway.events.enabled", havingValue = "true")
@RequestMapping("/fhir/Subscription")
public class TakereSubscriptionController {

  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .build();

  private final GatewayRequests requests;
  private final TakereSettings settings;
  private final TakereSubscriptions subscriptions;
  private final AuditTrail audit;
  private final String base;

  public TakereSubscriptionController(GatewayRequests requests, TakereSettings settings,
      TakereSubscriptions subscriptions, AuditTrail audit, GatewayProperties gateway) {
    this.requests = requests;
    this.settings = settings;
    this.subscriptions = subscriptions;
    this.audit = audit;
    this.base = gateway.publicBaseUrl().toString().replaceFirst("/$", "") + "/Subscription/";
  }

  @PostMapping
  @Transactional
  public ResponseEntity<String> create(HttpServletRequest http) {
    RequestAudit trail = RequestAudit.begin(http, CorrelationIdFilter.current(http), "subscription_create")
        .target("Subscription", "new");
    Partner partner = authorize(trail, Interaction.CREATE);
    validate(http, partner);
    var registration = subscriptions.register(partner);
    int status = registration.created() ? 201 : 200;
    HttpHeaders headers = new HttpHeaders();
    headers.setLocation(URI.create(base + registration.id()));
    trail.target("Subscription", registration.id().toString()).finish(audit, "succeeded", status);
    return requests.fhirResponse(status, activeResource(partner, registration.id()), headers);
  }

  @GetMapping("/{id}")
  public ResponseEntity<String> read(@PathVariable String id, HttpServletRequest http) {
    RequestAudit trail = RequestAudit.begin(http, CorrelationIdFilter.current(http), "subscription_read")
        .target("Subscription", "-");
    Partner partner = authorize(trail, Interaction.READ);
    UUID key = subscriptionId(id);
    trail.target("Subscription", key.toString());
    if (subscriptions.active(partner).filter(key::equals).isEmpty()) {
      throw FhirProblem.notFound();
    }
    trail.finish(audit, "succeeded", 200);
    return requests.fhirResponse(200, activeResource(partner, key), null);
  }

  @DeleteMapping("/{id}")
  @Transactional
  public ResponseEntity<Void> revoke(@PathVariable String id, HttpServletRequest http) {
    RequestAudit trail = RequestAudit.begin(http, CorrelationIdFilter.current(http), "subscription_delete")
        .target("Subscription", "-");
    Partner partner = authorize(trail, Interaction.DELETE);
    UUID key = subscriptionId(id);
    trail.target("Subscription", key.toString());
    if (!subscriptions.revoke(partner, key)) {
      throw FhirProblem.notFound();
    }
    trail.finish(audit, "succeeded", 204);
    return ResponseEntity.noContent().build();
  }

  private Partner authorize(RequestAudit trail, Interaction interaction) {
    SmartAccess access = requests.access();
    trail.access(access);
    if (access.grantFor("Subscription", interaction).orElse(null) != Context.SYSTEM
        || (interaction == Interaction.CREATE && access.grantFor("Task", Interaction.READ).orElse(null) != Context.SYSTEM)) {
      throw FhirProblem.forbidden("subscription_scope", "Solicite os escopos de sistema para esta operação.");
    }
    return settings.partner(access).orElseThrow(() ->
        FhirProblem.forbidden("subscription_client", "O sistema não está habilitado para notificações."));
  }

  private static UUID subscriptionId(String id) {
    try {
      UUID key = UUID.fromString(id);
      if (key.toString().equals(id)) {
        return key;
      }
    } catch (IllegalArgumentException ignored) {
      // Malformed and unknown subscriptions are indistinguishable to callers.
    }
    throw FhirProblem.notFound();
  }

  private void validate(HttpServletRequest http, Partner partner) {
    GatewayRequests.requireFhirJson(http);
    byte[] body = GatewayRequests.readBody(http, 8192);
    try {
      JsonNode submitted = JSON.readTree(body);
      JsonNode reason = submitted.path("reason");
      if (!reason.isString() || reason.asString().isBlank() || reason.asString().length() > 256) {
        throw FhirProblem.unprocessable("subscription_reason", "Informe uma finalidade breve, sem dados pessoais.");
      }
      // Compare the entire object with the HAPI-generated shape. Extra headers, payload, end,
      // extensions, contained resources and duplicate keys must never be silently accepted.
      Subscription expected = resource(partner, SubscriptionStatus.REQUESTED, reason.asString());
      if (!submitted.equals(JSON.readTree(requests.encode(expected)))) {
        throw FhirProblem.unprocessable("subscription_contract",
            "Envie a assinatura solicitada com o filtro e o destino cadastrados, sem cabeçalhos ou conteúdo adicional.");
      }
    } catch (JacksonException e) {
      throw FhirProblem.badRequest("subscription_json", "Envie um único recurso Subscription em JSON válido.");
    }
  }

  private static Subscription activeResource(Partner partner, UUID id) {
    Subscription active = resource(partner, SubscriptionStatus.ACTIVE, "Avisos de processamento de imagens");
    active.setId(id.toString());
    return active;
  }

  private static Subscription resource(Partner partner, SubscriptionStatus status, String reason) {
    Subscription subscription = new Subscription().setStatus(status).setReason(reason)
        .setCriteria("Task?requester=Organization/" + partner.requester() + "&owner=Organization/" + partner.owner());
    subscription.getChannel().setType(SubscriptionChannelType.RESTHOOK).setEndpoint(partner.endpoint().toString());
    return subscription;
  }
}
