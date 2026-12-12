package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Native PyTorch multiclass training orchestration. All inputs pass the offline clinical/data audit
 * first.
 */
final class MulticlassTrainer {
  private static final String ARCHITECTURE = "compact_groupnorm_unet";
  private static final String STATUS = "research_only_not_clinically_validated";

  private MulticlassTrainer() {}

  static Map<String, Object> run(MulticlassOptions config) throws IOException {
    return run(config, Integer.MAX_VALUE);
  }

  static Map<String, Object> run(MulticlassOptions config, int maxEpochsThisRun)
      throws IOException {
    if (maxEpochsThisRun < 1)
      throw new IllegalArgumentException("Ao menos uma época deve ser permitida nesta execução.");
    var data =
        MulticlassDatasetAccess.prepare(
            config.datasetRoot(),
            config.manifest(),
            config.taxonomy(),
            config.folds(),
            config.validationFold());
    guardOutput(config, data);
    Files.createDirectories(config.output());
    try (var channel =
            java.nio.channels.FileChannel.open(
                config.output().resolve(".multiclass-training.lock"),
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE);
        var lock = channel.tryLock()) {
      if (lock == null) throw new TrainingFailure("Já existe um treino multiclasses nesta pasta.");
      return runLocked(config, data, maxEpochsThisRun);
    } catch (java.nio.channels.OverlappingFileLockException failure) {
      throw new TrainingFailure("Já existe um treino multiclasses nesta pasta.");
    }
  }

  private static Map<String, Object> runLocked(
      MulticlassOptions c, MulticlassDatasetAccess.Prepared data, int maxEpochsThisRun)
      throws IOException {
    var classWeights = classWeights(data);
    String trainFingerprint = MulticlassCheckpoint.fingerprint(data.training()),
        validationFingerprint = MulticlassCheckpoint.fingerprint(data.validation());
    String taxonomyFingerprint = MulticlassCheckpoint.fileFingerprint(c.taxonomy());
    Path output = c.output();
    MulticlassCheckpoint.Resume resume =
        c.resume()
            ? MulticlassCheckpoint.Resume.read(
                output.resolve(MulticlassCheckpoint.LAST), data.classes())
            : null;
    if (resume != null)
      resume.verify(
          c, data, classWeights, trainFingerprint, validationFingerprint, taxonomyFingerprint);
    var plan = new LinkedHashMap<String, Object>();
    plan.put("status", "training");
    plan.put("research_only", true);
    plan.put("clinical_status", STATUS);
    plan.put("model_architecture", ARCHITECTURE);
    plan.put("taxonomy_version", data.taxonomyVersion());
    plan.put("classes", data.classes());
    plan.put("ignore_index", data.ignoreIndex());
    plan.put("class_weights", classWeights);
    plan.put("class_names", MulticlassCheckpoint.classNames(data.classNames()));
    plan.put("train_samples", data.training().size());
    plan.put("validation_samples", data.validation().size());
    plan.put("split_audit", data.audit());
    plan.put("training_args", c.trainingArgs());
    plan.put("test_set_used", false);
    plan.put(
        "warnings",
        List.of(
            "Model output requires professional review.",
            "Validation performance is not evidence of clinical readiness."));
    plan.put("device", "cpu");
    plan.put("device_resolved", "cpu");
    writeJson(output.resolve("training_plan.json"), plan);
    synchronized (MulticlassTrainer.class) {
      return train(
          c,
          data,
          classWeights,
          trainFingerprint,
          validationFingerprint,
          plan,
          resume,
          maxEpochsThisRun);
    }
  }

