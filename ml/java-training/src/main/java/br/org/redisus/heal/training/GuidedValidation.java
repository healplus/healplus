package br.org.redisus.heal.training;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Leakage-conscious image-level holdout training and evaluation for guided binary segmentation. */
public final class GuidedValidation {
  private static final String HELP =
      """
      Uso: validate-guided --source-workspace DIR --output DIR --confirm-authorized-data [opções]
        --validation-fraction X --epochs N --image-size N --base-channels N --batch-size N
        --learning-rate X --pseudo-label-weight X --foreground-threshold X
        --background-threshold X --minimum-confident-pixel-ratio X --decision-threshold X --seed N
      """;

  private GuidedValidation() {}

  /** Runs the `validate-guided` command, returning a process exit code. */
  public static int run(String[] args) {
    if (args.length == 2 && args[1].equals("--help")) {
      System.out.println(HELP);
      return 0;
    }
    try {
      Options options = Options.parse(args);
      if (Files.isSymbolicLink(options.output())) {
        throw new TrainingFailure("A pasta de saída não pode ser um link simbólico.");
      }
      if (hasSymbolicLinkAncestor(options.output())) {
        throw new TrainingFailure("A pasta de saída não pode ficar sob um link simbólico.");
      }
      if (Files.exists(options.output(), LinkOption.NOFOLLOW_LINKS)) {
        try (var entries = Files.list(options.output())) {
          if (entries.anyMatch(
              path ->
                  !Set.of("validation_stdout.log", "validation_stderr.log")
                      .contains(path.getFileName().toString()))) {
            throw new TrainingFailure(
                "A pasta de saída já contém artefatos. Escolha uma pasta vazia.");
          }
        }
      }
      GuidedWorkspace source = GuidedWorkspace.open(options.source());
      validatePaths(source.root(), options.output());
      Path workspacePath = options.output().resolve("workspace");
      Path trainingWorkspacePath = options.output().resolve("training_workspace");
      GuidedWorkspace workspace = source.cloneForValidation(workspacePath);
      Map<String, Object> split =
          stratifiedImageHoldout(workspace, options.validationFraction(), options.seed());
      GuidedFiles.json(options.output().resolve("holdout_split.json"), split, false);
      Set<String> validationIds = new HashSet<>();
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> assignments = (List<Map<String, Object>>) split.get("assignments");
      for (Map<String, Object> row : assignments) {
        if ("validation".equals(row.get("role"))) validationIds.add((String) row.get("sample_id"));
      }
      GuidedWorkspace trainingWorkspace =
          source.cloneForTraining(trainingWorkspacePath, validationIds);
      long trainHumanMasks =
          trainingWorkspace.items().stream()
              .filter(
                  item -> "approved".equals(item.status()) && Files.isRegularFile(item.humanMask()))
              .count();
      int validationMasks = validationIds.size();
      GuidedTraining.Config config =
          new GuidedTraining.Config(
              Math.toIntExact(trainHumanMasks),
              options.imageSize(),
              options.baseChannels(),
              options.batchSize(),
              options.epochs(),
              options.epochs(),
              options.learningRate(),
              options.pseudoLabelWeight(),
              options.foregroundThreshold(),
              options.backgroundThreshold(),
              options.minimumConfidentPixelRatio(),
              options.seed());
      Path teacher = options.output().resolve("checkpoints/supervised_holdout_last.pt");
      Map<String, Object> supervised =
          GuidedTraining.train(
              trainingWorkspace, config, teacher, "teacher", options.epochs(), null, false);
      Map<String, Object> supervisedMetrics =
          GuidedValidationMetrics.evaluate(
              workspace,
              validationIds,
              teacher,
              options.output().resolve("supervised_validation"),
              options.decisionThreshold(),
              options.seed());
      Map<String, Object> pseudo = GuidedTraining.generate(trainingWorkspace, teacher, config);
      long acceptedPseudo = number(pseudo.get("accepted_pseudo_labels"));
      Map<String, Object> semiSupervised = null;
      Map<String, Object> semiMetrics = null;
      if (acceptedPseudo > 0) {
        Path student = options.output().resolve("checkpoints/semi_supervised_holdout_last.pt");
        semiSupervised =
            GuidedTraining.train(
                trainingWorkspace, config, student, "student", options.epochs(), teacher, true);
        semiMetrics =
            GuidedValidationMetrics.evaluate(
                workspace,
                validationIds,
                student,
                options.output().resolve("semi_supervised_validation"),
                options.decisionThreshold(),
                options.seed());
      }
      Map<String, Object> report = new LinkedHashMap<>();
      report.put("schema_version", "1.0");
      report.put("status", "image_level_holdout_validation_complete");
      report.put("split", split);
      report.put("train_human_masks", trainHumanMasks);
      report.put("validation_human_masks", validationMasks);
      report.put("supervised_training", supervised);
      report.put("supervised_validation", supervisedMetrics);
      report.put("pseudo_labels", pseudo);
      report.put("semi_supervised_training", semiSupervised);
      report.put("semi_supervised_validation", semiMetrics);
      report.put(
          "governance",
          Map.of(
              "trained_from_random_initialization", true,
              "previous_full_data_checkpoints_loaded", false,
              "validation_masks_used_for_training", false,
              "validation_images_used_for_pseudo_training", false,
              "patient_level_split_possible", false,
              "clinical_use_allowed", false,
              "professional_review_required", true));
      Path reportPath = options.output().resolve("validation_report.json");
      GuidedFiles.json(reportPath, report, false);
      Map<String, Object> finalMetrics = semiMetrics == null ? supervisedMetrics : semiMetrics;
      @SuppressWarnings("unchecked")
      Map<String, Object> overall = (Map<String, Object>) finalMetrics.get("overall");
      System.out.println(
          TrainingCli.JSON
              .writerWithDefaultPrettyPrinter()
              .writeValueAsString(
                  Map.of(
                      "status", "validation_complete",
                      "train_human_masks", trainHumanMasks,
                      "validation_human_masks", validationMasks,
                      "accepted_pseudo_labels", acceptedPseudo,
                      "macro_dice", overall.get("macro_dice"),
                      "macro_iou", overall.get("macro_iou"),
                      "micro_dice", overall.get("micro_dice"),
                      "micro_iou", overall.get("micro_iou"),
                      "report", GuidedValidationMetrics.relative(options.output(), reportPath))));
      return 0;
    } catch (TrainingFailure failure) {
      System.err.println(failure.getMessage());
    } catch (IOException | IllegalArgumentException failure) {
      System.err.println(
          "Validação interrompida com segurança. Confira os parâmetros, imagens e permissões de"
              + " saída.");
    } catch (ai.djl.engine.EngineException failure) {
      System.err.println(
          "Falha no mecanismo de treino. Confira a arquitetura e o ambiente de execução.");
    } catch (RuntimeException failure) {
      System.err.println(
          "Validação interrompida com segurança. Confira os dados e os parâmetros informados.");
    }
    return 1;
  }

