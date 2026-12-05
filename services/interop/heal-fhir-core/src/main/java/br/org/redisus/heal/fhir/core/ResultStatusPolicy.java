package br.org.redisus.heal.fhir.core;

import java.util.List;
import java.util.Set;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;

/**
 * Enforces that automated output stays preliminary until a professional reviews it (I-02/I-03),
 * and that only the clinical core can finalize it (I-01).
 *
 * <p>Applies to Observation, DiagnosticReport and Condition. Other resource types pass through.
 */
public final class ResultStatusPolicy {

  private static final Set<String> DRAFT =
      Set.of("registered", "partial", "preliminary", "unconfirmed", "provisional", "differential");
  private static final Set<String> FINAL = Set.of("final", "amended", "corrected", "appended", "confirmed");
  private static final Set<String> REJECTED = Set.of("entered-in-error", "cancelled", "refuted");

  private ResultStatusPolicy() {}

  public static boolean isGoverned(Resource resource) {
    return resource instanceof Observation
        || resource instanceof DiagnosticReport
        || resource instanceof Condition;
  }

  /**
   * Checks a create ({@code previous == null}) or update.
   *
   * @throws PolicyViolationException when the write is not allowed for the caller role
   */
  public static void check(ServiceRole role, Resource previous, Resource next) {
    if (next == null || !isGoverned(next)) {
      return;
    }
    if (role == null) {
      throw new PolicyViolationException("unauthenticated", "Origem da gravação não identificada.");
    }
    boolean previousMl = previous != null && isMlOrigin(previous);
    boolean nextMl = isMlOrigin(next);
    if (previousMl && !nextMl) {
      throw new PolicyViolationException(
          "origin_removed", "A origem automatizada de um resultado não pode ser removida.");
    }
    switch (role) {
      case ML_PLATFORM -> checkMlPlatform(previous, next, nextMl);
      case GATEWAY -> {
        if (nextMl || previousMl) {
          throw new PolicyViolationException(
              "external_ml_write", "Sistemas externos não gravam nem alteram resultados automatizados.");
        }
      }
      case CLINICAL_CORE -> {
        if (nextMl) {
          checkClinicalReview(next);
        }
      }
      case DATA_EXPORT ->
          throw new PolicyViolationException("read_only_role", "O papel de exportação não grava recursos.");
    }
  }

  private static void checkMlPlatform(Resource previous, Resource next, boolean nextMl) {
    if (!nextMl) {
      throw new PolicyViolationException(
          "ml_origin_missing", "Resultados da plataforma de ML devem declarar origem automatizada.");
    }
    if (!DRAFT.contains(status(next))) {
      throw new PolicyViolationException(
          "ml_not_preliminary", "A plataforma de ML grava somente resultados preliminares.");
    }
    String review = reviewStatus(next);
    if (review != null && !HealFhir.REVIEW_PENDING.equals(review)) {
      throw new PolicyViolationException(
          "ml_review_forged", "A plataforma de ML não pode registrar revisão profissional.");
    }
    if (previous != null) {
      String previousStatus = status(previous);
      if (FINAL.contains(previousStatus) || REJECTED.contains(previousStatus)) {
        throw new PolicyViolationException(
            "ml_overwrites_review", "Um resultado já revisado não pode ser reescrito pela plataforma de ML.");
      }
    }
  }

  private static void checkClinicalReview(Resource next) {
    String status = status(next);
    if (DRAFT.contains(status)) {
      return;
    }
    String review = reviewStatus(next);
    boolean finalStatus = FINAL.contains(status);
    boolean rejected = REJECTED.contains(status);
    if (!finalStatus && !rejected) {
      throw new PolicyViolationException("unsupported_status", "Status do resultado não suportado.");
    }
    if (finalStatus
        && !(HealFhir.REVIEW_APPROVED.equals(review) || HealFhir.REVIEW_CORRECTED.equals(review))) {
      throw new PolicyViolationException(
          "review_missing", "Finalizar um resultado automatizado exige revisão profissional aprovada.");
    }
    if (rejected && !HealFhir.REVIEW_REJECTED.equals(review)) {
      throw new PolicyViolationException(
          "review_missing", "Rejeitar um resultado automatizado exige registro da revisão.");
    }
    if (!hasProfessionalReviewer(next)) {
      throw new PolicyViolationException(
          "reviewer_missing", "A revisão deve identificar o profissional responsável.");
    }
  }

  public static boolean isMlOrigin(Resource resource) {
    return hasTag(resource, HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML);
  }

  static String reviewStatus(Resource resource) {
    String found = null;
    for (Coding tag : resource.getMeta().getTag()) {
      if (HealFhir.REVIEW_STATUS_SYSTEM.equals(tag.getSystem())) {
        if (found != null) {
          throw new PolicyViolationException("review_ambiguous", "Status de revisão duplicado.");
        }
        found = tag.getCode();
      }
    }
    return found;
  }

  static String status(Resource resource) {
    if (resource instanceof Observation observation) {
      return observation.hasStatus() ? observation.getStatus().toCode() : "";
    }
    if (resource instanceof DiagnosticReport report) {
      return report.hasStatus() ? report.getStatus().toCode() : "";
    }
    if (resource instanceof Condition condition) {
      return condition.hasVerificationStatus()
          ? condition.getVerificationStatus().getCodingFirstRep().getCode()
          : "";
    }
    return "";
  }

  private static boolean hasProfessionalReviewer(Resource resource) {
    List<Reference> candidates;
    if (resource instanceof DiagnosticReport report) {
      candidates = report.getResultsInterpreter();
    } else if (resource instanceof Observation observation) {
      candidates = observation.getPerformer();
    } else if (resource instanceof Condition condition) {
      candidates = List.of(condition.getAsserter(), condition.getRecorder());
    } else {
      return false;
    }
    return candidates.stream().anyMatch(ResultStatusPolicy::isProfessional);
  }

  private static boolean isProfessional(Reference reference) {
    String value = reference.getReference();
    return value != null
        && (value.startsWith("Practitioner/") || value.startsWith("PractitionerRole/"))
        && value.indexOf('/') < value.length() - 1;
  }

  private static boolean hasTag(Resource resource, String system, String code) {
    return resource.getMeta().getTag().stream()
        .anyMatch(tag -> system.equals(tag.getSystem()) && code.equals(tag.getCode()));
  }
}
