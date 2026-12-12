package br.org.redisus.heal.training;

import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Coordinates the local annotation and teacher/student stages without linking them to the clinical
 * API.
 */
final class GuidedWorkflow {
  private static final Set<String> COMMANDS =
      Set.of(
          "annotate-guided",
          "train-guided",
          "continue-guided",
          "validate-guided",
          "merge-guided-workspaces");
  private static final String PREVIEW = "augmentation_preview_20.png";
  private static final String REPORT = "semi_supervised_pipeline_report.json";

  private GuidedWorkflow() {}

  static boolean supports(String command) {
    return COMMANDS.contains(command);
  }

  static int run(String[] args) {
    try {
      if (args[0].equals("merge-guided-workspaces")) return GuidedMerge.run(args);
      if (args[0].equals("validate-guided")) return GuidedValidation.run(args);
      if (args.length == 2 && args[1].equals("--help")) {
        System.out.println(GuidedOptions.HELP);
        return 0;
      }
      GuidedOptions options = GuidedOptions.parse(args);
      Path root = GuidedFiles.destination(options.workspace());
      Path images = options.images();
      boolean existing = Files.exists(root.resolve("annotation_progress.json"));
      if (!existing && !options.command().equals("annotate-guided"))
        throw new TrainingFailure("Confira o workspace. O manifesto de progresso está ausente.");
      if (images == null && !existing) images = GuidedAnnotation.choose();
      if (images != null) {
        var source = images.toRealPath();
        if (root.startsWith(source) || source.startsWith(root))
          throw new TrainingFailure("Use pastas separadas para as imagens e o workspace.");
      }
      Files.createDirectories(root);
      if (Files.isSymbolicLink(root)) throw new IOException();
      try (var channel =
              FileChannel.open(
                  root.resolve(".guided.lock"),
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE,
                  LinkOption.NOFOLLOW_LINKS);
          var lock = channel.tryLock()) {
        if (lock == null) throw new TrainingFailure("Já existe uma sessão neste workspace.");
        var workspace =
            images == null ? GuidedWorkspace.open(root) : GuidedWorkspace.create(images, root);
        var summary = execute(workspace, options);
        System.out.println(
            TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
      }
      return 0;
    } catch (TrainingFailure failure) {
      System.err.println(failure.getMessage());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      System.err.println("Revisão interrompida.");
    } catch (Exception failure) {
      System.err.println(
          "Fluxo interrompido. Confira os parâmetros, as permissões, o progresso e os checkpoints"
              + " locais.");
    }
    return 1;
  }

  private static Map<String, Object> execute(GuidedWorkspace workspace, GuidedOptions options)
      throws Exception {
    if (options.command().equals("annotate-guided")) {
      int target = options.target();
      if (target > workspace.items().size())
        throw new TrainingFailure(
            "Há menos imagens únicas que a meta humana. Ajuste --target-human.");
      GuidedAnnotation.run(workspace, target, false);
      if (workspace.approvedCount() < target)
        return incomplete(workspace, target, "annotation_incomplete");
      if (options.annotationOnly())
        return Map.of(
            "status", "human_annotation_target_complete", "approved", workspace.approvedCount());
    }
    Path checkpoints = workspace.root().resolve("checkpoints");
    if (Files.isSymbolicLink(checkpoints)) throw new IOException();
    Files.createDirectories(checkpoints);
    if (!checkpoints.toRealPath().startsWith(workspace.root().toRealPath()))
      throw new IOException();
    var config =
        options.withMinimum(
            options.command().equals("annotate-guided")
                ? options.target()
                : workspace.approvedCount());
    Path teacher = checkpoints.resolve("teacher_last.pt");
    if (options.command().equals("annotate-guided")) {
      preview(workspace, config);
      var result =
          GuidedTraining.train(
              workspace, config, teacher, "teacher", config.teacherEpochs(), null, false);
      var pseudo = new LinkedHashMap<>(GuidedTraining.generate(workspace, teacher, config));
      int candidates = count(pseudo, "accepted_pseudo_labels");
      if (candidates == 0 && options.reviewCount() > 0) {
        var suggestions = GuidedTraining.suggest(workspace, teacher, config, options.reviewCount());
        pseudo.put("review_only_fallback", suggestions);
        candidates = count(suggestions, "suggestions");
      }
      if (!options.skipReview() && candidates > 0 && options.reviewCount() > 0) {
        int target =
            Math.min(workspace.items().size(), workspace.approvedCount() + options.reviewCount());
        GuidedAnnotation.run(workspace, target, true);
        if (workspace.approvedCount() < target)
          return incomplete(workspace, target, "pseudo_review_incomplete");
      }
      boolean trainStudent =
          GuidedTraining.eligibleCount(workspace) > 0
              || count(pseudo, "accepted_pseudo_labels") > 0
              || workspace.approvedCount() > options.target();
      Map<String, Object> student =
          trainStudent
              ? GuidedTraining.train(
                  workspace,
                  config,
                  checkpoints.resolve("student_last.pt"),
                  "student",
                  config.studentEpochs(),
                  teacher,
                  true)
              : null;
      return report(
          workspace,
          config,
          result,
          pseudo,
          student,
          trainStudent
              ? "semi_supervised_training_complete"
              : "teacher_complete_no_accepted_pseudo_labels");
    }
    boolean continuation = options.command().equals("continue-guided");
    Path initial = continuation ? teacher : options.initial();
    var previous = checkpointSummary(initial);
    Map<String, Object> suggestions = null;
    if (continuation) {
      if (!"teacher".equals(previous.get("stage")))
        throw new TrainingFailure("Confira o checkpoint do professor.");
      suggestions =
          options.reviewCount() == 0
              ? Map.of("suggestions", 0)
              : GuidedTraining.suggest(workspace, teacher, config, options.reviewCount());
      int target =
          Math.min(
              workspace.items().size(),
              workspace.approvedCount() + count(suggestions, "suggestions"));
      GuidedAnnotation.run(workspace, target, true);
      if (workspace.approvedCount() < target)
        return incomplete(workspace, target, "review_incomplete");
    }
    Path supervised =
        checkpoints.resolve(continuation ? "student_last.pt" : "combined_supervised_last.pt");
    Path semi = checkpoints.resolve("semi_supervised_student_last.pt");
    if (initial != null
        && ((Files.exists(supervised) && Files.isSameFile(initial, supervised))
            || (Files.exists(semi) && Files.isSameFile(initial, semi))))
      throw new TrainingFailure("O checkpoint inicial coincide com um destino de treino.");
    var bootstrap =
        GuidedTraining.train(
            workspace, config, supervised, "student", config.studentEpochs(), initial, false);
    var pseudo = new LinkedHashMap<>(GuidedTraining.generate(workspace, supervised, config));
    pseudo.put(continuation ? "bootstrap_student" : "combined_supervised_stage", bootstrap);
    if (suggestions != null) pseudo.put("review_only_fallback", suggestions);
    var student =
        GuidedTraining.eligibleCount(workspace) > 0
            ? GuidedTraining.train(
                workspace, config, semi, "student", config.studentEpochs(), supervised, true)
            : bootstrap;
    preview(workspace, config);
    return report(
        workspace,
        config,
        previous,
        pseudo,
        student,
        continuation ? "human_reviewed_student_complete" : "training_complete");
  }

  private static Map<String, Object> incomplete(GuidedWorkspace w, int target, String status) {
    return Map.of(
        "status",
        status,
        "approved",
        w.approvedCount(),
        "target",
        target,
        "remaining",
        target - w.approvedCount());
  }

  private static int count(Map<String, Object> data, String key) {
    return ((Number) data.get(key)).intValue();
  }

  private static Map<String, Object> checkpointSummary(Path path) throws IOException {
    if (path == null)
      return Map.of(
          "stage",
          "random_initialization",
          "epochs",
          0,
          "human_samples",
          0,
          "pseudo_samples",
          0,
          "validation_used",
          false,
          "test_set_used",
          false);
    Map<?, ?> state = TorchCheckpointFile.read(path);
    if (!(state.get("stage") instanceof String stage)
        || !Set.of("teacher", "student").contains(stage)) throw new IOException();
    var info = new LinkedHashMap<String, Object>();
    info.put("stage", stage);
    info.put("epochs", ((Number) state.get("epoch")).intValue() + 1);
    for (String key :
        List.of("human_samples", "pseudo_samples", "validation_used", "test_set_used"))
      info.put(key, state.get(key));
    return info;
  }

  private static void preview(GuidedWorkspace w, GuidedTraining.Config c) throws IOException {
    var item =
        w.items().stream().filter(i -> i.status().equals("approved")).findFirst().orElseThrow();
    var image = MulticlassDatasetAccess.readRgb(item.image());
    var mask = GuidedMask.load(item, image);
    AugmentationGrid.write(
        w.root().resolve(PREVIEW),
        image,
        mask.pixels(),
        GuidedMask.COLORS,
        20,
        c.imageSize(),
        c.seed(),
        false);
  }

  private static Map<String, Object> report(
      GuidedWorkspace w,
      GuidedTraining.Config c,
      Map<String, Object> teacher,
      Map<String, Object> pseudo,
      Map<String, Object> student,
      String status)
      throws IOException {
    int used = student == null ? 0 : count(student, "pseudo_samples");
    var report = new LinkedHashMap<String, Object>();
    report.put("schema_version", "1.0");
    report.put(
        "status",
        used > 0
            ? "semi_supervised_student_trained"
            : student != null
                ? "human_reviewed_student_trained_no_accepted_pseudo_labels"
                : "teacher_trained_no_accepted_pseudo_labels");
    report.put("config", c);
    report.put("approved_human_masks", w.approvedCount());
    report.put("teacher", teacher);
    report.put("pseudo_labels", pseudo);
    report.put("student", student);
    report.put("augmentation_preview", PREVIEW);
    report.put(
        "governance",
        Map.of(
            "original_images_modified",
            false,
            "pseudo_labels_are_ground_truth",
            false,
            "validation_used",
            false,
            "test_set_used",
            false,
            "clinical_use_allowed",
            false,
            "professional_review_required",
            true));
    GuidedFiles.json(w.root().resolve(REPORT), report, true);
    return Map.of(
        "status",
        status,
        "approved_human_masks",
        w.approvedCount(),
        "accepted_pseudo_labels",
        count(pseudo, "accepted_pseudo_labels"),
        "pseudo_masks_used",
        used,
        "report",
        REPORT,
        "clinical_status",
        "experimental_requires_professional_review");
  }
}
