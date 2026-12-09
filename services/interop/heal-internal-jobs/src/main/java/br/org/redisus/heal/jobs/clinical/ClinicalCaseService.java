package br.org.redisus.heal.jobs.clinical;

import br.org.redisus.heal.clinical.ClinicalCaseExporter;
import br.org.redisus.heal.clinical.ClinicalCaseExporter.CaseExport;
import br.org.redisus.heal.clinical.Payload;
import br.org.redisus.heal.jobs.export.AuditRecorder;
import br.org.redisus.heal.platform.audit.AuditEvent;
import ca.uhn.fhir.context.FhirContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;

/**
 * Export and publication of a wound case for the clinical core. Publication writes to the
 * clinical FHIR store as {@code clinical-core}; the store's ResultStatusPolicy decides whether
 * reviewed automated output may be final, and every attempt lands in the audit trail.
 */
public class ClinicalCaseService {

  public enum PublicationStatus { PUBLISHED, REJECTED, UNAVAILABLE }

  public record Publication(
      PublicationStatus status, UUID publicationId, String bundleHash, CaseExport export, int storeStatus,
      String responseBundle) {}

  private final ClinicalCaseExporter exporter;
  private final ClinicalStoreClient store;
  private final AuditRecorder audit;
  private final FhirContext fhir;

  public ClinicalCaseService(
      ClinicalCaseExporter exporter, ClinicalStoreClient store, AuditRecorder audit, FhirContext fhir) {
    this.exporter = exporter;
    this.store = store;
    this.audit = audit;
    this.fhir = fhir;
  }

  public CaseExport export(Payload timeline, String evaluationId, Bundle.BundleType type) {
    return exporter.export(timeline, evaluationId, type);
  }

  public String encode(Bundle bundle) {
    return fhir.newJsonParser().encodeResourceToString(bundle);
  }

  /** @throws br.org.redisus.heal.clinical.MappingException before anything is sent */
  public Publication publish(
      Payload timeline, String evaluationId, PublicationAuthorization authorization, String correlationId) {
    authorization.validate();
    CaseExport export = exporter.export(timeline, evaluationId, Bundle.BundleType.TRANSACTION);
    String body = encode(export.bundle());
    String hash = sha256(body);
    UUID publicationId = UUID.randomUUID();
    PublicationStatus status;
    int storeStatus;
    String response = null;
    try {
      ClinicalStoreClient.Response answer = store.transaction(body, correlationId);
      storeStatus = answer.status();
      status = storeStatus == 200 ? PublicationStatus.PUBLISHED
          : storeStatus >= 500 ? PublicationStatus.UNAVAILABLE : PublicationStatus.REJECTED;
      response = answer.body();
    } catch (IOException e) {
      storeStatus = 0;
      status = PublicationStatus.UNAVAILABLE;
    }
    record(authorization, export, publicationId, hash, storeStatus, status, correlationId);
    return new Publication(status, publicationId, hash, export, storeStatus, response);
  }

  private void record(
      PublicationAuthorization authorization, CaseExport export, UUID publicationId, String hash, int storeStatus,
      PublicationStatus status, String correlationId) {
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("publication_id", publicationId.toString());
    metadata.put("bundle_hash", hash);
    metadata.put("http_status", storeStatus);
    metadata.put("consent_scope", authorization.consentScope());
    metadata.put("status", status.name().toLowerCase(java.util.Locale.ROOT));
    metadata.put("review_required", true);
    audit.record(new AuditEvent(
        "human", authorization.actorId(), "clinical-core", "heal-internal-jobs", "fhir_publication",
        "Bundle", publicationId.toString(), export.patientId(), export.caseId(), correlationId,
        status == PublicationStatus.PUBLISHED ? "succeeded" : "failed", metadata));
  }

  private static String sha256(String value) {
    try {
      return HexFormat.of().formatHex(
          MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