  static Map<String, Object> stratifiedImageHoldout(
      GuidedWorkspace workspace, double fraction, int seed) throws IOException {
    if (!Double.isFinite(fraction) || fraction < 0.05 || fraction > 0.50) {
      throw new TrainingFailure("validation-fraction precisa ficar entre 0,05 e 0,50.");
    }
    Map<String, List<Candidate>> grouped = new java.util.TreeMap<>();
    for (GuidedWorkspace.Item item : workspace.items()) {
      if (!"approved".equals(item.status()) || !Files.isRegularFile(item.humanMask())) continue;
      var mask = GuidedFiles.readImage(item.humanMask());
      long positive = 0;
      for (int y = 0; y < mask.getHeight(); y++) {
        for (int x = 0; x < mask.getWidth(); x++) {
          if ((mask.getRGB(x, y) & 0xff) > 0) positive++;
        }
      }
      String group = GuidedValidationMetrics.singleGroup(item.groups());
      grouped
          .computeIfAbsent(group, ignored -> new ArrayList<>())
          .add(
              new Candidate(item, (double) positive / (mask.getWidth() * (long) mask.getHeight())));
    }
    if (grouped.isEmpty())
      throw new TrainingFailure("Não há máscaras humanas aprovadas para validação.");
    java.util.Random random = new java.util.Random(seed);
    Set<String> validation = new HashSet<>();
    Map<String, Object> groups = new LinkedHashMap<>();
    for (var entry : grouped.entrySet()) {
      List<Candidate> candidates = entry.getValue();
      candidates.sort(
          Comparator.comparingDouble(Candidate::coverage).thenComparing(c -> c.item().id()));
      int total = candidates.size();
      int count = Math.max(1, (int) Math.rint(total * fraction));
      if (total - count < 1)
        throw new TrainingFailure("Um grupo de origem é pequeno demais para separar holdout.");
      int[] order = new int[total];
      for (int i = 0; i < total; i++) order[i] = i;
      List<int[]> blocks = GuidedValidationMetrics.splitBlocks(order, count);
      for (int[] block : blocks)
        if (block.length > 0)
          validation.add(candidates.get(block[random.nextInt(block.length)]).item().id());
      groups.put(
          entry.getKey(), Map.of("total", total, "train", total - count, "validation", count));
    }
    List<Map<String, Object>> assignments = new ArrayList<>();
    for (List<Candidate> candidates : grouped.values()) {
      for (Candidate candidate : candidates) {
        assignments.add(
            Map.of(
                "sample_id",
                candidate.item().id(),
                "source_group",
                GuidedValidationMetrics.singleGroup(candidate.item().groups()),
                "role",
                validation.contains(candidate.item().id()) ? "validation" : "train"));
      }
    }
    assignments.sort(Comparator.comparing(row -> (String) row.get("sample_id")));
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("schema_version", "1.0");
    result.put("strategy", "source_stratified_image_level_holdout_by_mask_coverage");
    result.put("validation_fraction", fraction);
    result.put("seed", seed);
    result.put("patient_grouping_used", false);
    result.put("lesion_grouping_used", false);
    result.put("patient_or_lesion_identifiers_available", false);
    result.put("groups", groups);
    result.put("assignments", assignments);
    result.put(
        "limitations",
        List.of(
            "patient_and_lesion_ids_are_unavailable",
            "same_patient_or_lesion_may_exist_across_train_and_validation",
            "validation_is_experimental_and_not_a_clinical_test_set"));
    return result;
  }

