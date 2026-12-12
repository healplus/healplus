package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/** Native Java teacher-student training and review queues for guided binary wound masks. */
public final class GuidedTraining {
  private static final int IGNORE = 255;
  private static final String STATUS = "research_only_not_clinically_validated";

  private GuidedTraining() {}

  public record Config(
      int minimumHumanMasks,
      int imageSize,
      int baseChannels,
      int batchSize,
      int teacherEpochs,
      int studentEpochs,
      double learningRate,
      double pseudoLabelWeight,
      double foregroundThreshold,
      double backgroundThreshold,
      double minimumConfidentPixelRatio,
      int seed) {
    public Config {
      if (minimumHumanMasks < 1
          || imageSize < 32
          || imageSize % 8 != 0
          || baseChannels < 1
          || baseChannels > 32
          || (baseChannels != 1 && baseChannels != 2 && baseChannels != 4 && baseChannels % 8 != 0)
          || imageSize > 512
          || batchSize < 1
          || batchSize > 128
          || teacherEpochs < 1
          || teacherEpochs > 10_000
          || studentEpochs < 1
          || studentEpochs > 10_000
          || !Double.isFinite(learningRate)
          || learningRate <= 0
          || !Double.isFinite(pseudoLabelWeight)
          || pseudoLabelWeight <= 0
          || pseudoLabelWeight >= 1
          || !Double.isFinite(foregroundThreshold)
          || foregroundThreshold <= .5
          || foregroundThreshold >= 1
          || !Double.isFinite(backgroundThreshold)
          || backgroundThreshold <= 0
          || backgroundThreshold >= .5
          || !Double.isFinite(minimumConfidentPixelRatio)
          || minimumConfidentPixelRatio < 0
          || minimumConfidentPixelRatio > 1) {
        throw new IllegalArgumentException("Configuração do treino semissupervisionado inválida.");
      }
    }

    public static Config defaults() {
      return new Config(100, 256, 16, 4, 15, 15, 3e-4, .30, .90, .10, .70, 42);
    }
  }

  public static Map<String, Object> train(
      GuidedWorkspace workspace,
      Config config,
      Path output,
      String stage,
      int epochs,
      Path initial,
      boolean includePseudo)
      throws IOException {
    if (workspace == null || config == null || output == null)
      throw new IllegalArgumentException("Workspace, config e saída são obrigatórios.");
    if (!stage.equals("teacher") && !stage.equals("student"))
      throw new IllegalArgumentException("stage deve ser teacher ou student.");
    if (epochs < 1 || epochs > 10_000)
      throw new IllegalArgumentException("O número de épocas deve ficar entre 1 e 10000.");
    var samples =
        trainingSamples(
            workspace, stage.equals("student") && includePseudo, config.pseudoLabelWeight());
    long humans = samples.stream().filter(s -> !s.pseudo()).count();
    long pseudos = samples.size() - humans;
    if (humans < config.minimumHumanMasks())
      throw new IllegalArgumentException(
          "São necessárias pelo menos "
              + config.minimumHumanMasks()
              + " máscaras humanas aprovadas.");
    if (stage.equals("teacher") && pseudos != 0)
      throw new IllegalArgumentException("O estágio teacher aceita apenas máscaras humanas.");
    Path target = output.toAbsolutePath().normalize();
    for (var item : workspace.items())
      for (Path input : List.of(item.image(), item.humanMask(), item.pseudoMask()))
        if (target.equals(input.toAbsolutePath().normalize()))
          throw new IOException("A saída coincide com um arquivo do workspace.");
    Files.createDirectories(target.getParent());
    List<Map<String, Object>> history =
        trainNative(samples, config, epochs, stage, initial, target);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("checkpoint", target.getFileName().toString());
    result.put("stage", stage);
    result.put("epochs", epochs);
    result.put("human_samples", humans);
    result.put("pseudo_samples", pseudos);
    result.put("device", "cpu");
    result.put("mixed_precision_used", false);
    result.put("validation_used", false);
    result.put("test_set_used", false);
    result.put("clinical_status", STATUS);
    result.put("history", history);
    return result;
  }

  public static int eligibleCount(GuidedWorkspace workspace) {
    return (int) workspace.items().stream().filter(item -> eligible(workspace, item)).count();
  }

  private static boolean eligible(GuidedWorkspace workspace, GuidedWorkspace.Item item) {
    if (!"pseudo_pending_review".equals(item.status())
        || item.pseudoMask() == null
        || !Files.isRegularFile(item.pseudoMask())) return false;
    return Boolean.TRUE.equals(workspace.record(item.id()).get("pseudo_training_eligible"));
  }

