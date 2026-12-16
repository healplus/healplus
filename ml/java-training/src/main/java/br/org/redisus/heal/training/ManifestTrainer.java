package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

final class ManifestTrainer {
  static final String LAST = "last_small_unet.pt";
  static final String BEST = "best_small_unet.pt";
  private static final String CLINICAL_STATUS = "experimental_not_clinically_validated";

  private ManifestTrainer() {}

  static void run(ManifestOptions config) throws IOException {
    Path output = config.output();
    Files.createDirectories(output);
    try (var channel = FileChannel.open(output.resolve(".training.lock"), StandardOpenOption.CREATE,
        StandardOpenOption.WRITE); var lock = channel.tryLock()) {
      if (lock == null) {
        throw new TrainingFailure("Já existe um treino em execução nesta pasta.");
      }
      runLocked(config, output);
    } catch (OverlappingFileLockException failure) {
      throw new TrainingFailure("Já existe um treino em execução nesta pasta.");
    }
  }

  private static void runLocked(ManifestOptions config, Path output) throws IOException {
    if (!config.dryRun() && !config.resume() && !config.overwrite()
        && List.of(BEST, LAST, "history.json", "final_metrics.json").stream().anyMatch(name -> Files.exists(output.resolve(name)))) {
      throw new TrainingFailure("A pasta contém um treino anterior. Use --resume ou --overwrite-output.");
    }
    var trainProvenance = new DatasetProvenance.Collector();
    var validationProvenance = new DatasetProvenance.Collector();
    var train = ImageManifest.read(config.train(), config.minRatio(), config.maxRatio(), trainProvenance);
    var validation = ImageManifest.read(config.validation(), config.minRatio(), config.maxRatio(), validationProvenance);
    var provenance = DatasetProvenance.resolve(config.declaredDataset(), trainProvenance, validationProvenance);
    long overlap = train.hashes().stream().filter(validation.hashes()::contains).count();
    var split = Map.of("train_unique_hashes", train.hashes().size(), "val_unique_hashes", validation.hashes().size(),
        "exact_overlap_count", overlap, "patient_level_separation_verified", false,
        "limitation", "A auditoria por hash exato não comprova a separação por paciente.");
    var plan = new LinkedHashMap<String, Object>(config.trainingArgs());
    DatasetProvenance.write(plan, provenance);
    plan.put("model", SmallUnet.ARCHITECTURE);
    plan.put("train_records", train.samples().size());
    plan.put("val_records", validation.samples().size());
    plan.put("train_audit", train.audit());
    plan.put("val_audit", validation.audit());
    plan.put("split_audit", split);
    plan.put("clinical_status", CLINICAL_STATUS);
    plan.put("status", config.dryRun() ? "dry_run" : "training");
    if (!config.dryRun()) {
      plan.put("device_resolved", "cpu");
    }
    if (!config.resume() || config.dryRun()) {
      writeJson(output.resolve("training_plan.json"), plan);
    }
    if (overlap > 0) {
      throw new TrainingFailure("Treino bloqueado. Há imagens idênticas nos splits.");
    }
    if (train.samples().isEmpty() || validation.samples().isEmpty() || train.audit().hasUnusableFiles()
        || validation.audit().hasUnusableFiles() || (config.strict() && (train.audit().failures() > 0
        || validation.audit().failures() > 0))) {
      throw new TrainingFailure("Auditoria bloqueou o treino. Consulte training_plan.json.");
    }
    if (config.dryRun()) {
      System.out.println("Auditoria do manifesto concluída.");
      return;
    }

    var checkpoint = config.resume() ? ManifestCheckpoint.load(output.resolve(LAST), config.channels()) : null;
    if (checkpoint != null) {
      verifyResume(config, checkpoint, train, validation, provenance);
      plan.put("scheduler", checkpoint.schedule() == null ? "none" : "cosine");
      plan.put("resume_from_epoch", checkpoint.epoch());
      plan.put("learning_rate", checkpoint.nextLearningRate());
      writeJson(output.resolve("training_plan.json"), plan);
    }
    synchronized (TrainingExperiment.class) {
      train(config, new Datasets(train, validation, split, provenance), checkpoint);
    }
  }

