package br.org.redisus.heal.gateway.intake;

import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.Media;

/**
 * A validated submission: one patient, at most one encounter, 1 to N JPEG images. Media objects
 * keep only the metadata the store will receive; the bytes travel separately.
 */
public record IntakeBatch(String patientId, Optional<String> encounterId, List<IncomingImage> images) {

  public record IncomingImage(Media metadata, byte[] content) {}
}
