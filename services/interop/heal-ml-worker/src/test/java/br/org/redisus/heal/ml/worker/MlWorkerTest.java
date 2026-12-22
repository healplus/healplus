package br.org.redisus.heal.ml.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.fhir.core.AnalysisScope;
import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.fhir.core.ResultStatusPolicy;
import br.org.redisus.heal.fhir.core.ServiceRole;
import br.org.redisus.heal.ml.analysis.WoundAnalyzer;
import br.org.redisus.heal.ml.quality.QualityAssessment;
import br.org.redisus.heal.ml.store.FhirStore;
import br.org.redisus.heal.ml.store.StoreException;
import br.org.redisus.heal.platform.storage.InMemoryObjectStorage;
import br.org.redisus.heal.platform.storage.ObjectRef;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Port of {@code tests/test_fhir_store_worker.py} against in-memory fakes; synthetic data only. */
@ExtendWith(OutputCaptureExtension.class)
class MlWorkerTest {

  private static final byte[] IMAGE = "ÿØÿàfake-jpeg-bytes".getBytes(StandardCharsets.ISO_8859_1);
  private static final byte[] MASK = "\u0089PNG\r\n\u001a\nfake-png".getBytes(StandardCharsets.ISO_8859_1);
  private static final String BUCKET = "heal-clinical-images";
  private static final ObjectRef IMAGE_REF = new ObjectRef(BUCKET, "wound-images/0b0f5a8e-3f1c-4a52-9d1a-2f6b0b2f1c11");
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-01T15:00:00Z"), ZoneOffset.UTC);

  private FakeStore store;
  private InMemoryObjectStorage objects;

