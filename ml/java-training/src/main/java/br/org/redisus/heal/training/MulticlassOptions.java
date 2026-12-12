package br.org.redisus.heal.training;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

record MulticlassOptions(
    Path datasetRoot,
    Path manifest,
    Path folds,
    Path taxonomy,
    Path output,
    int validationFold,
    int imageSize,
    int channels,
    int batchSize,
    int epochs,
    double learningRate,
    double weightDecay,
    String loss,
    double diceWeight,
    int accumulationSteps,
    double gradientClipNorm,
    int patience,
    int seed,
    String device,
    boolean resume,
    boolean allowVerticalFlip,
    boolean accepted) {

  static final String HELP =
      """
      Uso: java -jar heal-java-training.jar train-multiclass --accept-research-only [opções]
        --dataset-root DIR --manifest CSV|JSONL --fold-assignments CSV --validation-fold N
        [--taxonomy JSON] [--output-dir DIR] [--image-size N] [--base-channels N]
        [--batch-size N] [--epochs N] [--learning-rate X]
        [--loss cross_entropy_dice|focal_dice|focal_tversky] [--seed N]
        [--device auto|cpu] [--resume] [--allow-vertical-flip]
      """;
  private static final Set<String> VALUES =
      Set.of(
          "dataset-root",
          "manifest",
          "fold-assignments",
          "validation-fold",
          "taxonomy",
          "output-dir",
          "image-size",
          "base-channels",
          "batch-size",
          "epochs",
          "learning-rate",
          "weight-decay",
          "loss",
          "dice-weight",
          "gradient-accumulation-steps",
          "gradient-clip-norm",
          "early-stopping-patience",
          "seed",
          "device");
  private static final Set<String> FLAGS =
      Set.of("resume", "allow-vertical-flip", "accept-research-only");

  static MulticlassOptions parse(String[] args) {
    var values = new LinkedHashMap<String, String>();
    for (int i = 1; i < args.length; i++) {
      String raw = args[i];
      if (!raw.startsWith("--")) throw invalid();
      String[] parts = raw.substring(2).split("=", 2);
      String key = parts[0];
      if (values.containsKey(key)) throw invalid();
      if (FLAGS.contains(key) && parts.length == 1) values.put(key, "");
      else if (VALUES.contains(key)) {
        String value = parts.length == 2 ? parts[1] : i + 1 < args.length ? args[++i] : "";
        if (value.isBlank() || value.startsWith("--")) throw invalid();
        values.put(key, value);
      } else throw invalid();
    }
    boolean accepted = values.containsKey("accept-research-only");
    if (!accepted)
      throw new TrainingFailure(
          "Treino bloqueado: confirme finalidade experimental com --accept-research-only.");
    if (!values
        .keySet()
        .containsAll(Set.of("dataset-root", "manifest", "fold-assignments", "validation-fold"))) {
      throw invalid();
    }
    int size = integer(values, "image-size", 256), channels = integer(values, "base-channels", 16);
    int batch = integer(values, "batch-size", 4), epochs = integer(values, "epochs", 30);
    int fold = integer(values, "validation-fold", -1),
        accumulation = integer(values, "gradient-accumulation-steps", 1);
    int patience = integer(values, "early-stopping-patience", 8),
        seed = integer(values, "seed", 42);
    double rate = decimal(values, "learning-rate", 3e-4),
        decay = decimal(values, "weight-decay", 1e-4);
    double dice = decimal(values, "dice-weight", 0.5),
        clip = decimal(values, "gradient-clip-norm", 1.0);
    String loss = values.getOrDefault("loss", "cross_entropy_dice"),
        device = values.getOrDefault("device", "auto");
    if (size < 32
        || size > 512
        || size % 16 != 0
        || channels < 4
        || channels > 32
        || batch < 1
        || batch > 32
        || epochs < 1
        || epochs > 1000
        || fold < 0
        || accumulation < 1
        || accumulation > 128
        || patience < 0
        || rate <= 0
        || decay < 0
        || dice < 0
        || dice > 1
        || clip <= 0
        || !Set.of("cross_entropy_dice", "focal_dice", "focal_tversky").contains(loss)
        || !Set.of("auto", "cpu").contains(device)) throw invalid();
    return new MulticlassOptions(
        Path.of(values.get("dataset-root")).toAbsolutePath().normalize(),
        Path.of(values.get("manifest")).toAbsolutePath().normalize(),
        Path.of(values.get("fold-assignments")).toAbsolutePath().normalize(),
        Path.of(values.getOrDefault("taxonomy", "ml/configs/tissue_taxonomy_v0.json"))
            .toAbsolutePath()
            .normalize(),
        Path.of(values.getOrDefault("output-dir", "ml/outputs/multiclass_unet_v0"))
            .toAbsolutePath()
            .normalize(),
        fold,
        size,
        channels,
        batch,
        epochs,
        rate,
        decay,
        loss,
        dice,
        accumulation,
        clip,
        patience,
        seed,
        device,
        values.containsKey("resume"),
        values.containsKey("allow-vertical-flip"),
        accepted);
  }

  Map<String, Object> trainingArgs() {
    var result = new LinkedHashMap<String, Object>();
    result.put("image_size", imageSize);
    result.put("base_channels", channels);
    result.put("batch_size", batchSize);
    result.put("epochs", epochs);
    result.put("learning_rate", learningRate);
    result.put("weight_decay", weightDecay);
    result.put("loss_name", loss);
    result.put("dice_weight", diceWeight);
    result.put("gradient_accumulation_steps", accumulationSteps);
    result.put("gradient_clip_norm", gradientClipNorm);
    result.put("early_stopping_patience", patience);
    result.put("seed", seed);
    result.put("device_requested", device);
    result.put("validation_fold", validationFold);
    result.put("allow_vertical_flip", allowVerticalFlip);
    return result;
  }

  private static int integer(Map<String, String> values, String key, int fallback) {
    try {
      return Integer.parseInt(values.getOrDefault(key, Integer.toString(fallback)));
    } catch (NumberFormatException ex) {
      throw invalid();
    }
  }

  private static double decimal(Map<String, String> values, String key, double fallback) {
    try {
      double value = Double.parseDouble(values.getOrDefault(key, Double.toString(fallback)));
      if (Double.isFinite(value)) return value;
    } catch (NumberFormatException ex) {
      throw invalid();
    }
    throw invalid();
  }

  private static TrainingFailure invalid() {
    return new TrainingFailure(
        "Opções de treino multiclasses inválidas. Consulte train-multiclass --help.");
  }
}
