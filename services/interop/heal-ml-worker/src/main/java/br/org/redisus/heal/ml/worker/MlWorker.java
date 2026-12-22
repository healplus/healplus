package br.org.redisus.heal.ml.worker;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.ml.analysis.WoundAnalyzer;
import br.org.redisus.heal.ml.quality.QualityAssessment;
import br.org.redisus.heal.ml.store.FhirStore;
import br.org.redisus.heal.ml.store.FhirStore.Versioned;
import br.org.redisus.heal.ml.store.StoreException;
import br.org.redisus.heal.platform.storage.IntegrityException;
import br.org.redisus.heal.platform.storage.ObjectNotFoundException;
import br.org.redisus.heal.platform.storage.ObjectRef;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import br.org.redisus.heal.platform.storage.StoredObject;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ML worker for the clinical FHIR store (I-02/I-03), ported from
 * {@code src/analysis_intake/fhir_store_worker.py}.
 *
 * <p>It claims ready image analysis Tasks with a conditional update, reads the images from private
 * object storage, verifies their SHA-256, checks technical quality, runs the analyzer and writes
 * <strong>preliminary</strong> results only, together with the Task completion, in one
 * transaction. The FHIR server refuses any attempt by this role to finalize a result or to read
 * Patient data. Logs carry Task ids and reason codes only, never clinical content or exception text.
 */
public class MlWorker {

  private static final Logger LOG = LoggerFactory.getLogger("heal.ml_worker");
  private static final Pattern ID = Pattern.compile("^[A-Za-z0-9.-]{1,64}$");
  private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
  static final String MASK_PREFIX = "segmentation-masks";

  private final FhirStore store;
  private final ObjectStorage objects;
  private final WoundAnalyzer analyzer;
  private final QualityGate quality;
  private final int maxAttempts;
  private final Duration staleAfter;
  private final Clock clock;

  public MlWorker(
      FhirStore store,
      ObjectStorage objects,
      WoundAnalyzer analyzer,
      QualityGate quality,
      int maxAttempts,
      Duration staleAfter,
      Clock clock) {
    this.store = store;
    this.objects = objects;
    this.analyzer = analyzer;
    this.quality = quality;
    this.maxAttempts = maxAttempts;
    this.staleAfter = staleAfter;
    this.clock = clock;
  }

  /** Tasks left in progress by a crashed worker go back to ready, or fail after the last attempt. */
  public int requeueStale() {
    int requeued = 0;
    for (Task found : store.searchAnalysisTasks(Task.TaskStatus.INPROGRESS, 20, clock.instant().minus(staleAfter))) {
      Versioned<Task> current = store.read(Task.class, found.getIdElement().getIdPart());
      Task task = current.resource();
      if (task.getStatus() != Task.TaskStatus.INPROGRESS) {
        continue;
      }
      if (TaskStates.attempt(task) >= maxAttempts) {
        store.update(TaskStates.withStatus(task, Task.TaskStatus.FAILED, "max_attempts_exceeded", null), current.etag());
      } else if (store.update(TaskStates.withStatus(task, Task.TaskStatus.READY, null, null), current.etag())) {
        requeued++;
      }
    }
    return requeued;
  }

  /** Processes at most one Task; {@code false} when there was nothing to do. */
  public boolean runOnce() {
    List<Task> ready = store.searchAnalysisTasks(Task.TaskStatus.READY, 1, null);
    if (ready.isEmpty()) {
      return false;
    }
    String taskId = ready.getFirst().getIdElement().getIdPart();
    Versioned<Task> current = store.read(Task.class, taskId);
    Task task = current.resource();
    if (task.getStatus() != Task.TaskStatus.READY) {
      return true;
    }
    Task claimed = TaskStates.withStatus(task, Task.TaskStatus.INPROGRESS, null, TaskStates.attempt(task) + 1);
    if (!store.update(claimed, current.etag())) {
      return true; // Another worker claimed it first.
    }
    current = store.read(Task.class, taskId);
    task = current.resource();
    List<StoredObject> written = new ArrayList<>();
    try {
      List<SourceImage> images = images(task);
      for (SourceImage image : images) {
        if (quality.assess(image) == QualityAssessment.Status.REJECTED) {
          throw TaskFailure.rejected("image_quality_rejected");
        }
      }
      List<ResultBundleBuilder.ImageResult> results = new ArrayList<>();
      for (SourceImage image : images) {
        WoundAnalyzer.Result analysis = analyzer.analyze(image);
        StoredObject mask = null;
        if (analysis.maskPng() != null) {
          mask = objects.put(MASK_PREFIX, analysis.maskPng(), "image/png");
          written.add(mask);
        }
        results.add(new ResultBundleBuilder.ImageResult(image, analysis, mask));
      }
      store.transaction(ResultBundleBuilder.build(task, current.etag(), results, analyzer.modelVersion(), store.base()));
      LOG.info("Task {} completed with preliminary results", taskId);
    } catch (TaskFailure failure) {
      cleanup(written);
      finish(taskId, failure.rejected() ? Task.TaskStatus.REJECTED : Task.TaskStatus.FAILED, failure.reason());
    } catch (StoreException error) {
      cleanup(written);
      // Left in progress: requeueStale retries it once the lease expires.
      LOG.warn("Task {} not completed: FHIR store HTTP {}", taskId, error.status());
    } catch (RuntimeException analyzerError) {
      // Never log analyzer exceptions: their messages may embed clinical data.
      cleanup(written);
      finish(taskId, Task.TaskStatus.FAILED, "analysis_error");
    }
    return true;
  }