  private static void verifyResume(ManifestOptions config, ManifestCheckpoint checkpoint, ImageManifest.Dataset train,
      ImageManifest.Dataset validation, Map<String, String> provenance) {
    if (checkpoint.epoch() >= config.epochs()) {
      throw new TrainingFailure("A época solicitada precisa ser posterior à do checkpoint.");
    }
    if (checkpoint.trainFingerprint() == null || checkpoint.validationFingerprint() == null) {
      throw new TrainingFailure("Checkpoint sem hashes de treino e validação. Inicie um novo treino em outra pasta.");
    }
    if (!train.fingerprint().equals(checkpoint.trainFingerprint())
        || !validation.fingerprint().equals(checkpoint.validationFingerprint())) {
      throw new TrainingFailure("Os conjuntos de treino e validação mudaram desde o checkpoint.");
    }
    // Older Java checkpoints labeled every dataset CO2Wounds-V2. Their top-level label is not evidence.
    if (!provenance.equals(checkpoint.datasetProvenance())) {
      throw new TrainingFailure("A procedência diverge do checkpoint ou não foi registrada nele. "
          + "Inicie um novo treino em outra pasta.");
    }
    for (String key : List.of("image_size", "batch_size", "seed", "no_augmentation", "no_shuffle")) {
      Object previous = checkpoint.arguments().get(key);
      if (previous != null && !previous.equals(config.trainingArgs().get(key))) {
        throw new TrainingFailure("As opções de pré-processamento ou ordenação divergem do checkpoint.");
      }
    }
    if (config.schedulerExplicit() && config.cosine() != (checkpoint.schedule() != null)) {
      throw new TrainingFailure("O tipo de scheduler diverge do checkpoint.");
    }
  }