  @BeforeEach
  void setUp() {
    store = new FakeStore();
    objects = new InMemoryObjectStorage(BUCKET);
    objects.putAt(IMAGE_REF, IMAGE, "image/jpeg");
    Task task = new Task();
    task.setId("t1");
    task.setStatus(Task.TaskStatus.READY);
    task.setIntent(Task.TaskIntent.ORDER);
    task.setCode(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_CODE_IMAGE_ANALYSIS, null)));
    task.setFor(new Reference("Patient/p1"));
    task.setEncounter(new Reference("Encounter/e1"));
    task.addInput()
        .setType(new CodeableConcept(new Coding(HealFhir.TASK_CODE_SYSTEM, HealFhir.TASK_INPUT_WOUND_IMAGE, null)))
        .setValue(new Reference("Media/m1"));
    store.add(task);
    Media media = new Media();
    media.setId("m1");
    media.setStatus(Media.MediaStatus.COMPLETED);
    media.addExtension(HealFhir.SHA256_EXTENSION, new StringType(ObjectStorage.sha256Hex(IMAGE)));
    media.setSubject(new Reference("Patient/p1"));
    media.setCreated(new DateTimeType("2026-03-01T10:00:00-03:00"));
    media.getContent().setContentType("image/jpeg").setUrl(IMAGE_REF.toUrn());
    store.add(media);
  }

  @Test
  void completesTaskWithPreliminaryMlResultsInOneTransaction() {
    assertThat(worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce()).isTrue();

    Bundle bundle = store.transactions.getFirst();
    assertThat(bundle.getType()).isEqualTo(Bundle.BundleType.TRANSACTION);
    DiagnosticReport report = only(bundle, DiagnosticReport.class);
    Observation observation = only(bundle, Observation.class);
    assertThat(report.getStatus()).isEqualTo(DiagnosticReport.DiagnosticReportStatus.PRELIMINARY);
    assertThat(observation.getStatus()).isEqualTo(Observation.ObservationStatus.PRELIMINARY);
    for (Resource resource : List.<Resource>of(report, observation)) {
      assertThat(resource.getMeta().getTag(HealFhir.RESULT_ORIGIN_SYSTEM, HealFhir.ORIGIN_ML)).isNotNull();
      assertThat(resource.getMeta().getTag(HealFhir.REVIEW_STATUS_SYSTEM, HealFhir.REVIEW_PENDING)).isNotNull();
    }
    assertThat(report.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(observation.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(report.getConclusion()).contains("revisão por profissional");
    assertThat(observation.getDerivedFromFirstRep().getReference()).isEqualTo("Media/m1");
    assertThat(observation.getComponent().subList(0, 2))
        .extracting(c -> c.getValueQuantity().getValue().doubleValue())
        .containsExactly(62.5, 37.5);

    Media mask = only(bundle, Media.class);
    ObjectRef maskRef = ObjectRef.parse(mask.getContent().getUrl());
    assertThat(objects.getVerified(maskRef, ObjectStorage.sha256Hex(MASK))).isEqualTo(MASK);
    assertThat(mask.getExtensionByUrl(HealFhir.SHA256_EXTENSION).getValue().primitiveValue())
        .isEqualTo(ObjectStorage.sha256Hex(MASK));
    assertThat(mask.getPartOfFirstRep().getReference()).isEqualTo("Media/m1");
    assertThat(mask.getContent().hasData()).isFalse();

    Provenance provenance = only(bundle, Provenance.class);
    assertThat(provenance.getAgentFirstRep().getWho().getIdentifier().getValue()).isEqualTo("test-model-1");
    assertThat(provenance.getTarget()).hasSize(3);

    Task task = store.task();
    assertThat(task.getStatus()).isEqualTo(Task.TaskStatus.COMPLETED);
    assertThat(task.getOutput())
        .extracting(o -> o.getType().getCodingFirstRep().getCode())
        .containsExactlyInAnyOrder(HealFhir.TASK_OUTPUT_REPORT, HealFhir.TASK_OUTPUT_MASK);
    assertThat(store.readTypes).doesNotContain("Patient");
  }

  @Test
  void carriesOrganizationScopeIntoEveryDerivedResource() {
    scopeTask();
    store.mutateMedia(media -> AnalysisScope.tag(media, "takere-a", "heal"));

    worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce();

    assertThat(store.transactions.getFirst().getEntry()).hasSize(5).allSatisfy(entry -> {
      assertThat(AnalysisScope.matches(entry.getResource(), "takere-a", "heal")).isTrue();
      assertThat(AnalysisScope.matches(entry.getResource(), "takere-b", "heal")).isFalse();
    });
  }

  @Test
  void mediaFromAnotherOrganizationCannotBeUsedToProduceResults() {
    scopeTask();
    store.mutateMedia(media -> AnalysisScope.tag(media, "takere-b", "heal"));

    worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce();

    assertThat(store.transactions).isEmpty();
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.FAILED);
    assertThat(store.task().getStatusReason().getText()).isEqualTo("image_scope_mismatch");
  }

  private void scopeTask() {
    store.mutateTask(task -> {
      task.setRequester(new Reference("Organization/takere-a"));
      task.setOwner(new Reference("Organization/heal"));
      AnalysisScope.tag(task, "takere-a", "heal");
      return task;
    });
  }

  @Test
  void resultBundlePassesTheServerResultStatusPolicyForTheMlRole() {
    worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce();

    for (Bundle.BundleEntryComponent entry : store.transactions.getFirst().getEntry()) {
      assertThatCode(() -> ResultStatusPolicy.check(ServiceRole.ML_PLATFORM, null, entry.getResource()))
          .as(entry.getResource().fhirType())
          .doesNotThrowAnyException();
    }
  }

  @Test
  void integrityMismatchFailsTaskWithoutWritingResults() {
    objects.overwriteForTest(IMAGE_REF, "tampered".getBytes(StandardCharsets.US_ASCII));

    worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce();

    assertThat(store.transactions).isEmpty();
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.FAILED);
    assertThat(store.task().getStatusReason().getText()).isEqualTo("image_integrity_failed");
  }

  @Test
  void qualityRejectionRejectsTaskBeforeAnalysis() {
    List<SourceImage> analysed = new ArrayList<>();

    worker(image -> {
      analysed.add(image);
      return analysis();
    }, image -> QualityAssessment.Status.REJECTED).runOnce();

    assertThat(analysed).isEmpty();
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.REJECTED);
    assertThat(store.task().getStatusReason().getText()).isEqualTo("image_quality_rejected");
  }

  @Test
  void percentagesAreRoundedLikePython() {
    // round(2.675, 2) == 2.67 and round(0.125, 2) == 0.12 in Python: exact binary value, half-even.
    worker(image -> new WoundAnalyzer.Result(
        List.of(new WoundAnalyzer.TissueShare("Granulação", 2.675), new WoundAnalyzer.TissueShare("Esfacelo", 0.125)),
        1000, null), image -> QualityAssessment.Status.ACCEPTED).runOnce();

    Observation observation = only(store.transactions.getFirst(), Observation.class);
    assertThat(observation.getComponent().subList(0, 2))
        .extracting(c -> c.getValueQuantity().getValue().toPlainString())
        .containsExactly("2.67", "0.12");
  }

  @Test
  void analyzerRejectionEndsTheTaskWithoutWritingResults() {
    worker(image -> {
      throw TaskFailure.rejected("not_a_wound_image");
    }, image -> QualityAssessment.Status.ACCEPTED).runOnce();

    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.REJECTED);
    assertThat(store.task().getStatusReason().getText()).isEqualTo("not_a_wound_image");
    assertThat(store.transactions).isEmpty();
    assertThat(objects.size()).isEqualTo(1); // Only the source image.
  }

  @Test
  void unreadableImageIsRejectedByTheRealGateWithAStableCode() {
    worker(image -> analysis(), QualityGate.heuristic()).runOnce();

    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.REJECTED);
    assertThat(store.task().getStatusReason().getText()).isEqualTo("image_unreadable");
  }

  @Test
  void lostClaimLeavesTaskToTheOtherWorker() {
    store.conflictNextUpdate = true;

    assertThat(worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce()).isTrue();

    assertThat(store.transactions).isEmpty();
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.READY);
  }

  @Test
  void storeFailureRemovesMasksAndKeepsTaskInProgress() {
    store.failTransaction = true;

    worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce();

    assertThat(objects.size()).isEqualTo(1); // Only the source image remains.
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.INPROGRESS);
  }

  @Test
  void analyzerExceptionTextIsNeverStoredOrLogged(CapturedOutput output) {
    worker(image -> {
      throw new IllegalStateException("Paciente Maria Silva");
    }, image -> QualityAssessment.Status.ACCEPTED).runOnce();

    assertThat(store.task().getStatusReason().getText()).isEqualTo("analysis_error");
    String stored = FhirContext.forR4Cached().newJsonParser().encodeResourceToString(store.task());
    assertThat(stored).doesNotContain("Maria");
    assertThat(output.getAll()).doesNotContain("Maria");
  }

  @Test
  void staleTasksAreRequeuedThenFailedAfterMaxAttempts() {
    store.mutateTask(task -> TaskStates.withStatus(task, Task.TaskStatus.INPROGRESS, null, 1));
    MlWorker worker = worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED);

    assertThat(worker.requeueStale()).isEqualTo(1);
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.READY);

    store.mutateTask(task -> TaskStates.withStatus(task, Task.TaskStatus.INPROGRESS, null, 3));
    assertThat(worker.requeueStale()).isZero();
    assertThat(store.task().getStatus()).isEqualTo(Task.TaskStatus.FAILED);
    assertThat(store.task().getStatusReason().getText()).isEqualTo("max_attempts_exceeded");
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "https://evil.example/a.jpg",
      "urn:heal:object:heal-clinical-images:../../etc/passwd",
      "urn:heal:object:Bucket:wound-images/0b0f5a8e-3f1c-4a52-9d1a-2f6b0b2f1c11"})
  void rejectsImageLocationsOutsideTheContract(String urn) {
    assertThatThrownBy(() -> ObjectRef.parse(urn)).isInstanceOf(IllegalArgumentException.class);

    store.mutateMedia(media -> media.getContent().setUrl(urn));
    worker(image -> analysis(), image -> QualityAssessment.Status.ACCEPTED).runOnce();
    assertThat(store.task().getStatusReason().getText()).isEqualTo("invalid_image_location");
  }

  private MlWorker worker(Function<SourceImage, WoundAnalyzer.Result> analyze, QualityGate quality) {
    WoundAnalyzer analyzer = new WoundAnalyzer() {
      @Override
      public WoundAnalyzer.Result analyze(SourceImage image) {
        return analyze.apply(image);
      }

      @Override
      public String modelVersion() {
        return "test-model-1";
      }
    };
    return new MlWorker(store, objects, analyzer, quality, 3, Duration.ofMinutes(15), CLOCK);
  }

  private static WoundAnalyzer.Result analysis() {
    return new WoundAnalyzer.Result(
        List.of(new WoundAnalyzer.TissueShare("Granulação", 62.5), new WoundAnalyzer.TissueShare("Esfacelo", 37.5)),
        1234,
        MASK);
  }

  private static <T extends Resource> T only(Bundle bundle, Class<T> type) {
    List<T> found = bundle.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(type::isInstance)
        .map(type::cast)
        .toList();
    assertThat(found).hasSize(1);
    return found.getFirst();
  }

  /** In-memory store with ETag versioning; mirrors FakeStore in the Python tests. */
  static final class FakeStore implements FhirStore {
    final Map<String, Resource> resources = new HashMap<>();
    final Map<String, Integer> versions = new HashMap<>();
    final List<Bundle> transactions = new ArrayList<>();
    final List<String> readTypes = new ArrayList<>();
    boolean failTransaction;
    boolean conflictNextUpdate;

    void add(Resource resource) {
      String key = resource.fhirType() + "/" + resource.getIdElement().getIdPart();
      resources.put(key, resource.copy());
      versions.put(key, 1);
    }

    Task task() {
      return (Task) resources.get("Task/t1").copy();
    }

    void mutateTask(Function<Task, Task> change) {
      resources.put("Task/t1", change.apply((Task) resources.get("Task/t1")));
    }

    void mutateMedia(java.util.function.Consumer<Media> change) {
      change.accept((Media) resources.get("Media/m1"));
    }

    @Override
    public String base() {
      return "http://fhir.internal/fhir";
    }

    @Override
    public List<Task> searchAnalysisTasks(Task.TaskStatus status, int count, Instant lastUpdatedBefore) {
      return resources.values().stream()
          .filter(Task.class::isInstance)
          .map(r -> (Task) r.copy())
          .filter(t -> t.getStatus() == status)
          .limit(count)
          .toList();
    }

    @Override
    public <T extends Resource> Versioned<T> read(Class<T> type, String id) {
      readTypes.add(type.getSimpleName());
      String key = type.getSimpleName() + "/" + id;
      Resource resource = resources.get(key);
      if (resource == null) {
        throw new StoreException(404);
      }
      return new Versioned<>(type.cast(resource.copy()), etag(key));
    }

    @Override
    public boolean update(Resource resource, String etag) {
      String key = resource.fhirType() + "/" + resource.getIdElement().getIdPart();
      if (conflictNextUpdate || !etag.equals(etag(key))) {
        conflictNextUpdate = false;
        return false;
      }
      resources.put(key, resource.copy());
      versions.merge(key, 1, Integer::sum);
      return true;
    }

    @Override
    public void transaction(Bundle bundle) {
      if (failTransaction) {
        throw new StoreException(422);
      }
      transactions.add(bundle);
      for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
        if (entry.getRequest().getMethod() == Bundle.HTTPVerb.PUT) {
          String key = entry.getRequest().getUrl();
          assertThat(entry.getRequest().getIfMatch()).isEqualTo(etag(key));
          resources.put(key, entry.getResource().copy());
          versions.merge(key, 1, Integer::sum);
        }
      }
    }

    private String etag(String key) {
      return "W/\"" + versions.get(key) + "\"";
    }
  }
}