  private List<SourceImage> images(Task task) {
    List<SourceImage> images = new ArrayList<>();
    for (Task.ParameterComponent input : task.getInput()) {
      if (!isWoundImage(input)) {
        continue;
      }
      String mediaId = mediaId(input);
      Media media = store.read(Media.class, mediaId).resource();
      if (!AnalysisScope.sameScope(task, media)
          || !task.getFor().hasReference()
          || !task.getFor().getReference().equals(media.getSubject().getReference())) {
        throw TaskFailure.failed("image_scope_mismatch");
      }
      Extension digestExtension = media.getExtensionByUrl(HealFhir.SHA256_EXTENSION);
      String digest = digestExtension == null ? null : digestExtension.getValue().primitiveValue();
      if (digest == null || !SHA256.matcher(digest).matches()) {
        throw TaskFailure.failed("image_digest_missing");
      }
      ObjectRef ref;
      try {
        ref = ObjectRef.parse(media.getContent().getUrl());
      } catch (IllegalArgumentException | NullPointerException e) {
        throw TaskFailure.failed("invalid_image_location");
      }
      byte[] payload;
      try {
        payload = objects.getVerified(ref, digest);
      } catch (IntegrityException e) {
        throw TaskFailure.failed("image_integrity_failed");
      } catch (ObjectNotFoundException e) {
        throw TaskFailure.failed("image_missing");
      }
      DateTimeType created = media.hasCreatedDateTimeType()
          ? media.getCreatedDateTimeType()
          : new DateTimeType(java.util.Date.from(clock.instant()));
      images.add(new SourceImage(mediaId, payload, media.getContent().getContentType(), digest, created));
    }
    if (images.isEmpty()) {
      throw TaskFailure.failed("no_images");
    }
    return images;
  }

  private static boolean isWoundImage(Task.ParameterComponent input) {
    for (Coding coding : input.getType().getCoding()) {
      if (HealFhir.TASK_CODE_SYSTEM.equals(coding.getSystem())
          && HealFhir.TASK_INPUT_WOUND_IMAGE.equals(coding.getCode())) {
        return true;
      }
    }
    return false;
  }

  private static String mediaId(Task.ParameterComponent input) {
    if (!(input.getValue() instanceof org.hl7.fhir.r4.model.Reference reference)) {
      throw TaskFailure.failed("invalid_reference");
    }
    String value = reference.getReference();
    if (value == null || !value.startsWith("Media/") || !ID.matcher(value.substring(6)).matches()) {
      throw TaskFailure.failed("invalid_reference");
    }
    return value.substring(6);
  }

  private void finish(String taskId, Task.TaskStatus status, String reason) {
    try {
      Versioned<Task> current = store.read(Task.class, taskId);
      store.update(TaskStates.withStatus(current.resource(), status, reason, null), current.etag());
      LOG.info("Task {} {} ({})", taskId, status.toCode(), reason);
    } catch (StoreException error) {
      LOG.warn("Task {} status not updated: FHIR store HTTP {}", taskId, error.status());
    }
  }

  private void cleanup(List<StoredObject> written) {
    for (StoredObject object : written) {
      try {
        objects.delete(object.ref());
      } catch (RuntimeException e) {
        // Orphan masks are unreachable without a Media; storage lifecycle rules remove them.
        LOG.warn("Orphan mask object left for cleanup");
      }
    }
  }
}