  private static void train(ManifestOptions config, Datasets data, ManifestCheckpoint checkpoint) throws IOException {
    var engine = Engine.getEngine("PyTorch");
    engine.setRandomSeed(config.seed());
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var model = new SmallUnet(manager, config.channels(), checkpoint == null ? null : checkpoint.weights());
      double rate = checkpoint == null ? config.learningRate() : checkpoint.nextLearningRate();
      var optimizer = new TorchAdamW(model.parameters(), rate);
      var schedule = checkpoint == null && config.cosine()
          ? new ManifestCheckpoint.Schedule(config.epochs(), rate) : checkpoint == null ? null : checkpoint.schedule();
      int start = 1;
      int bestEpoch = 0;
      double bestDice = -1;
      var history = new ArrayList<Map<String, Object>>();
      if (checkpoint != null) {
        checkpoint.verifyModel(model.parameters());
        optimizer.restore(checkpoint.optimizerSteps(), checkpoint.moments());
        start = checkpoint.epoch() + 1;
        bestEpoch = checkpoint.bestEpoch();
        bestDice = checkpoint.bestDice();
        history.addAll(history(config.output(), checkpoint));
      }

      for (int epoch = start; epoch <= config.epochs(); epoch++) {
        long startTime = System.nanoTime();
        optimizer.setLearningRate(rate);
        var training = epoch(config, data.train().samples(), engine, manager, model, optimizer, epoch);
        var validation = epoch(config, data.validation().samples(), engine, manager, model, null, epoch);
        var selected = validation.metrics().selected();
        var row = new LinkedHashMap<String, Object>();
        row.put("epoch", epoch);
        row.put("duration_seconds", Math.round((System.nanoTime() - startTime) / 1_000_000.0) / 1000.0);
        row.put("learning_rate", rate);
        row.put("train_loss", training.loss());
        row.put("val_loss", validation.loss());
        row.put("train_metrics", training.metrics().selected());
        row.put("val_metrics", selected);
        row.put("val_threshold_metrics", validation.metrics().byThreshold());
        history.add(row);
        boolean improved = selected.get("macro_dice") > bestDice;
        if (improved) {
          bestDice = selected.get("macro_dice");
          bestEpoch = epoch;
        }

        rate = schedule == null ? rate : schedule.rate(epoch);
        var state = new LinkedHashMap<String, Object>();
        state.put("model_state_dict", ManifestCheckpoint.modelState(model.parameters()));
        state.put("model", "SmallUNet");
        state.put("architecture", SmallUnet.ARCHITECTURE);
        state.put("base_channels", config.channels());
        state.put("model_version", "small-unet-epoch-" + epoch);
        DatasetProvenance.write(state, data.provenance());
        state.put("clinical_status", CLINICAL_STATUS);
        state.put("epoch", epoch);
        state.put("best_epoch", bestEpoch);
        state.put("best_dice", bestDice);
        state.put("epochs_without_improvement", epoch - bestEpoch);
        var trainingArgs = new LinkedHashMap<>(config.trainingArgs());
        trainingArgs.put("scheduler", schedule == null ? "none" : "cosine");
        trainingArgs.put("learning_rate", schedule == null ? rate : schedule.baseRate());
        state.put("training_args", trainingArgs);
        state.put("val_metrics", selected);
        state.put("decision_threshold", selected.get("decision_threshold"));
        state.put("split_audit", data.split());
        state.put("train_fingerprint", data.train().fingerprint());
        state.put("validation_fingerprint", data.validation().fingerprint());
        if (improved) {
          saveCheckpoint(config.output().resolve(BEST), state);
        }

        state.put("optimizer_state_dict", ManifestCheckpoint.optimizerState(optimizer, rate, schedule));
        state.put("scheduler_state_dict", schedule == null ? null : schedule.save(epoch));
        state.put("java_history", history);
        saveCheckpoint(config.output().resolve(LAST), state);
        writeJson(config.output().resolve("history.json"), history);
        var finalMetrics = new LinkedHashMap<>(row);
        DatasetProvenance.write(finalMetrics, data.provenance());
        finalMetrics.put("clinical_status", CLINICAL_STATUS);
        finalMetrics.put("best_epoch", bestEpoch);
        finalMetrics.put("best_dice", bestDice);
        finalMetrics.put("completed_epochs", epoch);
        finalMetrics.put("target_epochs", config.epochs());
        boolean earlyStop = config.patience() > 0 && epoch - bestEpoch >= config.patience();
        finalMetrics.put("status", earlyStop ? "early_stopped" : epoch == config.epochs() ? "completed" : "running_partial");
        writeJson(config.output().resolve("final_metrics.json"), finalMetrics);
        System.out.printf(Locale.ROOT, "Época %d de %d. Dice macro de validação %.6f.%n",
            epoch, config.epochs(), selected.get("macro_dice"));
        if (earlyStop) {
          break;
        }
      }
    }
  }

  private static List<Map<String, Object>> history(Path output, ManifestCheckpoint checkpoint) throws IOException {
    List<?> raw = checkpoint.history();
    Path saved = output.resolve("history.json");
    if (raw.isEmpty() && Files.isRegularFile(saved)) {
      if (Files.size(saved) > 16 * 1024 * 1024) {
        throw new TrainingFailure("O histórico do checkpoint excede o limite de leitura.");
      }
      raw = TrainingCli.JSON.readValue(saved.toFile(), List.class);
    }
    var result = new ArrayList<Map<String, Object>>();
    int previous = 0;
    for (Object item : raw) {
      if (!(item instanceof Map<?, ?> row) || !(row.get("epoch") instanceof Integer epoch)) {
        throw new TrainingFailure("O histórico do checkpoint está inválido.");
      }
      if (epoch > checkpoint.epoch()) {
        continue;
      }
      if (epoch <= previous) {
        throw new TrainingFailure("As épocas do histórico precisam estar em ordem.");
      }
      previous = epoch;
      var clean = new LinkedHashMap<String, Object>();
      clean.put("epoch", epoch);
      for (String field : List.of("duration_seconds", "learning_rate", "train_loss", "val_loss")) {
        if (row.get(field) instanceof Number value && Double.isFinite(value.doubleValue())) {
          clean.put(field, value);
        }
      }
      for (String field : List.of("train_metrics", "val_metrics")) {
        clean.put(field, numericMetrics(row.get(field)));
      }
      if (row.get("val_threshold_metrics") instanceof Map<?, ?> thresholds) {
        var cleanThresholds = new LinkedHashMap<String, Object>();
        for (var entry : thresholds.entrySet()) {
          if (entry.getKey() instanceof String name && name.matches("0\\.[0-9]{2}")) {
            cleanThresholds.put(name, numericMetrics(entry.getValue()));
          }
        }
        clean.put("val_threshold_metrics", cleanThresholds);
      }
      result.add(clean);
    }
    return result;
  }

  private static Map<String, Number> numericMetrics(Object value) {
    var metrics = new LinkedHashMap<String, Number>();
    if (value instanceof Map<?, ?> values) {
      for (String name : List.of("dice", "iou", "precision", "recall", "f1", "false_positive_rate",
          "false_negative_rate", "macro_dice", "macro_iou", "decision_threshold")) {
        if (values.get(name) instanceof Number number && Double.isFinite(number.doubleValue())) {
          metrics.put(name, number);
        }
      }
    }
    return metrics;
  }

  private static Epoch epoch(ManifestOptions config, List<ImageManifest.Sample> source, Engine engine, NDManager manager,
      SmallUnet model, TorchAdamW optimizer, int epoch) throws IOException {
    var samples = source;
    boolean train = optimizer != null;
    long epochSeed = config.seed() + 0x9e3779b97f4a7c15L * epoch;
    if (train && !config.noShuffle()) {
      samples = new ArrayList<>(source);
      Collections.shuffle(samples, new Random(epochSeed));
    }
    var augment = train && !config.noAugmentation() ? new Random(~epochSeed) : null;
    var metrics = new SegmentationMetrics(!train);
    double lossSum = 0;
    int size = config.imageSize();
    for (int from = 0; from < samples.size(); from += config.batchSize()) {
      int to = Math.min(samples.size(), from + config.batchSize());
      var batch = TrainingImages.batch(samples.subList(from, to), size, augment);
      try (var step = manager.newSubManager()) {
        NDArray images = step.create(batch.images(), new Shape(batch.samples(), 3, size, size));
        NDArray masks = step.create(batch.masks(), new Shape(batch.samples(), 1, size, size));
        NDArray logits;
        float loss;
        if (train) {
          try (var gradients = engine.newGradientCollector()) {
            logits = model.forward(images);
            var value = TrainingExperiment.loss(logits, masks);
            loss = finiteLoss(value);
            gradients.backward(value);
          }
          optimizer.step(model.parameters());
        } else {
          logits = model.forward(images);
          loss = finiteLoss(TrainingExperiment.loss(logits, masks));
        }
        metrics.add(Activation.sigmoid(logits).toFloatArray(), batch.masks(), batch.samples());
        lossSum += (double) loss * batch.samples();
      }
    }
    return new Epoch(lossSum / samples.size(), metrics.result());
  }

  private static float finiteLoss(NDArray value) {
    float result = value.getFloat();
    if (!Float.isFinite(result)) {
      throw new TrainingFailure("A perda deixou de ser finita durante o treino.");
    }
    return result;
  }

  private static void saveCheckpoint(Path target, Map<String, Object> state) throws IOException {
    replace(target, path -> TorchCheckpointFile.write(path, state));
  }

  private static void writeJson(Path target, Object value) throws IOException {
    replace(target, path -> TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), value));
  }

  private static void replace(Path target, FileWriter write) throws IOException {
    Path temporary = Files.createTempFile(target.getParent(), ".training-", ".part");
    try {
      write.write(temporary);
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  @FunctionalInterface
  private interface FileWriter {
    void write(Path path) throws IOException;
  }

  private record Datasets(ImageManifest.Dataset train, ImageManifest.Dataset validation, Map<String, ?> split,
      Map<String, String> provenance) {}
  private record Epoch(double loss, SegmentationMetrics.Result metrics) {}
}
