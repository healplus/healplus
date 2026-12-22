package br.org.redisus.heal.gateway.fhir;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.audit.RequestAudit;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.validation.FhirValidationService;
import br.org.redisus.heal.gateway.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * C-01 to C-05: the FHIR REST surface external systems see. Reads and searches are scoped to one
 * patient, every returned resource is checked again, and writes are validated before they reach
 * the store. Nothing is persisted here except audit entries.
 */
@RestController
@RequestMapping("/fhir")
public class FhirGatewayController {

  /** Parameters that would let a caller pull data from outside the authorized compartment. */
  static final Set<String> FORBIDDEN_PARAMETERS =
      Set.of("_include", "_revinclude", "_has", "_contained", "_containedType", "_filter", "_query", "_list",
          "_text", "_content");

  static final Set<String> PAGE_PARAMETERS =
      Set.of("_getpages", "_getpagesoffset", "_count", "_pretty", "_bundletype");

  private static final int MAX_COUNT = 100;

  private final InternalFhirClient store;
  private final GatewayRequests requests;
  private final AccessPolicy policy;
  private final PatientCompartment compartment;
  private final FhirValidationService validation;
  private final ResponseRewriter rewriter;
  private final AuditTrail audit;
  private final GatewayProperties properties;

  public FhirGatewayController(
      InternalFhirClient store,
      GatewayRequests requests,
      AccessPolicy policy,
      PatientCompartment compartment,
      FhirValidationService validation,
      ResponseRewriter rewriter,
      AuditTrail audit,
      GatewayProperties properties) {
    this.store = store;
    this.requests = requests;
    this.policy = policy;
    this.compartment = compartment;
    this.validation = validation;
    this.rewriter = rewriter;
    this.audit = audit;
    this.properties = properties;
  }

  @GetMapping("/{type}/{id}")
  public ResponseEntity<String> read(@PathVariable String type, @PathVariable String id, HttpServletRequest http) {
    return readVersion(type, id, null, http);
  }

  @GetMapping("/{type}/{id}/_history/{version}")
  public ResponseEntity<String> vread(
      @PathVariable String type, @PathVariable String id, @PathVariable String version, HttpServletRequest http) {
    return readVersion(type, id, GatewayRequests.requireId(version), http);
  }

  private ResponseEntity<String> readVersion(String type, String id, String version, HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    RequestAudit trail = RequestAudit.begin(http, correlationId, "fhir_read");
    GatewayRequests.requireType(type);
    GatewayRequests.requireId(id);
    trail.target(type, id);
    SmartAccess access = requests.access();
    trail.access(access);
    requireReadable(type);
    Context context = policy.requireScope(access, type, Interaction.READ);
    trail.meta("mode", context.name().toLowerCase(java.util.Locale.ROOT));
    if ("Patient".equals(type)) {
      // Decide before fetching, so an unauthorized caller cannot probe which ids exist.
      policy.authorizePatient(access, context, id, Interaction.READ, true, correlationId, new AccessPolicy.Decisions());
    }
    String path = type + "/" + id + (version == null ? "" : "/_history/" + version);
    InternalFhirClient.Response response = store.get(path, null, correlationId);
    if (response.status() == 404 || response.status() == 410) {
      throw FhirProblem.notFound();
    }
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
    IBaseResource resource = requests.parseStoreResponse(response.body());
    policy.authorizeResult(access, context, resource, Interaction.READ, correlationId, new AccessPolicy.Decisions());
    compartment.owners(resource).stream().findFirst().ifPresent(trail::patient);
    trail.finish(audit, "succeeded", 200);
    return requests.fhirResponse(200, resource, etag(response));
  }

  @GetMapping("/{type}")
  public ResponseEntity<String> search(
      @PathVariable String type, @RequestParam MultiValueMap<String, String> parameters, HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    RequestAudit trail = RequestAudit.begin(http, correlationId, "fhir_search");
    GatewayRequests.requireType(type);
    trail.target(type, "search");
    SmartAccess access = requests.access();
    trail.access(access);
    requireReadable(type);
    Context context = policy.requireScope(access, type, Interaction.SEARCH);
    trail.meta("mode", context.name().toLowerCase(java.util.Locale.ROOT));
    MultiValueMap<String, String> query = sanitizeSearch(parameters);
    policy.restrictAnalysisSearch(access, type, query);
    AccessPolicy.Decisions decisions = new AccessPolicy.Decisions();
    if (compartment.isPatientData(type)) {
      String patientId = boundPatient(type, query);
      trail.patient(patientId);
      policy.authorizePatient(access, context, patientId, Interaction.SEARCH, true, correlationId, decisions);
    }
    return forwardSearch(store.get(type, query, correlationId), access, context, correlationId, decisions, trail);
  }

