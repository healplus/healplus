package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.types.DataType;

/** Differentiable PyTorch-compatible losses for NCHW class logits and NHW integer masks. */
final class MulticlassLoss {
  enum Name {
    CROSS_ENTROPY_DICE,
    FOCAL_DICE,
    FOCAL_TVERSKY
  }

  private final int classes;
  private final int ignoreIndex;
  private final Name name;
  private final float[] weights;
  private final float diceWeight;

  MulticlassLoss(int classes, int ignoreIndex, Name name, float[] classWeights, float diceWeight) {
    if (classes < 2
        || name == null
        || !Float.isFinite(diceWeight)
        || diceWeight < 0
        || diceWeight > 1)
      throw new IllegalArgumentException("Configuração da perda multiclasses inválida.");
    if (classWeights != null && classWeights.length != classes)
      throw new IllegalArgumentException("Pesos precisam corresponder às classes.");
    this.classes = classes;
    this.ignoreIndex = ignoreIndex;
    this.name = name;
    this.diceWeight = diceWeight;
    this.weights = classWeights == null ? new float[classes] : classWeights.clone();
    if (classWeights == null) java.util.Arrays.fill(this.weights, 1f);
    float sum = 0;
    for (float w : this.weights) {
      if (!Float.isFinite(w) || w < 0) throw new IllegalArgumentException("Peso inválido.");
      sum += w;
    }
    if (!(sum > 0)) throw new IllegalArgumentException("A soma dos pesos deve ser positiva.");
  }

  NDArray forward(NDArray logits, NDArray targets) {
    long n = logits.getShape().get(0), h = logits.getShape().get(2), w = logits.getShape().get(3);
    if (logits.getShape().dimension() != 4
        || logits.getShape().get(1) != classes
        || targets.size() != n * h * w)
      throw new IllegalArgumentException("Dimensões logits/máscara inválidas.");
    NDArray labels = targets.reshape(n, 1, h, w);
    NDArray valid = labels.neq(ignoreIndex).toType(DataType.FLOAT32, false);
    NDArray safe = labels.mul(valid).toType(DataType.INT64, false);
    NDArray probabilities = logits.softmax(1);
    NDArray logProbabilities = logits.logSoftmax(1);
    NDArray totalValid = valid.sum();
    NDArray primary = logits.getManager().zeros(new ai.djl.ndarray.types.Shape(1));
    NDArray ceDenominator = logits.getManager().zeros(new ai.djl.ndarray.types.Shape(1));
    NDArray diceWeighted = logits.getManager().zeros(new ai.djl.ndarray.types.Shape(1));
    NDArray tverskyWeighted = logits.getManager().zeros(new ai.djl.ndarray.types.Shape(1));
    NDArray normalizedWeightSum = logits.getManager().zeros(new ai.djl.ndarray.types.Shape(1));
    for (int c = 0; c < classes; c++) {
      NDArray truth = safe.eq(c).toType(DataType.FLOAT32, false).mul(valid);
      NDArray p = probabilities.get(":," + c + ",:,:").reshape(n, 1, h, w).mul(valid);
      NDArray logp = logProbabilities.get(":," + c + ",:,:").reshape(n, 1, h, w);
      NDArray tp = p.mul(truth).sum();
      NDArray probabilityMass = p.sum();
      NDArray targetMass = truth.sum();
      NDArray classDice = tp.mul(2).add(1).div(probabilityMass.add(targetMass).add(1));
      NDArray classWeight = logits.getManager().create(weights[c]);
      diceWeighted = diceWeighted.add(classDice.mul(classWeight));
      NDArray fp = p.mul(valid.sub(truth)).sum();
      NDArray fn = valid.sub(p).mul(truth).sum();
      NDArray tversky = tp.add(1).div(tp.add(fp.mul(.3f)).add(fn.mul(.7f)).add(1));
      tverskyWeighted = tverskyWeighted.add(tversky.neg().add(1).pow(1.33).mul(classWeight));
      normalizedWeightSum = normalizedWeightSum.add(classWeight);
      NDArray classPixels = truth.sum();
      NDArray selectedNll = logp.neg().mul(truth).sum();
      if (name == Name.CROSS_ENTROPY_DICE) {
        primary = primary.add(selectedNll.mul(classWeight));
        ceDenominator = ceDenominator.add(classPixels.mul(classWeight));
      } else if (name == Name.FOCAL_DICE) {
        NDArray focal = logp.neg().mul(logp.exp().neg().add(1).pow(2)).mul(truth).mul(classWeight);
        primary = primary.add(focal.sum());
      }
    }
    NDArray zero = logits.sum().mul(0);
    if (totalValid.getFloat() == 0) return zero;
    if (name == Name.FOCAL_TVERSKY) return tverskyWeighted.div(normalizedWeightSum);
    NDArray diceLoss = diceWeighted.div(normalizedWeightSum).neg().add(1);
    NDArray primaryLoss =
        name == Name.CROSS_ENTROPY_DICE ? primary.div(ceDenominator) : primary.div(totalValid);
    return primaryLoss.mul(1 - diceWeight).add(diceLoss.mul(diceWeight));
  }
}
