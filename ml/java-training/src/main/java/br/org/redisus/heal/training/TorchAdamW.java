package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import java.util.LinkedHashMap;
import java.util.Map;

/** AdamW with PyTorch's placement of epsilon after bias correction. */
final class TorchAdamW {
  private static final double BETA1 = 0.9;
  private static final double BETA2 = 0.999;
  private static final float EPSILON = 1e-8f;

  private final Map<String, Moment> state = new LinkedHashMap<>();
  private double learningRate;
  private final double weightDecay;
  private int steps;

  TorchAdamW(Map<String, NDArray> parameters, double learningRate) {
    this(parameters, learningRate, 0.01);
  }

  TorchAdamW(Map<String, NDArray> parameters, double learningRate, double weightDecay) {
    if (!Double.isFinite(learningRate)
        || learningRate <= 0
        || !Double.isFinite(weightDecay)
        || weightDecay < 0) throw new IllegalArgumentException("Parâmetros AdamW inválidos.");
    this.learningRate = learningRate;
    this.weightDecay = weightDecay;
    parameters.forEach(
        (name, parameter) ->
            state.put(name, new Moment(parameter.zerosLike(), parameter.zerosLike())));
  }

  void restore(int previousSteps, Map<String, Slot> slots) {
    if (previousSteps < 1 || !state.keySet().equals(slots.keySet())) {
      throw new IllegalArgumentException("O estado do AdamW não corresponde ao modelo.");
    }
    state.forEach(
        (name, pair) -> {
          Slot saved = slots.get(name);
          restoreMoment(pair.first(), saved.first());
          restoreMoment(pair.second(), saved.second());
        });
    steps = previousSteps;
  }

  private static void restoreMoment(NDArray target, TorchPickle.Tensor saved) {
    if (!java.util.Arrays.equals(target.getShape().getShape(), saved.shape())) {
      throw new IllegalArgumentException("Um momento do AdamW tem formato incompatível.");
    }
    TrainingExperiment.requireFinite(saved.values());
    target.set(saved.values());
  }

  void setLearningRate(double rate) {
    learningRate = rate;
  }

  double learningRate() {
    return learningRate;
  }

  int steps() {
    return steps;
  }

  Map<String, Slot> snapshot() {
    var result = new LinkedHashMap<String, Slot>();
    state.forEach(
        (name, moment) ->
            result.put(name, new Slot(tensor(moment.first()), tensor(moment.second()))));
    return result;
  }

  static TorchPickle.Tensor tensor(NDArray array) {
    float[] values = array.toFloatArray();
    TrainingExperiment.requireFinite(values);
    return new TorchPickle.Tensor(array.getShape().getShape(), values);
  }

  void step(Map<String, NDArray> parameters) {
    steps++;
    double correction1 = 1 - Math.pow(BETA1, steps);
    double correction2 = Math.sqrt(1 - Math.pow(BETA2, steps));
    parameters.forEach(
        (name, parameter) -> {
          Moment moment = state.get(name);
          try (NDArray weight = parameter.stopGradient();
              NDArray gradient = parameter.getGradient();
              NDArray delta = gradient.sub(moment.first()).muli((float) (1 - BETA1));
              NDArray squared = gradient.square().muli((float) (1 - BETA2))) {
            moment.first().addi(delta);
            moment.second().muli((float) BETA2).addi(squared);
            try (NDArray denom = moment.second().sqrt().divi((float) correction2).addi(EPSILON);
                NDArray update =
                    moment.first().div(denom).muli((float) (learningRate / correction1))) {
              weight.muli((float) (1 - learningRate * weightDecay)).subi(update);
            }
            gradient.muli(0);
          }
        });
  }

  private record Moment(NDArray first, NDArray second) {}

  record Slot(TorchPickle.Tensor first, TorchPickle.Tensor second) {}
}