  private static void guardOutput(MulticlassOptions c, MulticlassDatasetAccess.Prepared data)
      throws IOException {
    Path output = canonicalIfExists(c.output());
    Path dataset = c.datasetRoot().toRealPath();
    if (output.startsWith(dataset) || dataset.startsWith(output))
      throw new IOException("A pasta de saída não pode se sobrepor à raiz do conjunto de dados.");
    var inputs = new java.util.HashSet<Path>();
    inputs.add(c.manifest().toRealPath());
    inputs.add(c.folds().toRealPath());
    inputs.add(c.taxonomy().toRealPath());
    for (var sample : data.training()) {
      inputs.add(sample.image().toRealPath());
      inputs.add(sample.mask().toRealPath());
    }
    for (var sample : data.validation()) {
      inputs.add(sample.image().toRealPath());
      inputs.add(sample.mask().toRealPath());
    }
    for (String name :
        List.of(
            ".multiclass-training.lock",
            "training_plan.json",
            MulticlassCheckpoint.BEST,
            MulticlassCheckpoint.LAST,
            "history.json",
            "training_metadata.json")) {
      Path target = canonicalIfExists(output.resolve(name));
      if (inputs.contains(target))
        throw new IOException("A saída coincide com um arquivo de entrada.");
      if (Files.exists(target))
        for (Path input : inputs)
          if (Files.isSameFile(target, input))
            throw new IOException("A saída coincide com um arquivo de entrada.");
      if (!name.equals(".multiclass-training.lock") && !c.resume() && Files.exists(target))
        throw new IOException("Saída existente exige --resume ou outra pasta.");
    }
    if (c.resume() && !Files.isRegularFile(output.resolve(MulticlassCheckpoint.LAST)))
      throw new IOException("Resume solicitado, mas não há checkpoint last_multiclass_unet.pt.");
  }

  private static Path canonicalIfExists(Path path) throws IOException {
    Path normalized = path.toAbsolutePath().normalize();
    return Files.exists(normalized) ? normalized.toRealPath() : normalized;
  }

  private static Map<String, Object> train(
      MulticlassOptions c,
      MulticlassDatasetAccess.Prepared data,
      float[] weights,
      String trainFingerprint,
      String validationFingerprint,
      Map<String, Object> plan,
      MulticlassCheckpoint.Resume resume,
      int maxEpochsThisRun)
      throws IOException {
    Engine engine = Engine.getEngine("PyTorch");
    engine.setRandomSeed(c.seed());
    try (NDManager manager = engine.newBaseManager(Device.cpu())) {
      MulticlassUnet model =
          new MulticlassUnet(
              manager, 3, c.channels(), data.classes(), resume == null ? null : resume.weights());
      TorchAdamW optimizer = new TorchAdamW(model.parameters(), c.learningRate(), c.weightDecay());
      int start = 0, bestEpoch = -1, stale = 0;
      double bestScore = -1;
      List<Map<String, Object>> history = new ArrayList<>();
      if (resume != null) {
        resume.verifyModel(model.parameters());
        optimizer.restore(resume.optimizerSteps(), resume.moments());
        optimizer.setLearningRate(resume.nextLearningRate());
        start = resume.epoch() + 1;
        bestEpoch = resume.bestEpoch();
        bestScore = resume.bestScore();
        stale = resume.stale();
        history.addAll(resume.history());
      }
      MulticlassLoss loss =
          new MulticlassLoss(
              data.classes(),
              data.ignoreIndex(),
              MulticlassLoss.Name.valueOf(c.loss().toUpperCase(Locale.ROOT)),
              weights,
              (float) c.diceWeight());
      int completedThisRun = 0;
      for (int epoch = start; epoch < c.epochs(); epoch++) {
        long tick = System.nanoTime();
        EpochResult train =
            runEpoch(
                c,
                data.training(),
                data.classes(),
                data.ignoreIndex(),
                model,
                optimizer,
                loss,
                manager,
                engine,
                epoch,
                true);
        double nextRate = c.learningRate() * (1 + Math.cos(Math.PI * (epoch + 1) / c.epochs())) / 2;
        optimizer.setLearningRate(nextRate);
        EpochResult validation =
            runEpoch(
                c,
                data.validation(),
                data.classes(),
                data.ignoreIndex(),
                model,
                null,
                loss,
                manager,
                engine,
                epoch,
                false);
        double score =
            ((Number) validation.metrics().get("macro_dice_without_background")).doubleValue();
        boolean improved = score > bestScore;
        if (improved) {
          bestScore = score;
          bestEpoch = epoch;
          stale = 0;
        } else stale++;
        var row = new LinkedHashMap<String, Object>();
        row.put("epoch", epoch);
        row.put("train_loss", train.loss());
        row.put("validation_loss", validation.loss());
        row.put("learning_rate", nextRate);
        row.putAll(validation.metrics());
        row.put("train_confusion_matrix", train.metrics().get("confusion_matrix"));
        row.put("duration_seconds", (System.nanoTime() - tick) / 1_000_000_000.0);
        history.add(row);
        completedThisRun++;
        var state =
            MulticlassCheckpoint.create(
                c,
                data,
                weights,
                model,
                optimizer,
                epoch,
                bestEpoch,
                bestScore,
                stale,
                history,
                nextRate,
                trainFingerprint,
                validationFingerprint,
                MulticlassCheckpoint.fileFingerprint(c.taxonomy()));
        if (improved)
          MulticlassCheckpoint.save(c.output().resolve(MulticlassCheckpoint.BEST), state);
        MulticlassCheckpoint.save(c.output().resolve(MulticlassCheckpoint.LAST), state);
        writeJson(c.output().resolve("history.json"), history);
        boolean earlyStop = c.patience() > 0 && stale >= c.patience();
        boolean paused =
            !earlyStop && epoch + 1 < c.epochs() && completedThisRun >= maxEpochsThisRun;
        plan.put(
            "status",
            earlyStop
                ? "early_stopped"
                : paused ? "paused" : epoch + 1 == c.epochs() ? "completed" : "running_partial");
        plan.put("epochs_completed", epoch + 1);
        plan.put("best_epoch", bestEpoch);
        plan.put("best_validation_macro_dice_without_background", bestScore);
        plan.put("history", history);
        plan.put("mixed_precision_used", false);
        plan.put("test_set_used", false);
        writeJson(c.output().resolve("training_metadata.json"), plan);
        System.out.printf(
            Locale.ROOT,
            "Época %d/%d. Dice macro de validação (sem fundo): %.6f.%n",
            epoch + 1,
            c.epochs(),
            score);
        if (earlyStop || paused) break;
      }
      return plan;
    }
  }

