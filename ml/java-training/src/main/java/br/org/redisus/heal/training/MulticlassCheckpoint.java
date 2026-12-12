package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** PyTorch-compatible checkpoint serialization and strict Java resume validation. */
final class MulticlassCheckpoint {
  static final String BEST = "best_multiclass_unet.pt";
  static final String LAST = "last_multiclass_unet.pt";
  private static final String ARCHITECTURE = "compact_groupnorm_unet";

  private MulticlassCheckpoint() {}

  static Map<String, Object> create(
      MulticlassOptions c,
      MulticlassDatasetAccess.Prepared data,
      float[] weights,
      MulticlassUnet model,
      TorchAdamW optimizer,
      int epoch,
      int bestEpoch,
      double bestScore,
      int stale,
      List<Map<String, Object>> history,
      double nextRate,
      String trainFingerprint,
      String validationFingerprint,
      String taxonomyFingerprint) {
    var state = new LinkedHashMap<String, Object>();
    state.put("schema_version", "1.0");
    state.put("model_architecture", ARCHITECTURE);
    state.put("model_state_dict", ManifestCheckpoint.modelState(model.parameters()));
    state.put("optimizer_state_dict", optimizerState(optimizer, nextRate, c.weightDecay()));
    state.put(
        "scheduler_state_dict",
        Map.of(
            "T_max",
            c.epochs(),
            "eta_min",
            0.0,
            "last_epoch",
            epoch + 1,
            "base_lrs",
            List.of(c.learningRate()),
            "_last_lr",
            List.of(nextRate),
            "_step_count",
            epoch + 2,
            "_is_initial",
            false,
            "_get_lr_called_within_step",
            false));
    state.put("epoch", epoch);
    state.put("best_epoch", bestEpoch);
    state.put("best_score", bestScore);
    state.put("epochs_without_improvement", stale);
    state.put("history", TrainingCli.JSON.convertValue(history, List.class));
    state.put("config", c.trainingArgs());
    var savedWeights = new ArrayList<Float>();
    for (float weight : weights) savedWeights.add(weight);
    state.put("taxonomy_version", data.taxonomyVersion());
    state.put("class_weights", savedWeights);
    state.put("class_names", classNames(data.classNames()));
    state.put("classes", data.classes());
    state.put("ignore_index", data.ignoreIndex());
    state.put("research_only", true);
    state.put("train_fingerprint", trainFingerprint);
    state.put("validation_fingerprint", validationFingerprint);
    state.put("taxonomy_fingerprint", taxonomyFingerprint);
    return state;
  }

  static void save(Path target, Map<String, Object> state) throws IOException {
    atomic(target, path -> TorchCheckpointFile.write(path, state));
  }

  static Map<String, String> classNames(List<String> classes) {
    var names = new LinkedHashMap<String, String>();
    for (int index = 0; index < classes.size(); index++)
      names.put(Integer.toString(index), classes.get(index));
    return names;
  }

