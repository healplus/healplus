package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

record ManifestCheckpoint(int epoch, int bestEpoch, double bestDice, int epochsWithoutImprovement,
    Map<String, TorchPickle.Tensor> tensors, int optimizerSteps, Map<String, TorchAdamW.Slot> moments,
    double nextLearningRate, Schedule schedule, String trainFingerprint, String validationFingerprint,
    Map<?, ?> arguments, List<?> history, Map<?, ?> datasetProvenance) {

  static ManifestCheckpoint load(Path path, int channels) throws IOException {
    Map<?, ?> root = TorchCheckpointFile.read(path);
    if (!SmallUnet.ARCHITECTURE.equals(root.get("architecture"))
        || integer(root.get("base_channels")) != channels) {
      throw new IOException("O checkpoint é de outra arquitetura ou largura de canais.");
    }
    var tensors = new LinkedHashMap<String, TorchPickle.Tensor>();
    for (var entry : map(root.get("model_state_dict")).entrySet()) {
      if (!(entry.getKey() instanceof String name)) {
        throw TorchPickle.invalid();
      }
      tensors.put(name, tensor(entry.getValue()));
    }

    var optimizer = map(root.get("optimizer_state_dict"));
    var groups = list(optimizer.get("param_groups"));
    if (groups.size() != 1) {
      throw TorchPickle.invalid();
    }
    var group = map(groups.getFirst());
    var betas = tuple(group.get("betas"));
    if (betas.size() != 2 || number(betas.get(0)) != 0.9 || number(betas.get(1)) != 0.999
        || number(group.get("eps")) != 1e-8 || number(group.get("weight_decay")) != 0.01
        || Boolean.TRUE.equals(group.get("amsgrad")) || Boolean.TRUE.equals(group.get("maximize"))) {
      throw new IOException("O checkpoint usa uma configuração de AdamW incompatível.");
    }
    double rate = number(group.get("lr"));
    if (rate < 0) {
      throw TorchPickle.invalid();
    }
    var ids = list(group.get("params"));
    var states = map(optimizer.get("state"));
    var names = new ArrayList<>(tensors.keySet());
    var slots = new LinkedHashMap<String, TorchAdamW.Slot>();
    if (ids.size() != names.size() || states.size() != names.size()) {
      throw TorchPickle.invalid();
    }
    if (group.containsKey("param_names") && !names.equals(list(group.get("param_names")))) {
      throw TorchPickle.invalid();
    }
    int steps = -1;
    var usedIds = new java.util.HashSet<Integer>();
    for (int i = 0; i < ids.size(); i++) {
      int id = integer(ids.get(i));
      if (!usedIds.add(id)) {
        throw TorchPickle.invalid();
      }
      var state = map(states.get(id));
      int current = step(state.get("step"));
      if (steps != -1 && steps != current) {
        throw TorchPickle.invalid();
      }
      steps = current;
      slots.put(names.get(i), new TorchAdamW.Slot(tensor(state.get("exp_avg")), tensor(state.get("exp_avg_sq"))));
    }

    int epoch = integer(root.get("epoch"));
    int bestEpoch = integer(root.get("best_epoch"));
    double bestDice = number(root.get("best_dice"));
    if (epoch < 1 || bestEpoch < 1 || bestEpoch > epoch || bestDice < 0 || bestDice > 1 || steps < 1) {
      throw TorchPickle.invalid();
    }
    int stale = root.containsKey("epochs_without_improvement") ? integer(root.get("epochs_without_improvement"))
        : epoch - bestEpoch;
    if (stale != epoch - bestEpoch) {
      throw TorchPickle.invalid();
    }
    Schedule schedule = Schedule.load(root.get("scheduler_state_dict"), epoch, rate);
    return new ManifestCheckpoint(epoch, bestEpoch, bestDice, stale, tensors, steps, slots, rate, schedule,
        optionalString(root.get("train_fingerprint")), optionalString(root.get("validation_fingerprint")),
        root.get("training_args") instanceof Map<?, ?> args ? args : Map.of(),
        root.containsKey("java_history") ? list(root.get("java_history")) : List.of(),
        root.containsKey("dataset_provenance") ? map(root.get("dataset_provenance")) : Map.of());
  }

  Map<String, float[]> weights() {
    var result = new LinkedHashMap<String, float[]>();
    tensors.forEach((key, tensor) -> result.put(key, tensor.values()));
    return result;
  }

  void verifyModel(Map<String, NDArray> model) throws IOException {
    if (!new ArrayList<>(model.keySet()).equals(new ArrayList<>(tensors.keySet()))) {
      throw TorchPickle.invalid();
    }
    for (var entry : model.entrySet()) {
      if (!Arrays.equals(entry.getValue().getShape().getShape(), tensors.get(entry.getKey()).shape())) {
        throw TorchPickle.invalid();
      }
      for (float value : moments.get(entry.getKey()).second().values()) {
        if (value < 0) {
          throw TorchPickle.invalid();
        }
      }
    }
  }

  static Map<String, Object> modelState(Map<String, NDArray> model) {
    var weights = new LinkedHashMap<String, Object>();
    model.forEach((key, array) -> weights.put(key, TorchAdamW.tensor(array)));
    return weights;
  }

  static Map<String, Object> optimizerState(TorchAdamW optimizer, double nextRate, Schedule schedule) {
    var states = new LinkedHashMap<Integer, Object>();
    var ids = new ArrayList<Integer>();
    var names = new ArrayList<String>();
    for (var entry : optimizer.snapshot().entrySet()) {
      int id = ids.size();
      ids.add(id);
      names.add(entry.getKey());
      states.put(id, Map.of("step", new TorchPickle.Tensor(new long[0], new float[] {optimizer.steps()}),
          "exp_avg", entry.getValue().first(), "exp_avg_sq", entry.getValue().second()));
    }
    var group = new LinkedHashMap<String, Object>();
    group.put("lr", nextRate);
    group.put("betas", new TorchPickle.Tuple(List.of(0.9, 0.999)));
    group.put("eps", 1e-8);
    group.put("weight_decay", 0.01);
    group.put("amsgrad", false);
    group.put("maximize", false);
    group.put("foreach", null);
    group.put("capturable", false);
    group.put("differentiable", false);
    group.put("fused", null);
    group.put("decoupled_weight_decay", true);
    group.put("params", ids);
    group.put("param_names", names);
    if (schedule != null) {
      group.put("initial_lr", schedule.baseRate());
    }
    return Map.of("state", states, "param_groups", List.of(group));
  }

  private static int step(Object value) throws IOException {
    if (value instanceof TorchPickle.Tensor scalar) {
      if (scalar.shape().length != 0 || scalar.values().length != 1) {
        throw TorchPickle.invalid();
      }
      float count = scalar.values()[0];
      if (count < 1 || count > 16_777_216 || count != Math.rint(count)) {
        throw TorchPickle.invalid();
      }
      return (int) count;
    }
    return integer(value);
  }

  static int integer(Object value) throws IOException {
    if (!(value instanceof Integer integer)) {
      throw TorchPickle.invalid();
    }
    return integer;
  }

  private static String optionalString(Object value) {
    return value instanceof String string ? string : null;
  }

  private static double number(Object value) throws IOException {
    if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
      throw TorchPickle.invalid();
    }
    return number.doubleValue();
  }

  private static Map<?, ?> map(Object value) throws IOException {
    if (!(value instanceof Map<?, ?> result)) {
      throw TorchPickle.invalid();
    }
    return result;
  }

  private static List<?> list(Object value) throws IOException {
    if (!(value instanceof List<?> result)) {
      throw TorchPickle.invalid();
    }
    return result;
  }

  private static List<?> tuple(Object value) throws IOException {
    if (!(value instanceof TorchPickle.Tuple result)) {
      throw TorchPickle.invalid();
    }
    return result.items();
  }

  private static TorchPickle.Tensor tensor(Object value) throws IOException {
    if (!(value instanceof TorchPickle.Tensor result)) {
      throw TorchPickle.invalid();
    }
    TrainingExperiment.requireFinite(result.values());
    return result;
  }

  record Schedule(int period, double baseRate) {
    double rate(int completedEpoch) {
      return baseRate * (1 + Math.cos(Math.PI * completedEpoch / period)) / 2;
    }

    static Schedule load(Object value, int epoch, double rate) throws IOException {
      if (value == null) {
        return null;
      }
      var state = map(value);
      var base = list(state.get("base_lrs"));
      var last = list(state.get("_last_lr"));
      int period = integer(state.get("T_max"));
      if (period < 1 || base.size() != 1 || last.size() != 1 || number(state.get("eta_min")) != 0
          || integer(state.get("last_epoch")) != epoch || number(last.getFirst()) != rate
          || number(base.getFirst()) <= 0) {
        throw TorchPickle.invalid();
      }
      return new Schedule(period, number(base.getFirst()));
    }

    Map<String, Object> save(int epoch) {
      return Map.of("T_max", period, "eta_min", 0.0, "base_lrs", List.of(baseRate), "last_epoch", epoch,
          "_step_count", epoch + 1, "_is_initial", false, "_get_lr_called_within_step", false,
          "_last_lr", List.of(rate(epoch)));
    }
  }
}
