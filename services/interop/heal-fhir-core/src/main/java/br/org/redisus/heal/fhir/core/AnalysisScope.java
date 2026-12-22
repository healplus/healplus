package br.org.redisus.heal.fhir.core;

import java.util.List;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;

/** The requester and provider are gateway-assigned Organization ids, never patient identifiers. */
public final class AnalysisScope {

  public static final String SYSTEM = HealFhir.CANONICAL_BASE + "/CodeSystem/analysis-organizations";

  private AnalysisScope() {}

  public static String code(String requester, String owner) {
    // A colon is not valid in FHIR ids, so this pair is unambiguous.
    return requester + ":" + owner;
  }

  public static void tag(Resource resource, String requester, String owner) {
    resource.getMeta().addSecurity(new Coding(SYSTEM, code(requester, owner), null));
  }

  public static boolean present(Resource resource) {
    return resource.getMeta().getSecurity().stream().anyMatch(label -> SYSTEM.equals(label.getSystem()));
  }

  public static boolean matches(Resource resource, String requester, String owner) {
    List<Coding> labels = labels(resource);
    if (labels.size() != 1 || !code(requester, owner).equals(labels.getFirst().getCode())) {
      return false;
    }
    return !(resource instanceof Task task)
        || (("Organization/" + requester).equals(task.getRequester().getReference())
            && ("Organization/" + owner).equals(task.getOwner().getReference()));
  }

  /** A task cannot derive new data from a source belonging to another organization. */
  public static boolean sameScope(Task task, Resource source) {
    if (!present(task) && !present(source)) {
      return true;
    }
    String requester = task.getRequester().getReferenceElement().getIdPart();
    String owner = task.getOwner().getReferenceElement().getIdPart();
    return requester != null && owner != null
        && matches(task, requester, owner) && matches(source, requester, owner);
  }

  public static void propagate(Task task, Resource output) {
    for (Coding label : labels(task)) {
      output.getMeta().addSecurity(label.copy());
    }
  }

  private static List<Coding> labels(Resource resource) {
    return resource.getMeta().getSecurity().stream()
        .filter(label -> SYSTEM.equals(label.getSystem()))
        .toList();
  }
}
