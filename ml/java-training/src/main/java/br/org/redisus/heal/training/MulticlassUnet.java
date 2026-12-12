package br.org.redisus.heal.training;

import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import ai.djl.nn.convolutional.Conv2d;
import ai.djl.nn.pooling.Pool;
import java.util.LinkedHashMap;
import java.util.Map;

/** PyTorch-layout compact GroupNorm U-Net used by multiclass_baseline.py. */
final class MulticlassUnet {
  static final String ARCHITECTURE = "compact_groupnorm_unet";
  private final NDManager manager;
  private final int classes;
  private final Map<String, NDArray> params = new LinkedHashMap<>();

  MulticlassUnet(
      NDManager manager,
      int inputChannels,
      int baseChannels,
      int outputClasses,
      Map<String, float[]> initial) {
    if (manager == null || inputChannels < 1 || baseChannels < 4 || outputClasses < 2)
      throw new IllegalArgumentException("Configuração da U-Net multiclasses inválida.");
    this.manager = manager;
    this.classes = outputClasses;
    int[] c = {baseChannels, baseChannels * 2, baseChannels * 4, baseChannels * 8};
    block("encoder_1", inputChannels, c[0]);
    block("encoder_2", c[0], c[1]);
    block("encoder_3", c[1], c[2]);
    block("encoder_4", c[2], c[3]);
    block("bottleneck", c[3], c[3] * 2);
    up("up_4", c[3] * 2, c[3], c[3]);
    up("up_3", c[3], c[2], c[2]);
    up("up_2", c[2], c[1], c[1]);
    up("up_1", c[1], c[0], c[0]);
    uniform("output.weight", new Shape(outputClasses, c[0], 1, 1), c[0]);
    uniform("output.bias", new Shape(outputClasses), c[0]);
    if (initial != null) load(initial);
    params.values().forEach(p -> p.setRequiresGradient(true));
  }

  private void block(String name, int in, int out) {
    String p = name + ".layers.";
    uniform(p + "0.weight", new Shape(out, in, 3, 3), in * 9);
    norm(p + "1", out);
    uniform(p + "3.weight", new Shape(out, out, 3, 3), out * 9);
    norm(p + "4", out);
  }

  private void norm(String p, int channels) {
    params.put(p + ".weight", manager.ones(new Shape(channels)));
    params.put(p + ".bias", manager.zeros(new Shape(channels)));
  }

  private void up(String name, int in, int skip, int out) {
    uniform(name + ".reduce.weight", new Shape(out, in, 1, 1), in);
    uniform(name + ".reduce.bias", new Shape(out), in);
    block(name + ".conv", out + skip, out);
  }

  private void uniform(String name, Shape shape, int fanIn) {
    float limit = (float) (1.0 / Math.sqrt(fanIn));
    params.put(name, manager.randomUniform(-limit, limit, shape));
  }

  private void load(Map<String, float[]> initial) {
    if (!initial.keySet().equals(params.keySet()))
      throw new IllegalArgumentException("Os parâmetros não correspondem à U-Net multiclasses.");
    params.forEach(
        (key, value) -> {
          float[] data = initial.get(key);
          if (data == null || data.length != value.size())
            throw new IllegalArgumentException("Dimensão de parâmetro incompatível.");
          TrainingExperiment.requireFinite(data);
          value.set(data);
        });
  }

  NDArray forward(NDArray input) {
    NDArray s1 = block("encoder_1", input), s2 = block("encoder_2", pool(s1));
    NDArray s3 = block("encoder_3", pool(s2)), s4 = block("encoder_4", pool(s3));
    NDArray x = block("bottleneck", pool(s4));
    x = decode("up_4", x, s4);
    x = decode("up_3", x, s3);
    x = decode("up_2", x, s2);
    x = decode("up_1", x, s1);
    return Conv2d.conv2d(x, params.get("output.weight"), params.get("output.bias"))
        .singletonOrThrow();
  }

