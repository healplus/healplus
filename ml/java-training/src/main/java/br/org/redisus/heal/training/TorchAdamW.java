package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import java.util.LinkedHashMap;
import java.util.Map;

/** AdamW with PyTorch's placement of epsilon after bias correction. */
final class TorchAdamW {
  private static final double BETA1 = 0.9;
  private static final double BETA2 = 0.999;
  private static final float EPSILON = 1e-8f;
  private static final double WEIGHT_DECAY = 0.01;

  private final Map<String, Moment> state = new LinkedHashMap<>();
  private final double learningRate;
  private int steps;

  TorchAdamW(Map<String, NDArray> parameters, double learningRate) {
    this.learningRate = learningRate;
    parameters.forEach((name, parameter) -> state.put(name, new Moment(parameter.zerosLike(), parameter.zerosLike())));
  }

  void step(Map<String, NDArray> parameters) {
    steps++;
    double correction1 = 1 - Math.pow(BETA1, steps);
    double correction2 = Math.sqrt(1 - Math.pow(BETA2, steps));
    parameters.forEach((name, parameter) -> {
      Moment moment = state.get(name);
      try (NDArray weight = parameter.stopGradient();
          NDArray gradient = parameter.getGradient();
          NDArray delta = gradient.sub(moment.first()).muli((float) (1 - BETA1));
          NDArray squared = gradient.square().muli((float) (1 - BETA2))) {
        moment.first().addi(delta);
        moment.second().muli((float) BETA2).addi(squared);
        try (NDArray denom = moment.second().sqrt().divi((float) correction2).addi(EPSILON);
            NDArray update = moment.first().div(denom).muli((float) (learningRate / correction1))) {
          weight.muli((float) (1 - learningRate * WEIGHT_DECAY)).subi(update);
        }
        gradient.muli(0);
      }
    });
  }

  private record Moment(NDArray first, NDArray second) {}
}
