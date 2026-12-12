package br.org.redisus.heal.training;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Set;

/** Parse mode-specific options before opening a workspace or a review window. */
record GuidedOptions(
    String command,
    Path workspace,
    Path images,
    Path initial,
    int target,
    int reviewCount,
    boolean annotationOnly,
    boolean skipReview,
    GuidedTraining.Config config) {
  static final String HELP =
      """
Anotação e treino binário local em CPU. Informe --confirm-authorized-data.
  annotate-guided [--images DIR] [--workspace DIR] [--target-human 100] [--annotation-only]
    [--teacher-epochs 15] [--student-epochs 15] [--pseudo-review-count 20] [--skip-pseudo-review]
  continue-guided --workspace DIR [--review-count 20] [--student-epochs 15]
  train-guided --workspace DIR [--initial-checkpoint ARQUIVO.pt] [--epochs 15]
  merge-guided-workspaces --image-group GRUPO=DIR --reviewed-workspace DIR --output DIR
  validate-guided --source-workspace DIR --output DIR [--validation-fraction 0.20]
Opções de treino: --image-size 256 --base-channels 16 --batch-size 4 --learning-rate 0.0003
  --pseudo-label-weight 0.30 --foreground-threshold 0.90 --background-threshold 0.10
  --minimum-confident-pixel-ratio 0.70 --seed 42 --device auto|cpu
""";
  private static final Set<String> COMMON =
      Set.of(
          "workspace",
          "image-size",
          "base-channels",
          "batch-size",
          "learning-rate",
          "pseudo-label-weight",
          "foreground-threshold",
          "background-threshold",
          "minimum-confident-pixel-ratio",
          "seed",
          "device");
  private static final Set<String> FLAGS =
      Set.of("confirm-authorized-data", "annotation-only", "skip-pseudo-review");

  static GuidedOptions parse(String[] args) {
    String mode = args[0];
    var extra =
        switch (mode) {
          case "annotate-guided" ->
              Set.of(
                  "target-human",
                  "images",
                  "pseudo-review-count",
                  "teacher-epochs",
                  "student-epochs",
                  "annotation-only",
                  "skip-pseudo-review");
          case "continue-guided" -> Set.of("review-count", "student-epochs");
          case "train-guided" -> Set.of("initial-checkpoint", "epochs");
          default -> throw invalid();
        };
    var values = new HashMap<String, String>();
    for (int i = 1; i < args.length; i++) {
      if (!args[i].startsWith("--")) throw invalid();
      String key = args[i].substring(2);
      if (!key.equals("confirm-authorized-data") && !extra.contains(key) && !COMMON.contains(key))
        throw invalid();
      if (values.containsKey(key)) throw invalid();
      if (FLAGS.contains(key)) values.put(key, "true");
      else {
        if (++i >= args.length || args[i].isBlank() || args[i].startsWith("--")) throw invalid();
        values.put(key, args[i]);
      }
    }
    if (!values.containsKey("confirm-authorized-data"))
      throw new TrainingFailure(
          "Confirme a autorização para uso local com --confirm-authorized-data.");
    if (!mode.equals("annotate-guided") && !values.containsKey("workspace")) throw invalid();
    if (!Set.of("cpu", "auto").contains(values.getOrDefault("device", "auto")))
      throw new TrainingFailure("Este JAR usa CPU. Informe --device cpu ou auto.");
    int target = Integer.parseInt(values.getOrDefault("target-human", "100"));
    int reviews =
        Integer.parseInt(
            values.getOrDefault(
                mode.equals("annotate-guided") ? "pseudo-review-count" : "review-count", "20"));
    if (target <= 0 || reviews < 0 || reviews > 1000000) throw invalid();
    String epochs = values.getOrDefault("epochs", "15");
    var config =
        new GuidedTraining.Config(
            target,
            Integer.parseInt(values.getOrDefault("image-size", "256")),
            Integer.parseInt(values.getOrDefault("base-channels", "16")),
            Integer.parseInt(values.getOrDefault("batch-size", "4")),
            Integer.parseInt(values.getOrDefault("teacher-epochs", epochs)),
            Integer.parseInt(values.getOrDefault("student-epochs", epochs)),
            Double.parseDouble(values.getOrDefault("learning-rate", "0.0003")),
            Double.parseDouble(values.getOrDefault("pseudo-label-weight", "0.30")),
            Double.parseDouble(values.getOrDefault("foreground-threshold", "0.90")),
            Double.parseDouble(values.getOrDefault("background-threshold", "0.10")),
            Double.parseDouble(values.getOrDefault("minimum-confident-pixel-ratio", "0.70")),
            Integer.parseInt(values.getOrDefault("seed", "42")));
    return new GuidedOptions(
        mode,
        Path.of(values.getOrDefault("workspace", "ml/outputs/guided_wound_workflow"))
            .toAbsolutePath()
            .normalize(),
        values.containsKey("images") ? Path.of(values.get("images")) : null,
        values.containsKey("initial-checkpoint") ? Path.of(values.get("initial-checkpoint")) : null,
        target,
        reviews,
        values.containsKey("annotation-only"),
        values.containsKey("skip-pseudo-review"),
        config);
  }

  GuidedTraining.Config withMinimum(int humans) {
    if (humans < 1)
      throw new TrainingFailure("O treino exige ao menos uma máscara humana aprovada.");
    return new GuidedTraining.Config(
        humans,
        config.imageSize(),
        config.baseChannels(),
        config.batchSize(),
        config.teacherEpochs(),
        config.studentEpochs(),
        config.learningRate(),
        config.pseudoLabelWeight(),
        config.foregroundThreshold(),
        config.backgroundThreshold(),
        config.minimumConfidentPixelRatio(),
        config.seed());
  }

  private static TrainingFailure invalid() {
    return new TrainingFailure("Opções inválidas. Consulte --help para o comando escolhido.");
  }
}