  /** Continuation pages; results are checked again because the page token alone proves nothing. */
  @GetMapping
  public ResponseEntity<String> page(@RequestParam MultiValueMap<String, String> parameters, HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    RequestAudit trail = RequestAudit.begin(http, correlationId, "fhir_search");
    trail.target("Bundle", "page");
    SmartAccess access = requests.access();
    trail.access(access);
    if (!parameters.containsKey("_getpages") || !PAGE_PARAMETERS.containsAll(parameters.keySet())) {
      throw FhirProblem.badRequest("unsupported_system_search", "Busca em nível de sistema não é suportada.");
    }
    Context context =
        access.scopes().stream().map(scope -> scope.context()).min(Enum::compareTo).orElseThrow(
            () -> FhirProblem.forbidden("insufficient_scope", "O token não concede esta operação."));
    return forwardSearch(store.get("", parameters, correlationId), access, context, correlationId,
        new AccessPolicy.Decisions(), trail);
  }

  @PostMapping("/{type}")
  public ResponseEntity<String> create(@PathVariable String type, HttpServletRequest http) {
    return write(type, null, http);
  }

  @PutMapping("/{type}/{id}")
  public ResponseEntity<String> update(@PathVariable String type, @PathVariable String id, HttpServletRequest http) {
    return write(type, GatewayRequests.requireId(id), http);
  }

  private ResponseEntity<String> write(String type, String id, HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    Interaction interaction = id == null ? Interaction.CREATE : Interaction.UPDATE;
    RequestAudit trail = RequestAudit.begin(http, correlationId, id == null ? "fhir_create" : "fhir_update");
    GatewayRequests.requireType(type);
    trail.target(type, id == null ? "new" : id);
    SmartAccess access = requests.access();
    trail.access(access);
    if (!properties.access().writableTypes().contains(type)) {
      throw FhirProblem.forbidden("type_not_writable", "Este tipo de recurso não é gravável pelo gateway.");
    }
    Context context = policy.requireScope(access, type, interaction);
    trail.meta("mode", context.name().toLowerCase(java.util.Locale.ROOT));

    Resource resource = requests.parseStrict(GatewayRequests.readBody(http, properties.access().maxResourceBytes()));
    if (!type.equals(resource.fhirType())) {
      throw FhirProblem.badRequest("type_mismatch", "O tipo do recurso difere do endereço da requisição.");
    }
    if (id != null && !id.equals(resource.getIdElement().getIdPart())) {
      throw FhirProblem.badRequest("id_mismatch", "O id do recurso difere do endereço da requisição.");
    }
    if (id == null) {
      resource.setId((String) null);
    }
    stampOrigin(resource, access);

    AccessPolicy.Decisions decisions = new AccessPolicy.Decisions();
    boolean consentRequired = !"Consent".equals(type) && !("Patient".equals(type) && id == null);
    var owners = compartment.owners(resource);
    if (compartment.isPatientData(type) && owners.isEmpty() && !"Patient".equals(type)) {
      throw FhirProblem.unprocessable("patient_missing", "Informe o paciente do registro clínico.");
    }
    for (String patientId : owners) {
      policy.authorizePatient(access, context, patientId, interaction, consentRequired, correlationId, decisions);
    }
    owners.stream().findFirst().ifPresent(trail::patient);
    if (id != null) {
      // The current version must also be within the caller's reach (no moving data between patients).
      InternalFhirClient.Response current = store.get(type + "/" + id, null, correlationId);
      if (current.ok()) {
        IBaseResource existing = requests.parseStoreResponse(current.body());
        if (existing instanceof Resource previous && AnalysisScope.present(previous)) {
          throw FhirProblem.forbidden("protected_analysis", "Análises não podem ser substituídas pela rota genérica.");
        }
        for (String patientId : compartment.owners(existing)) {
          policy.authorizePatient(access, context, patientId, interaction, consentRequired, correlationId, decisions);
        }
      } else if (current.status() != 404 && current.status() != 410) {
        throw FhirProblem.upstream();
      }
    }

    validation.requireValid(resource);
    byte[] body = requests.encode(resource);
    String ifMatch = http.getHeader(HttpHeaders.IF_MATCH);
    InternalFhirClient.Response response =
        store.send(
            id == null ? HttpMethod.POST : HttpMethod.PUT,
            id == null ? type : type + "/" + id,
            body,
            ifMatch == null ? Map.of() : Map.of(HttpHeaders.IF_MATCH, ifMatch),
            correlationId);
    return relayWrite(response, trail);
  }

  private ResponseEntity<String> relayWrite(InternalFhirClient.Response response, RequestAudit trail) {
    if (response.status() == 412 || response.status() == 409) {
      throw new FhirProblem(response.status(), org.hl7.fhir.r4.model.OperationOutcome.IssueType.CONFLICT,
          "version_conflict", "O recurso foi alterado por outra operação. Leia a versão atual e tente novamente.");
    }
    if (response.status() == 400 || response.status() == 422) {
      // The store re-validated and refused; its diagnostics may quote content, so they are summarized.
      throw FhirProblem.unprocessable("store_validation_failed",
          "O servidor clínico recusou o recurso pelas regras de validação ou de revisão profissional.");
    }
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
    HttpHeaders headers = etag(response);
    URI location = response.headers().getLocation();
    if (location != null) {
      headers.setLocation(rewriter.publicLocation(location));
    }
    IBaseResource stored = requests.parseStoreResponse(response.body());
    if (stored.getIdElement().hasIdPart()) {
      trail.target(stored.fhirType(), stored.getIdElement().getIdPart());
    }
    trail.finish(audit, "succeeded", response.status());
    return requests.fhirResponse(response.status(), stored, headers);
  }

