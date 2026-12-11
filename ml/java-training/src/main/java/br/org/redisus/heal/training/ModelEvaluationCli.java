package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class ModelEvaluationCli {
  private ModelEvaluationCli() {}

  static int run(String[] args) {
    try {
      var options = parse(args);
      Path manifest = required(options, "--manifest");
      Path checkpoint = required(options, "--model");
      Path output = Path.of(options.getOrDefault("--output", "ml/outputs/segmentation_model_metrics.json"))
          .toAbsolutePath().normalize();
      if (samePath(output, manifest) || samePath(output, checkpoint)) {
        throw new TrainingFailure("O arquivo de métricas não pode substituir os arquivos de entrada.");
      }
      var model = SegmentationModel.read(checkpoint, options.containsKey("--allow-non-commercial-research"));
      var dataset = ImageManifest.read(manifest, 0, 1);
      if (dataset.samples().isEmpty()) {
        throw new TrainingFailure("O manifesto não contém imagens válidas para avaliação.");
      }
      var report = evaluate(model, dataset.samples(), options);
      Files.createDirectories(output.getParent());
      Path temporary = Files.createTempFile(output.getParent(), ".heal-evaluation-", ".part");
      try {
        TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), report);
        Files.move(temporary, output, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temporary);
      }
      System.out.printf(Locale.ROOT, "Avaliação concluída. Imagens: %d. Dice micro: %.6f.%n",
          dataset.samples().size(), ((Number) ((Map<?, ?>) report.get("micro")).get("dice")).doubleValue());
      return 0;
    } catch (TrainingFailure failure) {
      System.err.println(failure.getMessage());
    } catch (IOException | IllegalArgumentException failure) {
      System.err.println("Falha ao avaliar o modelo. Confira o manifesto, o checkpoint e as permissões.");
    }
    return 1;
  }

  private static Map<String, Object> evaluate(SegmentationModel checkpoint,
      List<ImageManifest.Sample> samples, Map<String, String> options) throws IOException {
    int batchSize = integer(options, "--batch-size", 4);
    if (batchSize < 1 || batchSize > 32) {
      throw new TrainingFailure("O lote de avaliação precisa estar entre 1 e 32.");
    }
    var imageDice = new ArrayList<Double>();
    var imageIou = new ArrayList<Double>();
    var allLabels = new ArrayList<Integer>();
    var allScores = new ArrayList<Float>();
    var total = new Counts();
    try (var manager = NDManager.newBaseManager(Device.cpu(), "PyTorch")) {
      var model = checkpoint.build(manager);
      for (int start = 0; start < samples.size(); start += batchSize) {
        int end = Math.min(samples.size(), start + batchSize);
        var batch = TrainingImages.batch(samples.subList(start, end), checkpoint.imageSize(), null);
        try (var step = manager.newSubManager()) {
          var input = step.create(batch.images(),
              new Shape(batch.samples(), 3, checkpoint.imageSize(), checkpoint.imageSize()));
          float[] scores = Activation.sigmoid(model.forward(input)).toFloatArray();
          int pixels = batch.masks().length / batch.samples();
          for (int sample = 0; sample < batch.samples(); sample++) {
            boolean[] predicted = new boolean[pixels];
            boolean[] truth = new boolean[pixels];
            for (int index = 0; index < pixels; index++) {
              int position = sample * pixels + index;
              predicted[index] = scores[position] >= checkpoint.threshold();
              truth[index] = batch.masks()[position] >= 0.5f;
              allLabels.add(truth[index] ? 1 : 0);
              allScores.add(scores[position]);
            }
            imageDice.add(SegmentationMetrics.binaryDiceScore(predicted, truth, 1));
            imageIou.add(SegmentationMetrics.binaryIouScore(predicted, truth, 1));
            total.add(predicted, truth);
          }
        }
      }
    }
    int[] labels = allLabels.stream().mapToInt(Integer::intValue).toArray();
    float[] scores = new float[allScores.size()];
    for (int index = 0; index < scores.length; index++) {
      scores[index] = allScores.get(index);
    }
    var report = new LinkedHashMap<String, Object>();
    report.put("schema_version", "1.0");
    report.put("architecture", SmallUnet.ARCHITECTURE);
    report.put("model_version", checkpoint.version());
    report.put("checkpoint_epoch", checkpoint.epoch());
    report.put("threshold", checkpoint.threshold());
    report.put("sample_count", samples.size());
    report.put("micro", total.metrics());
    report.put("macro", Map.of("dice", mean(imageDice), "iou", mean(imageIou)));
    report.put("average_precision", SegmentationMetrics.binaryAveragePrecision(labels, scores));
    report.put("expected_calibration_error", SegmentationMetrics.binaryEce(labels, scores,
        checkpoint.threshold(), 15, 200_000));
    report.put("clinical_status", checkpoint.clinicalStatus());
    return report;
  }

  private static Map<String, String> parse(String[] args) {
    var values = new LinkedHashMap<String, String>();
    var valued = java.util.Set.of("--manifest", "--model", "--output", "--batch-size");
    var flags = java.util.Set.of("--allow-non-commercial-research");
    for (int index = 1; index < args.length; index++) {
      String option = args[index];
      if (values.containsKey(option) || (!valued.contains(option) && !flags.contains(option))) {
        throw invalid();
      }
      if (flags.contains(option)) {
        values.put(option, "");
      } else if (index + 1 < args.length && !args[index + 1].startsWith("--")) {
        values.put(option, args[++index]);
      } else {
        throw invalid();
      }
    }
    return values;
  }

  private static TrainingFailure invalid() {
    return new TrainingFailure("Opções inválidas. Use --manifest, --model, --output e --batch-size.");
  }

  private static Path required(Map<String, String> options, String name) {
    if (!options.containsKey(name) || options.get(name).isBlank()) {
      throw new TrainingFailure("Informe " + name + ".");
    }
    return Path.of(options.get(name)).toAbsolutePath().normalize();
  }

  private static int integer(Map<String, String> options, String name, int fallback) {
    try {
      return Integer.parseInt(options.getOrDefault(name, Integer.toString(fallback)));
    } catch (NumberFormatException failure) {
      throw new TrainingFailure("Informe um inteiro válido para " + name + ".");
    }
  }

  private static boolean samePath(Path first, Path second) throws IOException {
    return first.equals(second) || Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second);
  }

  private static double mean(List<Double> values) {
    return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
  }

  private static final class Counts {
    private long tp;
    private long fp;
    private long tn;
    private long fn;

    private void add(boolean[] predicted, boolean[] truth) {
      for (int index = 0; index < predicted.length; index++) {
        if (predicted[index] && truth[index]) {
          tp++;
        } else if (predicted[index]) {
          fp++;
        } else if (truth[index]) {
          fn++;
        } else {
          tn++;
        }
      }
    }

    private Map<String, Double> metrics() {
      double precision = ratio(tp, tp + fp);
      double recall = ratio(tp, tp + fn);
      return Map.of("dice", ratio(2 * tp, 2 * tp + fp + fn), "iou", ratio(tp, tp + fp + fn),
          "precision", precision, "recall", recall,
          "f1", ratio(2 * precision * recall, precision + recall),
          "false_positive_rate", ratio(fp, fp + tn), "false_negative_rate", ratio(fn, fn + tp));
    }

    private static double ratio(double numerator, double denominator) {
      return denominator == 0 ? 0 : numerator / denominator;
    }
  }
}
