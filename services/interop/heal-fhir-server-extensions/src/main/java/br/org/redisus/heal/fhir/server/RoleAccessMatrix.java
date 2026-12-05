package br.org.redisus.heal.fhir.server;

import br.org.redisus.heal.fhir.core.ServiceRole;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import java.util.EnumSet;
import java.util.Set;

/**
 * What each internal caller may do on the clinical FHIR store. Everything not listed is denied.
 * External systems never appear here: they are represented by {@link ServiceRole#GATEWAY}.
 */
final class RoleAccessMatrix {

  private static final Set<RestOperationTypeEnum> READS =
      EnumSet.of(
          RestOperationTypeEnum.READ,
          RestOperationTypeEnum.VREAD,
          RestOperationTypeEnum.SEARCH_TYPE,
          RestOperationTypeEnum.METADATA,
          RestOperationTypeEnum.GET_PAGE);

  private static final Set<RestOperationTypeEnum> WRITES =
      EnumSet.of(RestOperationTypeEnum.CREATE, RestOperationTypeEnum.UPDATE, RestOperationTypeEnum.TRANSACTION);

  /** Types the ML platform needs: its task inputs and its own preliminary outputs. Never Patient. */
  private static final Set<String> ML_READ_TYPES =
      Set.of("Task", "Media", "Observation", "DiagnosticReport", "Provenance");

  private static final Set<String> ML_WRITE_TYPES =
      Set.of("Task", "Media", "Observation", "DiagnosticReport", "Provenance");

  private static final Set<String> EXPORT_OPERATIONS = Set.of("$export", "$export-poll-status");

  private RoleAccessMatrix() {}

  static boolean allowsOperation(ServiceRole role, RestOperationTypeEnum operation, String operationName) {
    if (operation == null) {
      return false;
    }
    return switch (role) {
      case GATEWAY -> READS.contains(operation)
          || WRITES.contains(operation)
          || operation == RestOperationTypeEnum.HISTORY_INSTANCE;
      case CLINICAL_CORE -> READS.contains(operation)
          || WRITES.contains(operation)
          || operation == RestOperationTypeEnum.PATCH
          || operation == RestOperationTypeEnum.SEARCH_SYSTEM
          || operation == RestOperationTypeEnum.HISTORY_INSTANCE
          || operation == RestOperationTypeEnum.HISTORY_TYPE
          || (isOperation(operation) && "$validate".equals(operationName));
      case ML_PLATFORM -> READS.contains(operation) || WRITES.contains(operation);
      case DATA_EXPORT -> operation == RestOperationTypeEnum.METADATA
          || operation == RestOperationTypeEnum.READ
          || (isOperation(operation) && EXPORT_OPERATIONS.contains(operationName));
    };
  }

  /** Resource types a role may read; {@code null} resource type means a system-level request. */
  static boolean allowsRead(ServiceRole role, String resourceType) {
    if (resourceType == null) {
      // Paging and server-level operations; types are re-checked when resources are shown.
      return true;
    }
    return switch (role) {
      case GATEWAY, CLINICAL_CORE -> true;
      case ML_PLATFORM -> ML_READ_TYPES.contains(resourceType);
      // Bulk export output files are served as Binary; nothing else is readable directly.
      case DATA_EXPORT -> "Binary".equals(resourceType) || "OperationOutcome".equals(resourceType);
    };
  }

  static boolean allowsWrite(ServiceRole role, String resourceType) {
    return switch (role) {
      case GATEWAY, CLINICAL_CORE -> true;
      case ML_PLATFORM -> ML_WRITE_TYPES.contains(resourceType);
      case DATA_EXPORT -> false;
    };
  }

  private static boolean isOperation(RestOperationTypeEnum operation) {
    return operation == RestOperationTypeEnum.EXTENDED_OPERATION_SERVER
        || operation == RestOperationTypeEnum.EXTENDED_OPERATION_TYPE
        || operation == RestOperationTypeEnum.EXTENDED_OPERATION_INSTANCE;
  }
}
