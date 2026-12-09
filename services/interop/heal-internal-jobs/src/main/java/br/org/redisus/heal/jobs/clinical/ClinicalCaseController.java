package br.org.redisus.heal.jobs.clinical;

import br.org.redisus.heal.clinical.ClinicalCaseExporter.CaseExport;
import br.org.redisus.heal.clinical.ClinicalFhir;
import br.org.redisus.heal.clinical.MappingException;
import br.org.redisus.heal.clinical.Payload;
import br.org.redisus.heal.fhir.core.CorrelationIds;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.ServiceRole;
import br.org.redisus.heal.fhir.core.ServiceTokenRegistry;
import br.org.redisus.heal.jobs.config.JobsProperties;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Internal wound case endpoints for the clinical core. They replace the Python export
 * ({@code GET /api/v1/lesions/<id>/fhir}) and publication services: the clinical core sends the
 * case timeline it already authorized for the user, and gets back the contract bundle.
 *
 * <p>Only callers holding a {@code clinical-core} service token are accepted. Errors carry a
 * stable reason code and a message without clinical values.
 */
@RestController
@ConditionalOnProperty(name = "heal.jobs.clinical.enabled", havingValue = "true")
public class ClinicalCaseController {

  private static final MediaType JSON = MediaType.APPLICATION_JSON;

  private final ClinicalCaseService service;
  private final ServiceTokenRegistry tokens;
  private final int maxRequestBytes;
  private final JsonMapper json = JsonMapper.builder().build();

  public ClinicalCaseController(ClinicalCaseService service, JobsProperties properties) {
    this.service = service;
    this.tokens = ServiceTokenRegistry.parse(properties.triggerTokens());
    this.maxRequestBytes = properties.clinical().maxRequestBytes();
  }