  static String fileFingerprint(Path path) throws IOException {
    try {
      var digest = java.security.MessageDigest.getInstance("SHA-256");
      try (var input = Files.newInputStream(path)) {
        byte[] block = new byte[64 * 1024];
        int read;
        while ((read = input.read(block)) >= 0) digest.update(block, 0, read);
      }
      return java.util.HexFormat.of().formatHex(digest.digest());
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static String fingerprint(List<MulticlassDatasetAccess.Sample> samples) throws IOException {
    try {
      var digest = java.security.MessageDigest.getInstance("SHA-256");
      for (var sample : samples) {
        update(digest, sample.sampleId());
        update(digest, sample.patientToken());
        update(digest, sample.lesionToken());
        for (Path path : List.of(sample.image(), sample.mask())) {
          long length = Files.size(path);
          digest.update(java.nio.ByteBuffer.allocate(Long.BYTES).putLong(length).array());
          try (var input = Files.newInputStream(path)) {
            byte[] block = new byte[64 * 1024];
            int read;
            while ((read = input.read(block)) >= 0) digest.update(block, 0, read);
          }
        }
      }
      return java.util.HexFormat.of().formatHex(digest.digest());
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static void update(java.security.MessageDigest digest, String value) {
    byte[] bytes = (value == null ? "" : value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
    digest.update(bytes);
  }

  private static Map<String, Object> optimizerState(TorchAdamW optimizer, double lr, double decay) {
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
    group.put("lr", lr);
    group.put("betas", new TorchPickle.Tuple(List.of(.9, .999)));
    group.put("eps", 1e-8);
    group.put("weight_decay", decay);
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

  private static void atomic(Path target, Writer writer) throws IOException {
    Path temporary = Files.createTempFile(target.getParent(), ".multiclass-", ".part");
    try {
      writer.write(temporary);
      Files.move(
          temporary,
          target,
          java.nio.file.StandardCopyOption.ATOMIC_MOVE,
          java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  @FunctionalInterface
  private interface Writer {
    void write(Path path) throws IOException;
  }

  record Resume(
      int epoch,
      int bestEpoch,
      double bestScore,
      int stale,
      int optimizerSteps,
      Map<String, float[]> weights,
      Map<String, TorchAdamW.Slot> moments,
      List<Map<String, Object>> history,
      Map<String, TorchPickle.Tensor> tensors,
      Map<?, ?> config,
      String taxonomy,
      String trainFingerprint,
      String validationFingerprint,
      String taxonomyFingerprint,
      int ignoreIndex,
      Map<?, ?> classNames,
      double nextLearningRate) {

    static Resume read(Path path, int classes) throws IOException {
      Map<?, ?> root = TorchCheckpointFile.read(path);
      if (!ARCHITECTURE.equals(root.get("model_architecture"))
          || intValue(root.get("classes")) != classes)
        throw new IOException("Checkpoint de arquitetura ou número de classes diferente.");
      Map<?, ?> rawModel = map(root.get("model_state_dict"));
      var weights = new LinkedHashMap<String, float[]>();
      var tensors = new LinkedHashMap<String, TorchPickle.Tensor>();
      rawModel.forEach(
          (key, value) -> {
            if (key instanceof String name && value instanceof TorchPickle.Tensor tensor) {
              weights.put(name, tensor.values());
              tensors.put(name, tensor);
            }
          });
      Map<?, ?> optimizer = map(root.get("optimizer_state_dict"));
      List<?> groups = list(optimizer.get("param_groups"));
      if (groups.size() != 1) throw new IOException("Checkpoint AdamW inválido.");
      Map<?, ?> group = map(groups.getFirst());
      if (number(group.get("weight_decay")) < 0 || number(group.get("eps")) != 1e-8)
        throw new IOException("Configuração AdamW incompatível.");
      List<?> ids = list(group.get("params"));
      Map<?, ?> states = map(optimizer.get("state"));
      var moments = new LinkedHashMap<String, TorchAdamW.Slot>();
      int steps = -1;
      List<String> names = new ArrayList<>(weights.keySet());
      if (ids.size() != names.size()
          || states.size() != names.size()
          || (group.containsKey("param_names") && !names.equals(list(group.get("param_names")))))
        throw new IOException("Checkpoint AdamW não corresponde aos parâmetros do modelo.");
      for (int i = 0; i < names.size(); i++) {
        Map<?, ?> slot = map(states.get(ids.get(i)));
        TorchPickle.Tensor step = tensor(slot.get("step"));
        if (step.shape().length != 0 || step.values().length != 1)
          throw new IOException("Contador AdamW inválido.");
        int current = intValue(step.values()[0]);
        if (steps >= 0 && steps != current) throw new IOException("Passos AdamW inconsistentes.");
        steps = current;
        moments.put(
            names.get(i),
            new TorchAdamW.Slot(tensor(slot.get("exp_avg")), tensor(slot.get("exp_avg_sq"))));
      }
      var history = new ArrayList<Map<String, Object>>();
      for (Object row : list(root.get("history"))) {
        var copy = new LinkedHashMap<String, Object>();
        for (var entry : map(row).entrySet())
          if (entry.getKey() instanceof String key) copy.put(key, entry.getValue());
        history.add(copy);
      }
      int epoch = intValue(root.get("epoch")),
          bestEpoch = intValue(root.get("best_epoch")),
          stale = intValue(root.get("epochs_without_improvement"));
      if (epoch < 0
          || bestEpoch < 0
          || bestEpoch > epoch
          || stale != epoch - bestEpoch
          || steps < 1)
        throw new IOException("Época ou estado de otimização inválido no checkpoint.");
      Map<?, ?> config = map(root.get("config"));
      Map<?, ?> scheduler = map(root.get("scheduler_state_dict"));
      if (intValue(scheduler.get("T_max")) != intValue(config.get("epochs"))
          || intValue(scheduler.get("last_epoch")) != epoch + 1)
        throw new IOException("Scheduler diverge da época salva.");
      return new Resume(
          epoch,
          bestEpoch,
          number(root.get("best_score")),
          stale,
          steps,
          weights,
          moments,
          history,
          tensors,
          config,
          String.valueOf(root.get("taxonomy_version")),
          String.valueOf(root.get("train_fingerprint")),
          String.valueOf(root.get("validation_fingerprint")),
          String.valueOf(root.get("taxonomy_fingerprint")),
          intValue(root.get("ignore_index")),
          map(root.get("class_names")),
          number(group.get("lr")));
    }

    void verify(
        MulticlassOptions c,
        MulticlassDatasetAccess.Prepared data,
        float[] classWeights,
        String currentTrainFingerprint,
        String currentValidationFingerprint,
        String currentTaxonomyFingerprint)
        throws IOException {
      if (epoch + 1 >= c.epochs())
        throw new IOException("Épocas solicitadas precisam exceder o checkpoint.");
      if (!taxonomy.equals(data.taxonomyVersion())
          || !trainFingerprint.equals(currentTrainFingerprint)
          || !validationFingerprint.equals(currentValidationFingerprint))
        throw new IOException("Taxonomia ou dados mudaram desde o checkpoint.");
      if (!taxonomyFingerprint.equals(currentTaxonomyFingerprint)
          || ignoreIndex != data.ignoreIndex()
          || !classNames.equals(MulticlassCheckpoint.classNames(data.classNames())))
        throw new IOException("Definição da taxonomia diverge do checkpoint.");
      for (var entry : c.trainingArgs().entrySet())
        if (!entry.getValue().equals(config.get(entry.getKey())))
          throw new IOException("Opções divergem do checkpoint: " + entry.getKey());
      double expectedRate =
          c.learningRate() * (1 + Math.cos(Math.PI * (epoch + 1) / c.epochs())) / 2;
      if (Math.abs(nextLearningRate - expectedRate) > 1e-12)
        throw new IOException("Taxa/scheduler diverge do checkpoint.");
      Object raw = TorchCheckpointFile.read(c.output().resolve(LAST)).get("class_weights");
      if (!(raw instanceof List<?> saved) || saved.size() != classWeights.length)
        throw new IOException("Pesos de classe divergentes do checkpoint.");
      for (int i = 0; i < classWeights.length; i++)
        if (!(saved.get(i) instanceof Number number) || number.floatValue() != classWeights[i])
          throw new IOException("Pesos de classe divergentes do checkpoint.");
    }

    void verifyModel(Map<String, NDArray> model) throws IOException {
      if (!model.keySet().equals(weights.keySet()))
        throw new IOException("Pesos de modelo incompatíveis.");
      for (var entry : model.entrySet())
        if (!Arrays.equals(
            entry.getValue().getShape().getShape(), tensors.get(entry.getKey()).shape()))
          throw new IOException("Formato de pesos incompatível.");
    }
  }

  private static TorchPickle.Tensor tensor(Object value) throws IOException {
    if (!(value instanceof TorchPickle.Tensor tensor)) throw new IOException("Tensor ausente.");
    return tensor;
  }

  private static int intValue(Object value) throws IOException {
    if (value instanceof Integer integer) return integer;
    if (value instanceof Number number && number.intValue() == number.doubleValue())
      return number.intValue();
    throw new IOException("Checkpoint inválido.");
  }

  private static double number(Object value) throws IOException {
    if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue()))
      throw new IOException("Checkpoint inválido.");
    return number.doubleValue();
  }

  private static Map<?, ?> map(Object value) throws IOException {
    if (!(value instanceof Map<?, ?> map)) throw new IOException("Checkpoint inválido.");
    return map;
  }

  private static List<?> list(Object value) throws IOException {
    if (!(value instanceof List<?> list)) throw new IOException("Checkpoint inválido.");
    return list;
  }
}
