package br.org.redisus.heal.training;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

record ManifestOptions(Path train, Path validation, Path output, int imageSize, int epochs, int batchSize,
    int channels, double learningRate, boolean cosine, boolean schedulerExplicit, int patience,
    double minRatio, double maxRatio, int seed, String device, boolean dryRun, boolean resume,
    boolean overwrite, boolean strict, boolean noAugmentation, boolean noShuffle, Map<String, String> declaredDataset) {

  static final String HELP = """
      Uso: java -jar heal-java-training.jar train-manifest --accept-experimental-non-commercial-use [opções]
        --train-manifest JSONL --val-manifest JSONL --output-dir DIR
        --dataset-name NOME --dataset-version VERSÃO --dataset-doi DOI --dataset-license LICENÇA
        --image-size N --epochs N --batch-size N --base-channels N
        --learning-rate X --scheduler none|cosine --early-stopping-patience N
        --min-positive-ratio X --max-positive-ratio X --seed N --device auto|cpu --num-workers 0
        --dry-run --strict-audit --resume --overwrite-output --no-augmentation --no-shuffle
      """;
  private static final Set<String> VALUES = Set.of("train-manifest", "val-manifest", "output-dir", "image-size",
      "epochs", "batch-size", "base-channels", "learning-rate", "scheduler", "early-stopping-patience",
      "min-positive-ratio", "max-positive-ratio", "num-workers", "seed", "device",
      "dataset-name", "dataset-version", "dataset-doi", "dataset-license");
  private static final Set<String> FLAGS = Set.of("dry-run", "resume", "overwrite-output", "strict-audit",
      "accept-experimental-non-commercial-use", "no-augmentation", "no-shuffle");

  static ManifestOptions parse(String[] args) {
    var input = new LinkedHashMap<String, String>();
    for (int i = 1; i < args.length; i++) {
      String argument = args[i];
      if (!argument.startsWith("--")) {
        throw invalid();
      }
      String[] parts = argument.substring(2).split("=", 2);
      String name = parts[0];
      if (input.containsKey(name)) {
        throw invalid();
      }
      if (FLAGS.contains(name) && parts.length == 1) {
        input.put(name, "");
      } else if (VALUES.contains(name)) {
        String value = parts.length > 1 ? parts[1] : i + 1 < args.length ? args[++i] : "";
        if (value.isBlank() || value.startsWith("--")) {
          throw invalid();
        }
        input.put(name, value);
      } else {
        throw invalid();
      }
    }
    if (!input.containsKey("accept-experimental-non-commercial-use")) {
      throw new TrainingFailure("Aceite o uso experimental não comercial antes de executar o treino ou a auditoria.");
    }
    String device = input.getOrDefault("device", "auto");
    String scheduler = input.getOrDefault("scheduler", "none");
    if (!Set.of("auto", "cpu").contains(device) || number(input, "num-workers", 0) != 0) {
      throw new TrainingFailure("O treino Java aceita CPU e --num-workers 0.");
    }
    if (!Set.of("none", "cosine").contains(scheduler) || (input.containsKey("resume") && input.containsKey("overwrite-output"))) {
      throw invalid();
    }
    int size = number(input, "image-size", 384);
    int epochs = number(input, "epochs", 30);
    int batchSize = number(input, "batch-size", 4);
    int channels = number(input, "base-channels", 16);
    int patience = number(input, "early-stopping-patience", 0);
    double rate = decimal(input, "learning-rate", 3e-4);
    double min = decimal(input, "min-positive-ratio", 0.0005);
    double max = decimal(input, "max-positive-ratio", 0.80);
    if (size < 8 || size > 512 || size % 8 != 0 || epochs < 1 || epochs > 1000 || batchSize < 1 || batchSize > 32
        || channels < 1 || channels > 32 || (channels != 1 && channels != 2 && channels != 4 && channels % 8 != 0)
        || rate <= 0 || rate > Float.MAX_VALUE || patience < 0 || min < 0 || max > 1 || min > max) {
      throw invalid();
    }
    return new ManifestOptions(
        Path.of(input.getOrDefault("train-manifest", "ml/datasets/co2wounds_v2_train.jsonl")),
        Path.of(input.getOrDefault("val-manifest", "ml/datasets/co2wounds_v2_val.jsonl")),
        Path.of(input.getOrDefault("output-dir", "ml/outputs/co2wounds_v2_unet")).toAbsolutePath().normalize(),
        size, epochs, batchSize, channels, rate, scheduler.equals("cosine"), input.containsKey("scheduler"),
        patience, min, max, number(input, "seed", 42), device, input.containsKey("dry-run"), input.containsKey("resume"),
        input.containsKey("overwrite-output"), input.containsKey("strict-audit"), input.containsKey("no-augmentation"),
        input.containsKey("no-shuffle"), DatasetProvenance.fromOptions(input));
  }

  Map<String, Object> trainingArgs() {
    return Map.ofEntries(Map.entry("image_size", imageSize), Map.entry("epochs", epochs), Map.entry("batch_size", batchSize),
        Map.entry("base_channels", channels), Map.entry("learning_rate", learningRate),
        Map.entry("scheduler", cosine ? "cosine" : "none"), Map.entry("early_stopping_patience", patience),
        Map.entry("min_positive_ratio", minRatio), Map.entry("max_positive_ratio", maxRatio),
        Map.entry("device_requested", device), Map.entry("seed", seed), Map.entry("resume", resume),
        Map.entry("no_augmentation", noAugmentation), Map.entry("no_shuffle", noShuffle));
  }

  private static int number(Map<String, String> input, String key, int fallback) {
    try {
      return Integer.parseInt(input.getOrDefault(key, Integer.toString(fallback)));
    } catch (NumberFormatException failure) {
      throw invalid();
    }
  }

  private static double decimal(Map<String, String> input, String key, double fallback) {
    try {
      double value = Double.parseDouble(input.getOrDefault(key, Double.toString(fallback)));
      if (Double.isFinite(value)) {
        return value;
      }
    } catch (NumberFormatException failure) {
      throw invalid();
    }
    throw invalid();
  }

  private static TrainingFailure invalid() {
    return new TrainingFailure("Opções de treino inválidas. Consulte train-manifest --help.");
  }
}