  private static List<Sample> trainingSamples(
      GuidedWorkspace workspace, boolean includePseudo, double pseudoWeight) throws IOException {
    var samples = new ArrayList<Sample>();
    for (var item : workspace.items()) {
      if ("approved".equals(item.status())
          && item.humanMask() != null
          && Files.isRegularFile(item.humanMask())) {
        samples.add(new Sample(item, item.humanMask(), false, 1));
      } else if (includePseudo && eligible(workspace, item)) {
        samples.add(new Sample(item, item.pseudoMask(), true, pseudoWeight));
      }
    }
    return samples;
  }

  private static Loaded load(Sample sample) throws IOException {
    GuidedWorkspace.Item item = sample.item();
    Path maskPath = sample.mask();
    BufferedImage image = GuidedFiles.readImage(item.image());
    BufferedImage sourceMask = GuidedFiles.readImage(maskPath);
    if (image == null
        || sourceMask == null
        || image.getWidth() != sourceMask.getWidth()
        || image.getHeight() != sourceMask.getHeight())
      throw new IOException("Um par imagem/máscara do workspace está inválido.");
    byte[][] labels = new byte[image.getHeight()][image.getWidth()];
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) {
        int value = sourceMask.getRaster().getSample(x, y, 0);
        if (sample.pseudo()) {
          if (value != 0 && value != 1 && value != IGNORE)
            throw new IOException("Máscara pseudo contém valores inválidos.");
          labels[y][x] = (byte) value;
        } else labels[y][x] = (byte) (value == 0 ? 0 : 1);
      }
    return new Loaded(image, labels);
  }

  private static List<Map<String, Object>> trainNative(
      List<Sample> samples, Config c, int epochs, String stage, Path initial, Path output)
      throws IOException {
    Engine engine = Engine.getEngine("PyTorch");
    engine.setRandomSeed(c.seed());
    try (NDManager manager = engine.newBaseManager(Device.cpu())) {
      SmallUnet model;
      if (initial == null) {
        model = new SmallUnet(manager, c.baseChannels(), null);
      } else {
        var checkpoint = SegmentationModel.read(initial, false);
        if (checkpoint.channels() != c.baseChannels())
          throw new TrainingFailure("Ajuste --base-channels aos pesos do checkpoint inicial.");
        model = checkpoint.build(manager, true);
      }
      TorchAdamW optimizer = new TorchAdamW(model.parameters(), c.learningRate(), 1e-4);
      float positiveWeight = positiveWeight(samples);
      List<Map<String, Object>> history = new ArrayList<>();
      List<Sample> shuffled = new ArrayList<>(samples);
      for (int epoch = 0; epoch < epochs; epoch++) {
        java.util.Collections.shuffle(
            shuffled, new java.util.Random(c.seed() + 0x9e3779b97f4a7c15L * epoch));
        double sumLoss = 0;
        int batches = 0;
        for (int from = 0; from < shuffled.size(); from += c.batchSize()) {
          int n = Math.min(c.batchSize(), shuffled.size() - from),
              plane = c.imageSize() * c.imageSize();
          float[] images = new float[n * 3 * plane],
              labels = new float[n * plane],
              weights = new float[n];
          for (int b = 0; b < n; b++) {
            Sample sample = shuffled.get(from + b);
            Loaded loaded = load(sample);
            var augmented =
                SynchronizedAugmentation.augment(
                    loaded.image(),
                    loaded.labels(),
                    new SplittableRandom(
                        c.seed() ^ ((long) epoch << 32) ^ sample.item().id().hashCode()),
                    false);
            TrainingImages.Frame frame =
                TrainingImages.placeImage(augmented.image(), c.imageSize(), images, b * 3 * plane);
            fillMask(augmented.mask(), frame, b, c.imageSize(), labels);
            weights[b] = (float) sample.weight();
          }
          try (var step = manager.newSubManager()) {
            NDArray x = step.create(images, new Shape(n, 3, c.imageSize(), c.imageSize()));
            NDArray y = step.create(labels, new Shape(n, c.imageSize(), c.imageSize()));
            NDArray sampleWeights = step.create(weights, new Shape(n));
            float lossValue;
            try (var collector = engine.newGradientCollector()) {
              NDArray logits = model.forward(x);
              NDArray loss = binaryLoss(logits, y, sampleWeights, positiveWeight);
              lossValue = loss.getFloat();
              collector.backward(loss);
            }
            if (!Float.isFinite(lossValue))
              throw new TrainingFailure("A perda binária deixou de ser finita.");
            clip(model.parameters(), 1.0);
            optimizer.step(model.parameters());
            sumLoss += lossValue;
            batches++;
          }
        }
        float meanLoss = (float) (sumLoss / Math.max(1, batches));
        double nextRate = c.learningRate() * (1 + Math.cos(Math.PI * (epoch + 1) / epochs)) / 2;
        optimizer.setLearningRate(nextRate);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("epoch", epoch);
        row.put("training_loss", meanLoss);
        row.put("learning_rate", nextRate);
        history.add(row);
        var state =
            checkpoint(model, c, stage, epochs, epoch, samples, optimizer, meanLoss, history);
        GuidedFiles.write(output, true, temp -> TorchCheckpointFile.write(temp, state));
      }
      return List.copyOf(history);
    }
  }

  static NDArray binaryLoss(
      NDArray logits, NDArray targets, NDArray sampleWeights, float positiveWeight) {
    long batch = targets.getShape().get(0),
        pixels = targets.getShape().get(1) * targets.getShape().get(2);
    NDArray flatLogits = logits.reshape(batch, pixels);
    NDArray p = Activation.sigmoid(flatLogits);
    NDArray y = targets.reshape(batch, pixels);
    NDArray valid = y.neq(IGNORE).toType(ai.djl.ndarray.types.DataType.FLOAT32, false);
    NDArray safe = y.eq(1).toType(ai.djl.ndarray.types.DataType.FLOAT32, false);
    NDArray positiveLoss = stableSoftplus(flatLogits.neg()).mul(safe).mul(positiveWeight);
    NDArray negativeLoss = stableSoftplus(flatLogits).mul(safe.neg().add(1f));
    NDArray bce = positiveLoss.add(negativeLoss);
    NDArray counts = valid.sum(new int[] {1}, false).maximum(1f);
    NDArray bceSample = bce.mul(valid).sum(new int[] {1}, false).div(counts);
    NDArray probability = p.mul(valid), target = safe.mul(valid);
    NDArray intersection = probability.mul(target).sum(new int[] {1}, false);
    NDArray denominator =
        probability.sum(new int[] {1}, false).add(target.sum(new int[] {1}, false));
    NDArray dice = denominator.add(1f).sub(intersection.mul(2f).add(1f)).div(denominator.add(1f));
    NDArray effective =
        sampleWeights.mul(
            valid
                .sum(new int[] {1}, false)
                .gt(0)
                .toType(ai.djl.ndarray.types.DataType.FLOAT32, false));
    return bceSample
        .mul(.5f)
        .add(dice.mul(.5f))
        .mul(effective)
        .sum()
        .div(effective.sum().maximum(1e-6f));
  }

  static NDArray stableSoftplus(NDArray value) {
    NDArray magnitude = value.abs();
    NDArray tail = magnitude.neg().exp().add(1f).log();
    // At zero this symmetric form preserves the derivative of softplus (1/2).
    return value.mul(.5f).add(magnitude.mul(.5f)).add(tail);
  }

  private static float positiveWeight(List<Sample> samples) throws IOException {
    long positive = 0, negative = 0;
    for (Sample sample : samples)
      if (!sample.pseudo()) {
        Loaded loaded = load(sample);
        for (byte[] row : loaded.labels())
          for (byte value : row) {
            if (value == 0) negative++;
            else positive++;
          }
      }
    if (positive == 0)
      throw new IllegalArgumentException("Máscaras humanas aprovadas não contêm pixels de ferida.");
    return (float) Math.clamp((double) negative / positive, .25, 20.0);
  }

  private static void fillMask(
      byte[][] labels, TrainingImages.Frame frame, int batch, int size, float[] targets) {
    int sourceHeight = labels.length, sourceWidth = labels[0].length, plane = size * size;
    for (int y = 0; y < frame.height(); y++) {
      int sourceY = (int) ((y + .5) * sourceHeight / frame.height());
      for (int x = 0; x < frame.width(); x++) {
        int sourceX = (int) ((x + .5) * sourceWidth / frame.width());
        int target = (y + frame.top()) * size + x + frame.left();
        targets[batch * plane + target] = labels[sourceY][sourceX] & 255;
      }
    }
  }

  private static void clip(Map<String, NDArray> parameters, double max) {
    double square = 0;
    for (NDArray parameter : parameters.values())
      try (NDArray gradient = parameter.getGradient();
          NDArray norm = gradient.square().sum()) {
        square += norm.getFloat();
      }
    double norm = Math.sqrt(square);
    if (!Double.isFinite(norm)) throw new TrainingFailure("Gradiente inválido durante o treino.");
    if (norm > max)
      for (NDArray parameter : parameters.values())
        try (NDArray gradient = parameter.getGradient()) {
          gradient.muli((float) (max / (norm + 1e-6)));
        }
  }

  private static Map<String, Object> checkpoint(
      SmallUnet model,
      Config c,
      String stage,
      int epochs,
      int epoch,
      List<Sample> samples,
      TorchAdamW optimizer,
      float loss,
      List<Map<String, Object>> history) {
    var weights = new LinkedHashMap<String, Object>();
    model.parameters().forEach((name, tensor) -> weights.put(name, TorchAdamW.tensor(tensor)));
    var args = new LinkedHashMap<String, Object>();
    args.put("image_size", c.imageSize());
    args.put("seed", c.seed());
    args.put("learning_rate", c.learningRate());
    var state = new LinkedHashMap<String, Object>();
    state.put("schema_version", "1.0");
    state.put("architecture", SmallUnet.ARCHITECTURE);
    state.put("model_architecture", SmallUnet.ARCHITECTURE);
    state.put("model_state_dict", weights);
    state.put("base_channels", c.baseChannels());
    state.put("epoch", epoch);
    state.put("stage", stage);
    state.put("model_version", "binary-" + stage + "-epoch-" + (epoch + 1));
    state.put("training_args", args);
    state.put("human_samples", samples.stream().filter(s -> !s.pseudo()).count());
    state.put("pseudo_samples", samples.stream().filter(Sample::pseudo).count());
    state.put("pseudo_label_weight", c.pseudoLabelWeight());
    state.put("training_loss", loss);
    state.put("history", new ArrayList<>(history));
    state.put("optimizer_state_dict", optimizerState(optimizer, c));
    state.put(
        "scheduler_state_dict",
        Map.of(
            "T_max",
            epochs,
            "eta_min",
            0.0,
            "last_epoch",
            epoch + 1,
            "base_lrs",
            List.of(c.learningRate()),
            "_last_lr",
            List.of(optimizer.learningRate()),
            "_step_count",
            epoch + 2,
            "_is_initial",
            false,
            "_get_lr_called_within_step",
            false));
    state.put("validation_used", false);
    state.put("test_set_used", false);
    state.put("clinical_status", STATUS);
    state.put("license_scope", "private_internal_research_only");
    return state;
  }

  public static Map<String, Object> generate(
      GuidedWorkspace workspace, Path checkpoint, Config config) throws IOException {
    return GuidedPseudoLabels.generate(workspace, checkpoint, config);
  }

  public static Map<String, Object> suggest(
      GuidedWorkspace workspace, Path checkpoint, Config config, int count) throws IOException {
    return GuidedPseudoLabels.suggest(workspace, checkpoint, config, count);
  }

  public static float[][] predict(Path checkpoint, BufferedImage image) throws IOException {
    try (var predictor = GuidedPredictor.open(checkpoint)) {
      return predictor.predict(image);
    }
  }

  private static Map<String, Object> optimizerState(TorchAdamW optimizer, Config c) {
    var states = new LinkedHashMap<Integer, Object>();
    var ids = new ArrayList<Integer>();
    var names = new ArrayList<String>();
    for (var entry : optimizer.snapshot().entrySet()) {
      int id = ids.size();
      ids.add(id);
      names.add(entry.getKey());
      states.put(
          id,
          Map.of(
              "step",
              new TorchPickle.Tensor(new long[0], new float[] {optimizer.steps()}),
              "exp_avg",
              entry.getValue().first(),
              "exp_avg_sq",
              entry.getValue().second()));
    }
    var group = new LinkedHashMap<String, Object>();
    group.put("lr", optimizer.learningRate());
    group.put("betas", new TorchPickle.Tuple(List.of(.9, .999)));
    group.put("eps", 1e-8);
    group.put("weight_decay", 1e-4);
    group.put("amsgrad", false);
    group.put("maximize", false);
    group.put("foreach", null);
    group.put("capturable", false);
    group.put("differentiable", false);
    group.put("fused", null);
    group.put("decoupled_weight_decay", true);
    group.put("params", ids);
    group.put("param_names", names);
    return Map.of("state", states, "param_groups", List.of(group));
  }

  private record Sample(GuidedWorkspace.Item item, Path mask, boolean pseudo, double weight) {}

  private record Loaded(BufferedImage image, byte[][] labels) {}
}
