package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import ai.djl.nn.convolutional.Conv2d;
import ai.djl.nn.pooling.Pool;
import java.util.LinkedHashMap;
import java.util.Map;

/** PyTorch layout of small_unet_gn_v2, including the original parameter names. */
final class SmallUnet {
  static final String ARCHITECTURE = "small_unet_gn_v2";
  private static final Shape ZERO = new Shape(0, 0);
  private static final Shape ONE = new Shape(1, 1);
  private static final Shape TWO = new Shape(2, 2);
  private final Map<String, NDArray> weights = new LinkedHashMap<>();
  private final NDManager manager;

  SmallUnet(NDManager manager, int baseChannels, Map<String, float[]> initial) {
    if (baseChannels < 1 || baseChannels > 32
        || (baseChannels != 1 && baseChannels != 2 && baseChannels != 4 && baseChannels % 8 != 0)) {
      throw new IllegalArgumentException("Os canais precisam ser compatíveis com o GroupNorm da U-Net.");
    }
    this.manager = manager;
    int c1 = baseChannels;
    int c2 = c1 * 2;
    int c3 = c1 * 4;
    int c4 = c1 * 8;
    blockParameters("enc1", 3, c1);
    blockParameters("enc2", c1, c2);
    blockParameters("enc3", c2, c3);
    blockParameters("bottleneck", c3, c4);
    upParameters("up3", c4, c3);
    blockParameters("dec3", c3 * 2, c3);
    upParameters("up2", c3, c2);
    blockParameters("dec2", c2 * 2, c2);
    upParameters("up1", c2, c1);
    blockParameters("dec1", c1 * 2, c1);
    uniform("head.weight", new Shape(1, c1, 1, 1), c1);
    uniform("head.bias", new Shape(1), c1);
    if (initial != null) {
      load(initial);
    }
    weights.values().forEach(parameter -> parameter.setRequiresGradient(true));
  }

  private void blockParameters(String name, int in, int out) {
    String block = name + ".block.";
    uniform(block + "0.weight", new Shape(out, in, 3, 3), in * 9);
    normalizationParameters(block + "1", out);
    uniform(block + "3.weight", new Shape(out, out, 3, 3), out * 9);
    normalizationParameters(block + "4", out);
  }

  private void upParameters(String name, int in, int out) {
    uniform(name + ".weight", new Shape(in, out, 2, 2), out * 4);
    uniform(name + ".bias", new Shape(out), out * 4);
  }

  private void normalizationParameters(String name, int channels) {
    weights.put(name + ".weight", manager.ones(new Shape(channels)));
    weights.put(name + ".bias", manager.zeros(new Shape(channels)));
  }

  private void uniform(String name, Shape shape, int fanIn) {
    float limit = (float) (1 / Math.sqrt(fanIn));
    weights.put(name, manager.randomUniform(-limit, limit, shape));
  }

  private void load(Map<String, float[]> initial) {
    if (!initial.keySet().equals(weights.keySet())) {
      throw new IllegalArgumentException("Os parâmetros iniciais não correspondem à arquitetura registrada.");
    }
    weights.forEach((key, parameter) -> {
      float[] values = initial.get(key);
      if (values == null || values.length != parameter.size()) {
        throw new IllegalArgumentException("Um parâmetro inicial tem dimensões incompatíveis.");
      }
      TrainingExperiment.requireFinite(values);
      parameter.set(values);
    });
  }

  NDArray forward(NDArray image) {
    NDArray enc1 = block("enc1", image);
    NDArray enc2 = block("enc2", pool(enc1));
    NDArray enc3 = block("enc3", pool(enc2));
    NDArray center = block("bottleneck", pool(enc3));
    NDArray dec3 = block("dec3", up("up3", center).concat(enc3, 1));
    NDArray dec2 = block("dec2", up("up2", dec3).concat(enc2, 1));
    NDArray dec1 = block("dec1", up("up1", dec2).concat(enc1, 1));
    return Conv2d.conv2d(dec1, weights.get("head.weight"), weights.get("head.bias")).singletonOrThrow();
  }

  private NDArray block(String name, NDArray value) {
    String prefix = name + ".block.";
    NDArray first = conv(value, weights.get(prefix + "0.weight"));
    NDArray activated = silu(groupNorm(first, prefix + "1"));
    NDArray second = conv(activated, weights.get(prefix + "3.weight"));
    return silu(groupNorm(second, prefix + "4"));
  }

  private NDArray groupNorm(NDArray input, String prefix) {
    long channels = input.getShape().get(1);
    long groups = Math.min(8, channels);
    NDArray grouped = input.reshape(input.getShape().get(0), groups, -1);
    NDArray centered = grouped.sub(grouped.mean(new int[] {2}, true));
    NDArray variance = centered.square().mean(new int[] {2}, true);
    NDArray normalized = centered.div(variance.add(1e-5f).sqrt()).reshape(input.getShape());
    try (NDArray scale = weights.get(prefix + ".weight").reshape(1, channels, 1, 1);
        NDArray shift = weights.get(prefix + ".bias").reshape(1, channels, 1, 1)) {
      return normalized.mul(scale).add(shift);
    }
  }

  private static NDArray conv(NDArray value, NDArray kernel) {
    return Conv2d.conv2d(value, kernel, null, ONE, ONE).singletonOrThrow();
  }

  private NDArray up(String name, NDArray value) {
    // Stride and kernel are both two, so each input produces a non-overlapping 2×2 output tile.
    // The DJL PyTorch engine lacks transposed convolution, but supports this differentiable equivalent.
    NDArray weightsForTiles = weights.get(name + ".weight");
    long out = weightsForTiles.getShape().get(1);
    long in = weightsForTiles.getShape().get(0);
    long samples = value.getShape().get(0);
    long height = value.getShape().get(2);
    long width = value.getShape().get(3);
    try (NDArray ordered = weightsForTiles.transpose(1, 2, 3, 0);
        NDArray kernel = ordered.reshape(out * 4, in, 1, 1);
        NDArray bias = weights.get(name + ".bias").reshape(1, out, 1, 1)) {
      NDArray patches = Conv2d.conv2d(value, kernel).singletonOrThrow();
      NDArray image = patches.reshape(samples, out, 2, 2, height, width)
          .transpose(0, 1, 4, 2, 5, 3).reshape(samples, out, height * 2, width * 2);
      return image.add(bias);
    }
  }

  private static NDArray pool(NDArray value) {
    return Pool.maxPool2d(value, TWO, TWO, ZERO, false);
  }

  private static NDArray silu(NDArray value) {
    return value.mul(Activation.sigmoid(value));
  }

  Map<String, NDArray> parameters() {
    return java.util.Collections.unmodifiableMap(weights);
  }

  Map<String, float[]> snapshot() {
    var values = new LinkedHashMap<String, float[]>();
    weights.forEach((key, parameter) -> {
      float[] array = parameter.toFloatArray();
      TrainingExperiment.requireFinite(array);
      values.put(key, array);
    });
    return values;
  }
}