  private NDArray decode(String name, NDArray x, NDArray skip) {
    x = resizeBilinear(x, skip.getShape().get(2), skip.getShape().get(3));
    x =
        Conv2d.conv2d(x, params.get(name + ".reduce.weight"), params.get(name + ".reduce.bias"))
            .singletonOrThrow();
    return block(name + ".conv", x.concat(skip, 1));
  }

  private NDArray block(String name, NDArray x) {
    String p = name + ".layers.";
    x = conv(x, params.get(p + "0.weight"));
    x = relu(groupNorm(x, p + "1"));
    x = conv(x, params.get(p + "3.weight"));
    return relu(groupNorm(x, p + "4"));
  }

  private NDArray groupNorm(NDArray x, String name) {
    long channels = x.getShape().get(1);
    int groups = groups((int) channels);
    NDArray grouped = x.reshape(x.getShape().get(0), groups, -1);
    NDArray centered = grouped.sub(grouped.mean(new int[] {2}, true));
    NDArray normalized =
        centered
            .div(centered.square().mean(new int[] {2}, true).add(1e-5f).sqrt())
            .reshape(x.getShape());
    try (NDArray scale = params.get(name + ".weight").reshape(1, channels, 1, 1);
        NDArray shift = params.get(name + ".bias").reshape(1, channels, 1, 1)) {
      return normalized.mul(scale).add(shift);
    }
  }

  private static int groups(int channels) {
    for (int g : new int[] {8, 4, 2}) if (channels % g == 0) return g;
    return 1;
  }

  private static NDArray relu(NDArray x) {
    return Activation.relu(x);
  }

  private static NDArray conv(NDArray x, NDArray w) {
    return Conv2d.conv2d(x, w, null, new Shape(1, 1), new Shape(1, 1)).singletonOrThrow();
  }

  private static NDArray pool(NDArray x) {
    return Pool.maxPool2d(x, new Shape(2, 2), new Shape(2, 2), new Shape(0, 0), false);
  }

  /**
   * Equivalent to torch interpolate(mode=bilinear, align_corners=false), expressed with
   * differentiable matmuls.
   */
  private NDArray resizeBilinear(NDArray x, long outH, long outW) {
    long n = x.getShape().get(0),
        c = x.getShape().get(1),
        inH = x.getShape().get(2),
        inW = x.getShape().get(3);
    try (NDArray mw = manager.create(interpolation(inW, outW), new Shape(inW, outW));
        NDArray mh = manager.create(interpolation(inH, outH), new Shape(inH, outH))) {
      NDArray horizontal = x.reshape(n * c * inH, inW).dot(mw).reshape(n, c, inH, outW);
      NDArray transposed = horizontal.transpose(0, 1, 3, 2).reshape(n * c * outW, inH).dot(mh);
      return transposed.reshape(n, c, outW, outH).transpose(0, 1, 3, 2);
    }
  }

  private static float[] interpolation(long input, long output) {
    float[] matrix = new float[Math.toIntExact(input * output)];
    for (int o = 0; o < output; o++) {
      double coordinate = Math.max(0, Math.min(input - 1, (o + .5) * input / output - .5));
      int left = (int) Math.floor(coordinate), right = Math.min(left + 1, (int) input - 1);
      float fraction = (float) (coordinate - left);
      matrix[left * (int) output + o] += 1 - fraction;
      matrix[right * (int) output + o] += fraction;
    }
    return matrix;
  }

  Map<String, NDArray> parameters() {
    return java.util.Collections.unmodifiableMap(params);
  }

  Map<String, float[]> snapshot() {
    var result = new LinkedHashMap<String, float[]>();
    params.forEach(
        (k, v) -> {
          float[] a = v.toFloatArray();
          TrainingExperiment.requireFinite(a);
          result.put(k, a);
        });
    return result;
  }
}
