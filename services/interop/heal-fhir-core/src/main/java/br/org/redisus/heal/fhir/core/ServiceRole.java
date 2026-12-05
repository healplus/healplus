package br.org.redisus.heal.fhir.core;

import java.util.Locale;
import java.util.Optional;

/**
 * Internal callers of the clinical FHIR store. External systems never get one of these roles: they
 * reach the store only through the gateway, which uses {@link #GATEWAY}.
 */
public enum ServiceRole {
  /** Interoperability gateway: the only path for external systems. */
  GATEWAY("gateway"),
  /** Clinical core: rules, professional review and finalization of results. */
  CLINICAL_CORE("clinical-core"),
  /** ML platform: reads analysis tasks and images, writes preliminary results only. */
  ML_PLATFORM("ml-platform"),
  /** Internal export job: the only caller allowed to run {@code $export}. */
  DATA_EXPORT("data-export");

  private final String id;

  ServiceRole(String id) {
    this.id = id;
  }

  public String id() {
    return id;
  }

  public static Optional<ServiceRole> fromId(String value) {
    if (value == null) {
      return Optional.empty();
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    for (ServiceRole role : values()) {
      if (role.id.equals(normalized)) {
        return Optional.of(role);
      }
    }
    return Optional.empty();
  }
}
