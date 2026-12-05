package br.org.redisus.heal.gateway.media;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.gateway.audit.RequestAudit;
import br.org.redisus.heal.gateway.fhir.AccessPolicy;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.GatewayRequests;
import br.org.redisus.heal.gateway.fhir.InternalFhirClient;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartScope.Context;
import br.org.redisus.heal.gateway.security.SmartScope.Interaction;
import br.org.redisus.heal.gateway.web.CorrelationIdFilter;
import br.org.redisus.heal.platform.storage.ObjectRef;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.StringType;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /fhir/Media/{id}/$content}: serves image or mask bytes after the same checks as a
 * Media read, verifying the SHA-256 custody hash on every access.
 */
@RestController
public class MediaContentController {

  private static final Set<String> SERVABLE = Set.of("image/jpeg", "image/png");

  private final GatewayRequests requests;
  private final AccessPolicy policy;
  private final InternalFhirClient store;
  private final ObjectStorage storage;
  private final AuditTrail audit;

  public MediaContentController(
      GatewayRequests requests, AccessPolicy policy, InternalFhirClient store, ObjectStorage storage, AuditTrail audit) {
    this.requests = requests;
    this.policy = policy;
    this.store = store;
    this.storage = storage;
    this.audit = audit;
  }

  @GetMapping("/fhir/Media/{id}/$content")
  public ResponseEntity<byte[]> content(@PathVariable String id, HttpServletRequest http) {
    String correlationId = CorrelationIdFilter.current(http);
    RequestAudit trail = RequestAudit.begin(http, correlationId, "media_content_read");
    GatewayRequests.requireId(id);
    trail.target("Media", id);
    SmartAccess access = requests.access();
    trail.access(access);
    Context context = policy.requireScope(access, "Media", Interaction.READ);
    InternalFhirClient.Response response = store.get("Media/" + id, null, correlationId);
    if (response.status() == 404 || response.status() == 410) {
      throw FhirProblem.notFound();
    }
    if (!response.ok()) {
      throw FhirProblem.upstream();
    }
    IBaseResource resource = requests.parseStoreResponse(response.body());
    if (!(resource instanceof Media media)) {
      throw FhirProblem.upstream();
    }
    policy.authorizeResult(access, context, media, Interaction.READ, correlationId, new AccessPolicy.Decisions());
    trail.patient(media.getSubject().getReferenceElement().getIdPart());

    String url = media.getContent().getUrl();
    String contentType = media.getContent().getContentType();
    if (!ObjectRef.isUrn(url) || !SERVABLE.contains(contentType)) {
      throw FhirProblem.notFound();
    }
    String sha256 =
        media.getExtensionByUrl(HealFhir.SHA256_EXTENSION) != null
                && media.getExtensionByUrl(HealFhir.SHA256_EXTENSION).getValue() instanceof StringType value
            ? value.getValue()
            : null;
    byte[] bytes = storage.getVerified(ObjectRef.parse(url), sha256);
    trail.finish(audit, "succeeded", 200);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(contentType))
        .cacheControl(CacheControl.noStore())
        .header("Content-Disposition", ContentDisposition.inline().filename("media-" + id).build().toString())
        .header("X-Content-Type-Options", "nosniff")
        .body(bytes);
  }
}
