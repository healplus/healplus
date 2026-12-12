package br.org.redisus.heal.training;

import ai.djl.ndarray.NDManager;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

record SegmentationModel(int channels, int imageSize, double threshold, String version, Integer epoch,
    String clinicalStatus, String licenseScope, Map<String, TorchPickle.Tensor> parameters) {

  static SegmentationModel read(Path file, boolean research) throws IOException {
    var state = TorchCheckpointFile.read(file);
    String license = text(state.get("license_scope"), "unknown");
    if (license.contains("non_commercial") && !research) {
      throw new TrainingFailure("O modelo é restrito à pesquisa não comercial. Informe --allow-non-commercial-research.");
    }
    String architecture = text(state.get("architecture"), text(state.get("model"), ""));
    if (!SmallUnet.ARCHITECTURE.equals(architecture) && !"SmallUNet".equals(architecture)) {
      throw new TrainingFailure("A arquitetura do checkpoint não é compatível com a Small U-Net.");
    }
    int channels = integer(state.get("base_channels"), SmallUnet.ARCHITECTURE.equals(architecture) ? 16 : 32);
    int imageSize = integer(state.get("image_size"), 256);
    if (state.get("training_args") instanceof Map<?, ?> args) {
      imageSize = integer(args.get("image_size"), imageSize);
    }
    double threshold = state.get("decision_threshold") instanceof Number value ? value.doubleValue() : 0.5;
    if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1
        || imageSize < 8 || imageSize > 512 || imageSize % 8 != 0 || (imageSize == 8 && channels == 1)) {
      throw new TrainingFailure("Dimensão de entrada ou limiar inválido no checkpoint.");
    }
    Integer epoch = state.get("epoch") instanceof Integer n ? n : null;
    var parameters = new LinkedHashMap<String, TorchPickle.Tensor>();
    if (!(state.get("model_state_dict") instanceof Map<?, ?> weights)) {
      throw TorchPickle.invalid();
    }
    for (var entry : weights.entrySet()) {
      if (!(entry.getKey() instanceof String name) || !(entry.getValue() instanceof TorchPickle.Tensor tensor)) {
        throw TorchPickle.invalid();
      }
      TrainingExperiment.requireFinite(tensor.values());
      parameters.put(name, tensor);
    }
    String version = text(state.get("model_version"), "epoch-" + (epoch == null ? "unknown" : epoch));
    return new SegmentationModel(channels, imageSize, threshold, version, epoch,
        text(state.get("clinical_status"), "experimental_not_clinically_validated"), license, Map.copyOf(parameters));
  }

  SmallUnet build(NDManager manager) throws IOException {
    return build(manager, false);
  }

  SmallUnet build(NDManager manager, boolean trainable) throws IOException {
    var values = new LinkedHashMap<String, float[]>();
    parameters.forEach((name, tensor) -> values.put(name, tensor.values()));
    var model = new SmallUnet(manager, channels, values);
    for (var entry : model.parameters().entrySet()) {
      if (!Arrays.equals(entry.getValue().getShape().getShape(), parameters.get(entry.getKey()).shape())) {
        throw TorchPickle.invalid();
      }
      if (!trainable) entry.getValue().setRequiresGradient(false);
    }
    return model;
  }

  private static int integer(Object value, int fallback) throws IOException {
    return value == null ? fallback : ManifestCheckpoint.integer(value);
  }

  private static String text(Object value, String fallback) {
    return value instanceof String string ? string : fallback;
  }
}
