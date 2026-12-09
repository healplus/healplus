package br.org.redisus.heal.ml.worker;

import org.hl7.fhir.r4.model.DateTimeType;

/** An input image whose bytes already matched the custody SHA-256 recorded on its Media. */
public record SourceImage(String mediaId, byte[] content, String contentType, String sha256, DateTimeType created) {}