  private ResponseEntity<String> forwardSearch(
      InternalFhirClient.Response response,
      SmartAccess access,
      Context context,
      String correlationId,
      AccessPolicy.Decisions decisions,
      RequestAudit trail) {
    if (response.status() == 400) {
      throw FhirProblem.badRequest("invalid_search", "Parâmetros de busca inválidos.");
    }
    if (response.status() == 404 || response.status() == 410) {
      throw FhirProblem.notFound();
    }
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
    IBaseResource result = requests.parseStoreResponse(response.body());
    if (!(result instanceof Bundle bundle)) {
      throw FhirProblem.upstream();
    }
    for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
      if (entry.getResource() != null) {
        policy.authorizeResult(access, context, entry.getResource(), Interaction.SEARCH, correlationId, decisions);
      }
    }
    trail.meta("status", bundle.getEntry().size());
    trail.finish(audit, "succeeded", 200);
    return requests.fhirResponse(200, bundle, null);
  }

  MultiValueMap<String, String> sanitizeSearch(MultiValueMap<String, String> parameters) {
    MultiValueMap<String, String> query = new LinkedMultiValueMap<>();
    for (Map.Entry<String, List<String>> entry : parameters.entrySet()) {
      String name = entry.getKey();
      String base = name.contains(":") ? name.substring(0, name.indexOf(':')) : name;
      if (FORBIDDEN_PARAMETERS.contains(base) || name.contains(".") || name.startsWith("_has")) {
        throw FhirProblem.badRequest("forbidden_parameter",
            "Parâmetro de busca não permitido pelo gateway: use buscas restritas a um paciente.");
      }
      if ("_count".equals(name)) {
        int count;
        try {
          count = Integer.parseInt(entry.getValue().get(0));
        } catch (NumberFormatException e) {
          throw FhirProblem.badRequest("invalid_count", "_count deve ser numérico.");
        }
        query.add("_count", Integer.toString(Math.max(1, Math.min(MAX_COUNT, count))));
        continue;
      }
      query.put(name, entry.getValue());
    }
    query.putIfAbsent("_count", List.of("20"));
    return query;
  }

  /** The single patient a compartment search is bound to; otherwise the search is refused. */
  static String boundPatient(String type, MultiValueMap<String, String> query) {
    List<String> candidates;
    if ("Patient".equals(type)) {
      candidates = query.getOrDefault("_id", List.of());
    } else {
      candidates = new java.util.ArrayList<>(query.getOrDefault("patient", List.of()));
      query.getOrDefault("subject", List.of()).stream().filter(value -> value.startsWith("Patient/")).forEach(candidates::add);
    }
    if (candidates.size() != 1 || candidates.get(0).contains(",")) {
      throw FhirProblem.badRequest("patient_required",
          "Informe exatamente um paciente na busca (patient, subject=Patient/... ou _id).");
    }
    String value = candidates.get(0);
    String id = value.startsWith("Patient/") ? value.substring("Patient/".length()) : value;
    return GatewayRequests.requireId(id);
  }

  private void requireReadable(String type) {
    if (!properties.access().readableTypes().contains(type)) {
      throw FhirProblem.forbidden("type_not_readable", "Este tipo de recurso não é exposto pelo gateway.");
    }
  }

  /** Origin is set by the gateway; callers cannot claim automated output or professional review. */
  static void stampOrigin(Resource resource, SmartAccess access) {
    List<Coding> tags = resource.getMeta().getTag();
    boolean forged = AnalysisScope.present(resource)
        || tags.stream().anyMatch(tag -> HealFhir.REVIEW_STATUS_SYSTEM.equals(tag.getSystem())
        || (HealFhir.RESULT_ORIGIN_SYSTEM.equals(tag.getSystem()) && HealFhir.ORIGIN_ML.equals(tag.getCode())));
    if (forged) {
      throw FhirProblem.unprocessable("origin_forged",
          "Resultados automatizados e revisões profissionais não são gravados pelo gateway.");
    }
    tags.removeIf(tag -> HealFhir.RESULT_ORIGIN_SYSTEM.equals(tag.getSystem()));
    resource.getMeta().addTag(HealFhir.RESULT_ORIGIN_SYSTEM,
        access.firstParty() ? HealFhir.ORIGIN_CLINICIAN : HealFhir.ORIGIN_EXTERNAL_EHR, null);
  }

  private static HttpHeaders etag(InternalFhirClient.Response response) {
    HttpHeaders headers = new HttpHeaders();
    String etag = response.headers().getETag();
    if (etag != null) {
      headers.setETag(etag);
    }
    return headers;
  }
}