  private static EpochResult runEpoch(
      MulticlassOptions c,
      List<MulticlassDatasetAccess.Sample> source,
      int classes,
      int ignore,
      MulticlassUnet model,
      TorchAdamW optimizer,
      MulticlassLoss loss,
      NDManager manager,
      Engine engine,
      int epoch,
      boolean training)
      throws IOException {
    var samples = new ArrayList<>(source);
    if (training)
      Collections.shuffle(samples, new java.util.Random(c.seed() + 0x9e3779b97f4a7c15L * epoch));
    long[][] confusion = new long[classes][classes];
    double totalLoss = 0;
    int batches = 0, steps = 0;
    float[] batchImages = null, batchMasks = null;
    int inBatch = 0;
    for (int index = 0; index < samples.size(); index++) {
      var sample = samples.get(index);
      var pixels = MulticlassDatasetAccess.load(sample);
      BufferedImage image = pixels.image();
      byte[][] mask = pixels.mask();
      if (training) {
        long seed = c.seed() ^ (0x9e3779b97f4a7c15L * (epoch + 1L)) ^ sample.sampleId().hashCode();
        var augmented =
            SynchronizedAugmentation.augment(
                image, mask, new SplittableRandom(seed), c.allowVerticalFlip());
        image = augmented.image();
        mask = augmented.mask();
      }
      var boxed = SynchronizedAugmentation.letterbox(image, mask, c.imageSize());
      if (batchImages == null) {
        batchImages = new float[c.batchSize() * 3 * c.imageSize() * c.imageSize()];
        batchMasks = new float[c.batchSize() * c.imageSize() * c.imageSize()];
      }
      fill(
          boxed.image(),
          boxed.mask(),
          inBatch,
          c.imageSize(),
          ignore,
          classes,
          batchImages,
          batchMasks);
      inBatch++;
      if (inBatch == c.batchSize() || index + 1 == samples.size()) {
        float[] imageValues =
            Arrays.copyOf(batchImages, inBatch * 3 * c.imageSize() * c.imageSize());
        float[] maskValues = Arrays.copyOf(batchMasks, inBatch * c.imageSize() * c.imageSize());
        try (var stepManager = manager.newSubManager()) {
          NDArray images =
              stepManager.create(imageValues, new Shape(inBatch, 3, c.imageSize(), c.imageSize()));
          NDArray targets =
              stepManager.create(maskValues, new Shape(inBatch, c.imageSize(), c.imageSize()));
          NDArray logits;
          float value;
          if (training) {
            try (var collector = engine.newGradientCollector()) {
              logits = model.forward(images);
              NDArray computed = loss.forward(logits, targets);
              value = finite(computed.getFloat());
              collector.backward(computed.div(c.accumulationSteps()));
            }
            steps++;
            boolean finalBatch = index + 1 == samples.size();
            if (steps % c.accumulationSteps() == 0 || finalBatch) {
              clipGradients(model.parameters(), c.gradientClipNorm());
              optimizer.step(model.parameters());
            }
          } else {
            logits = model.forward(images);
            value = finite(loss.forward(logits, targets).getFloat());
          }
          addConfusion(
              confusion,
              logits.toFloatArray(),
              maskValues,
              inBatch,
              c.imageSize(),
              classes,
              ignore);
          totalLoss += value;
          batches++;
        }
        batchImages = null;
        batchMasks = null;
        inBatch = 0;
      }
    }
    return new EpochResult(totalLoss / Math.max(1, batches), metrics(confusion));
  }

