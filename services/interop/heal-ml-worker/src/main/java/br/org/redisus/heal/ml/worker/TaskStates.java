package br.org.redisus.heal.ml.worker;

import br.org.redisus.heal.fhir.core.HealFhir;
import java.util.Date;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Task;

/** Task state transitions of the worker, with the attempt counter kept in businessStatus. */
final class TaskStates {

  static final String ATTEMPT_SYSTEM = HealFhir.CANONICAL_BASE + "/CodeSystem/heal-task-attempt";

  private TaskStates() {}

  static int attempt(Task task) {
    for (Coding coding : task.getBusinessStatus().getCoding()) {
      String code = coding.getCode();
      if (ATTEMPT_SYSTEM.equals(coding.getSystem()) && code != null && code.matches("\\d{1,4}")) {
        return Integer.parseInt(code);
      }
    }
    return 0;
  }

  static Task withStatus(Task task, Task.TaskStatus status, String reason, Integer attempt) {
    Task updated = task.copy();
    updated.setStatus(status);
    updated.setLastModified(new Date());
    if (attempt != null) {
      updated.setBusinessStatus(new CodeableConcept(new Coding(ATTEMPT_SYSTEM, attempt.toString(), null)));
    }
    updated.setStatusReason(reason == null ? null : new CodeableConcept().setText(reason));
    return updated;
  }
}