  /** Body: the lesion timeline ({@code lesion}, {@code patient}, {@code evaluations}, {@code care_plans}). */
  @PostMapping("/internal/clinical-cases/fhir-export")
  public ResponseEntity<String> export(
      @RequestHeader(value = "Authorization", required = false) String authorization,
      @RequestParam(value = "bundleType", defaultValue = "collection") String bundleType,
      @RequestParam(value = "evaluationId", required = false) String evaluationId,
      HttpServletRequest request) {
    if (!authorized(authorization)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    try {
      Payload timeline = Payload.of(read(request));
      CaseExport export = service.export(timeline, evaluationId, bundleType(bundleType));
      ObjectNode body = envelope(export);
      return ResponseEntity.ok().contentType(JSON).body(json.writeValueAsString(body));
    } catch (RequestException e) {
      return problem(e.status, e.reason, e.getMessage());
    } catch (MappingException e) {
      return problem(HttpStatus.UNPROCESSABLE_CONTENT, e.reasonCode(), e.getMessage());
    }
  }

  /**
   * Body: {@code {"contract_version": "...", "timeline": {...}, "evaluation_id": "...",
   * "authorization": {...}}} (contracts/heal_plus/clinical-case-fhir-publication.schema.json). Writes the
   * case to the clinical FHIR store in one transaction.
   */
  @PostMapping("/internal/clinical-cases/fhir-publication")
  public ResponseEntity<String> publish(
      @RequestHeader(value = "Authorization", required = false) String authorization,
      @RequestHeader(value = HealFhir.CORRELATION_HEADER, required = false) String correlation,
      HttpServletRequest request) {
    if (!authorized(authorization)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    String correlationId = CorrelationIds.acceptOrGenerate(correlation);
    try {
      Payload body = Payload.of(read(request));
      // Publication writes to the source of truth, so the caller must state which contract it targets.
      if (!ClinicalFhir.CONTRACT_VERSION.equals(body.text("contract_version"))) {
        throw new RequestException(HttpStatus.UNPROCESSABLE_CONTENT, "contract_version_mismatch",
            "Informe contract_version " + ClinicalFhir.CONTRACT_VERSION + ".");
      }
      ClinicalCaseService.Publication publication = service.publish(
          body.child("timeline"), body.text("evaluation_id"),
          PublicationAuthorization.from(body.child("authorization")), correlationId);
      ObjectNode response = envelope(publication.export());
      response.remove("bundle");
      response.put("status", publication.status().name().toLowerCase(Locale.ROOT));
      response.put("publication_id", publication.publicationId().toString());
      response.put("bundle_hash", publication.bundleHash());
      response.put("store_status", publication.storeStatus());
      if (publication.responseBundle() != null) {
        response.set("response", json.readTree(publication.responseBundle()));
      }
      HttpStatus status = switch (publication.status()) {
        case PUBLISHED -> HttpStatus.OK;
        case REJECTED -> HttpStatus.UNPROCESSABLE_CONTENT;
        case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
      };
      return ResponseEntity.status(status).header(HealFhir.CORRELATION_HEADER, correlationId)
          .contentType(JSON).body(json.writeValueAsString(response));
    } catch (RequestException e) {
      return problem(e.status, e.reason, e.getMessage());
    } catch (MappingException e) {
      return problem(HttpStatus.UNPROCESSABLE_CONTENT, e.reasonCode(), e.getMessage());
    }
  }

  private ObjectNode envelope(CaseExport export) {
    ObjectNode body = json.createObjectNode();
    body.put("contract_version", ClinicalFhir.CONTRACT_VERSION);
    body.put("case_id", export.caseId());
    body.put("patient_id", export.patientId());
    body.put("evaluation_id", export.evaluationId());
    body.put("care_plan_id", export.carePlanId());
    body.put("bundle_type", export.bundleType().toCode());
    body.put("resource_count", export.resourceCount());
    body.set("bundle", json.readTree(service.encode(export.bundle())));
    return body;
  }

  private Map<?, ?> read(HttpServletRequest request) {
    long declared = request.getContentLengthLong();
    if (declared > maxRequestBytes) {
      throw new RequestException(HttpStatus.CONTENT_TOO_LARGE, "request_too_large", "O caso excede o tamanho permitido.");
    }
    try (InputStream stream = request.getInputStream()) {
      byte[] bytes = stream.readNBytes(maxRequestBytes + 1);
      if (bytes.length > maxRequestBytes) {
        throw new RequestException(HttpStatus.CONTENT_TOO_LARGE, "request_too_large", "O caso excede o tamanho permitido.");
      }
      Object parsed = json.readValue(bytes, Object.class);
      if (!(parsed instanceof Map<?, ?> map)) {
        throw new RequestException(HttpStatus.BAD_REQUEST, "invalid_json", "Envie um objeto JSON.");
      }
      return map;
    } catch (JacksonException e) {
      throw new RequestException(HttpStatus.BAD_REQUEST, "invalid_json", "JSON inválido.");
    } catch (IOException e) {
      throw new RequestException(HttpStatus.BAD_REQUEST, "unreadable_body", "Não foi possível ler a requisição.");
    }
  }

  private static Bundle.BundleType bundleType(String value) {
    return switch (value.trim().toLowerCase(Locale.ROOT)) {
      case "collection" -> Bundle.BundleType.COLLECTION;
      case "transaction" -> Bundle.BundleType.TRANSACTION;
      default -> throw new RequestException(
          HttpStatus.BAD_REQUEST, "unsupported_bundle_type", "Use bundleType collection ou transaction.");
    };
  }

  private ResponseEntity<String> problem(HttpStatus status, String reason, String message) {
    ObjectNode body = json.createObjectNode();
    body.put("error", reason);
    body.put("detail", message);
    return ResponseEntity.status(status).contentType(JSON).body(json.writeValueAsString(body));
  }

  private boolean authorized(String authorization) {
    return ServiceTokenRegistry.bearerToken(authorization)
        .flatMap(tokens::authenticate)
        .filter(role -> role == ServiceRole.CLINICAL_CORE)
        .isPresent();
  }

  private static final class RequestException extends RuntimeException {
    private final HttpStatus status;
    private final String reason;

    RequestException(HttpStatus status, String reason, String message) {
      super(message);
      this.status = status;
      this.reason = reason;
    }
  }
}