  private static void fill(
      BufferedImage image,
      byte[][] mask,
      int batch,
      int size,
      int ignore,
      int classes,
      float[] images,
      float[] targets) {
    int plane = size * size, offset = batch * plane;
    for (int y = 0; y < size; y++)
      for (int x = 0; x < size; x++) {
        int pixel = image.getRGB(x, y), index = y * size + x;
        images[batch * 3 * plane + index] = ((pixel >>> 16) & 255) / 255f;
        images[batch * 3 * plane + plane + index] = ((pixel >>> 8) & 255) / 255f;
        images[batch * 3 * plane + 2 * plane + index] = (pixel & 255) / 255f;
        int label = mask[y][x] & 255;
        if (label != ignore && (label < 0 || label >= classes))
          throw new TrainingFailure("Máscara contém classe fora da taxonomia.");
        targets[offset + index] = label;
      }
  }

  private static void addConfusion(
      long[][] matrix, float[] logits, float[] targets, int n, int size, int classes, int ignore) {
    int plane = size * size;
    for (int sample = 0; sample < n; sample++)
      for (int pixel = 0; pixel < plane; pixel++) {
        int target = (int) targets[sample * plane + pixel];
        if (target == ignore) continue;
        int best = 0;
        float value = logits[sample * classes * plane + pixel];
        for (int c = 1; c < classes; c++) {
          float candidate = logits[sample * classes * plane + c * plane + pixel];
          if (candidate > value) {
            value = candidate;
            best = c;
          }
        }
        matrix[target][best]++;
      }
  }

  private static Map<String, Object> metrics(long[][] cm) {
    return MulticlassMetrics.calculate(cm);
  }

  private static float finite(float x) {
    if (!Float.isFinite(x))
      throw new TrainingFailure("A perda deixou de ser finita durante o treino.");
    return x;
  }

  private static void clipGradients(Map<String, NDArray> parameters, double maxNorm) {
    double squared = 0;
    for (NDArray parameter : parameters.values())
      try (NDArray gradient = parameter.getGradient();
          NDArray square = gradient.square();
          NDArray norm = square.sum()) {
        squared += norm.getFloat();
      }
    double norm = Math.sqrt(squared);
    if (!Double.isFinite(norm)) throw new TrainingFailure("Gradiente inválido durante o treino.");
    if (norm > maxNorm)
      for (NDArray parameter : parameters.values())
        try (NDArray gradient = parameter.getGradient()) {
          gradient.muli((float) (maxNorm / (norm + 1e-12)));
        }
  }

  private static float[] classWeights(MulticlassDatasetAccess.Prepared data) throws IOException {
    long[] counts = new long[data.classes()];
    for (var sample : data.training())
      for (byte[] row : MulticlassDatasetAccess.load(sample).mask())
        for (byte item : row) {
          int value = item & 255;
          if (value == data.ignoreIndex()) continue;
          if (value < 0 || value >= counts.length)
            throw new IOException("Máscara contém classe fora da taxonomia.");
          counts[value]++;
        }
    long total = 0;
    for (long count : counts) {
      if (count == 0)
        throw new TrainingFailure(
            "Todas as classes treináveis precisam ocorrer no fold de treino.");
      total += count;
    }
    float[] weights = new float[counts.length];
    double sum = 0;
    for (long count : counts) sum += (double) total / (counts.length * count);
    double average = sum / weights.length;
    for (int i = 0; i < counts.length; i++)
      weights[i] =
          (float) Math.clamp(((double) total / (counts.length * counts[i])) / average, 0.1, 10);
    return weights;
  }

  private static void writeJson(Path target, Object value) throws IOException {
    atomic(
        target,
        path -> TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), value));
  }

  private static void atomic(Path target, Writer writer) throws IOException {
    Path temporary = Files.createTempFile(target.getParent(), ".multiclass-", ".part");
    try {
      writer.write(temporary);
      Files.move(
          temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  @FunctionalInterface
  private interface Writer {
    void write(Path path) throws IOException;
  }

  private record EpochResult(double loss, Map<String, Object> metrics) {}
}