  private static void validatePaths(Path source, Path output) {
    try {
      Path realSource = source.toRealPath();
      Path realOutput = GuidedFiles.destination(output);
      if (realSource.equals(realOutput)
          || realSource.startsWith(realOutput)
          || realOutput.startsWith(realSource)) {
        throw new TrainingFailure("A saída precisa ficar fora da workspace de origem.");
      }
    } catch (IOException failure) {
      throw new TrainingFailure("Não foi possível validar os caminhos da workspace e da saída.");
    }
  }

  private static boolean hasSymbolicLinkAncestor(Path path) {
    Path absolute = path.toAbsolutePath().normalize();
    Path current = absolute.getRoot();
    for (Path part : absolute) {
      current = current.resolve(part);
      if (Files.isSymbolicLink(current)) return true;
    }
    return false;
  }

  private static long number(Object value) {
    return value instanceof Number number ? number.longValue() : 0;
  }

  private record Candidate(GuidedWorkspace.Item item, double coverage) {}

  private record Options(
      Path source,
      Path output,
      double validationFraction,
      int epochs,
      int imageSize,
      int baseChannels,
      int batchSize,
      double learningRate,
      double pseudoLabelWeight,
      double foregroundThreshold,
      double backgroundThreshold,
      double minimumConfidentPixelRatio,
      double decisionThreshold,
      int seed) {
    static Options parse(String[] args) {
      if (args.length == 0 || !args[0].equals("validate-guided")) throw invalid();
      Map<String, String> values = new HashMap<>();
      Set<String> flags = Set.of("confirm-authorized-data");
      Set<String> allowed =
          Set.of(
              "source-workspace",
              "output",
              "validation-fraction",
              "epochs",
              "image-size",
              "base-channels",
              "batch-size",
              "learning-rate",
              "pseudo-label-weight",
              "foreground-threshold",
              "background-threshold",
              "minimum-confident-pixel-ratio",
              "decision-threshold",
              "seed");
      for (int i = 1; i < args.length; i++) {
        String raw = args[i];
        if (!raw.startsWith("--")) throw invalid();
        String[] pair = raw.substring(2).split("=", 2);
        String key = pair[0];
        if (values.containsKey(key)) throw invalid();
        if (flags.contains(key) && pair.length == 1) values.put(key, "");
        else if (allowed.contains(key)) {
          String value = pair.length == 2 ? pair[1] : ++i < args.length ? args[i] : "";
          if (value.isBlank() || value.startsWith("--")) throw invalid();
          values.put(key, value);
        } else throw invalid();
      }
      if (!values.containsKey("confirm-authorized-data")) {
        throw new TrainingFailure("Validação bloqueada sem --confirm-authorized-data.");
      }
      if (!values.keySet().containsAll(Set.of("source-workspace", "output"))) throw invalid();
      int epochs = integer(values, "epochs", 15), size = integer(values, "image-size", 256);
      int channels = integer(values, "base-channels", 16), batch = integer(values, "batch-size", 4);
      double fraction = decimal(values, "validation-fraction", .20),
          rate = decimal(values, "learning-rate", 3e-4);
      double weight = decimal(values, "pseudo-label-weight", .30),
          foreground = decimal(values, "foreground-threshold", .90);
      double background = decimal(values, "background-threshold", .10),
          confident = decimal(values, "minimum-confident-pixel-ratio", .70);
      double threshold = decimal(values, "decision-threshold", .50);
      int seed = integer(values, "seed", 42);
      if (epochs < 1
          || epochs > 1000
          || size < 32
          || size > 512
          || size % 8 != 0
          || !Set.of(1, 2, 4, 8, 16, 24, 32).contains(channels)
          || batch < 1
          || batch > 32
          || fraction < .05
          || fraction > .50
          || rate <= 0
          || weight <= 0
          || weight >= 1
          || foreground <= .5
          || foreground >= 1
          || background <= 0
          || background >= .5
          || confident < 0
          || confident > 1
          || threshold <= 0
          || threshold >= 1) throw invalid();
      return new Options(
          Path.of(values.get("source-workspace")).toAbsolutePath().normalize(),
          Path.of(values.get("output")).toAbsolutePath().normalize(),
          fraction,
          epochs,
          size,
          channels,
          batch,
          rate,
          weight,
          foreground,
          background,
          confident,
          threshold,
          seed);
    }

    private static int integer(Map<String, String> values, String key, int fallback) {
      try {
        return Integer.parseInt(values.getOrDefault(key, Integer.toString(fallback)));
      } catch (NumberFormatException failure) {
        throw invalid();
      }
    }

    private static double decimal(Map<String, String> values, String key, double fallback) {
      try {
        double value = Double.parseDouble(values.getOrDefault(key, Double.toString(fallback)));
        if (Double.isFinite(value)) return value;
      } catch (NumberFormatException ignored) {
      }
      throw invalid();
    }

    private static TrainingFailure invalid() {
      return new TrainingFailure(
          "Opções inválidas para validate-guided. Consulte validate-guided --help.");
    }
  }
}
