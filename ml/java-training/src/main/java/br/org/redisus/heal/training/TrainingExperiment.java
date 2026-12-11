package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.engine.Engine;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class TrainingExperiment {
  private static final int[] SAMPLE_AXES = {1, 2, 3};
  private static final String CLINICAL_STATUS = "experimental_not_clinically_validated";

  private TrainingExperiment() {}

  static synchronized Result run(Input input) {
    validate(input);
    Engine engine = Engine.getEngine("PyTorch");
    engine.setRandomSeed(input.seed());
    try (var manager = engine.newBaseManager(Device.cpu())) {
      var model = new SmallUnet(manager, input.baseChannels(), input.initialParameters());
      var optimizer = new TorchAdamW(model.parameters(), input.learningRate());
      var history = new ArrayList<Epoch>();
      for (int epoch = 0; epoch < input.epochs(); epoch++) {
        double totalLoss = 0;
        long samples = 0;
        for (Batch batch : input.batches()) {
          try (var step = manager.newSubManager()) {
            NDArray images = step.create(batch.images(), new Shape(batch.samples(), 3, input.height(), input.width()));
            NDArray masks = step.create(batch.masks(), new Shape(batch.samples(), 1, input.height(), input.width()));
            float loss;
            try (var gradients = engine.newGradientCollector()) {
              NDArray value = loss(model.forward(images), masks);
              loss = value.getFloat();
              if (!Float.isFinite(loss)) {
                throw new IllegalArgumentException("A perda deixou de ser finita durante o treino.");
              }
              gradients.backward(value);
            }
            optimizer.step(model.parameters());
            totalLoss += (double) loss * batch.samples();
            samples += batch.samples();
          }
        }
        history.add(new Epoch(epoch + 1, samples, totalLoss / samples));
      }
      return new Result(SmallUnet.ARCHITECTURE, CLINICAL_STATUS, engine.getVersion(), input.baseChannels(),
          List.copyOf(history), model.snapshot());
    }
  }

  static NDArray loss(NDArray logits, NDArray masks) {
    NDArray bce = Activation.softPlus(logits).sub(logits.mul(masks)).mean();
    NDArray probabilities = Activation.sigmoid(logits);
    NDArray intersection = probabilities.mul(masks).sum(SAMPLE_AXES);
    NDArray union = probabilities.sum(SAMPLE_AXES).add(masks.sum(SAMPLE_AXES));
    NDArray dice = intersection.mul(2f).add(1e-6f).div(union.add(1e-6f)).mean();
    return bce.mul(0.5f).add(dice.neg().add(1f).mul(0.5f));
  }

  private static void validate(Input input) {
    if (input == null) {
      throw new IllegalArgumentException("Informe um experimento no JSON de entrada.");
    }
    int width = input.width();
    int height = input.height();
    if (width < 8 || height < 8 || width > 512 || height > 512 || width % 8 != 0 || height % 8 != 0) {
      throw new IllegalArgumentException("Altura e largura precisam ser múltiplos de oito entre 8 e 512.");
    }
    if (input.epochs() < 1 || input.epochs() > 1000 || input.learningRate() <= 0
        || !Float.isFinite(input.learningRate()) || input.batches() == null || input.batches().isEmpty()) {
      throw new IllegalArgumentException("Informe lotes de treino, épocas e taxa de aprendizado válidos.");
    }
    for (Batch batch : input.batches()) {
      if (batch == null || batch.samples() < 1 || batch.samples() > 32 || batch.images() == null || batch.masks() == null
          || batch.images().length != (long) batch.samples() * 3 * height * width
          || batch.masks().length != (long) batch.samples() * height * width) {
        throw new IllegalArgumentException("As dimensões do lote não correspondem aos tensores NCHW.");
      }
      for (float value : batch.images()) {
        if (!Float.isFinite(value) || value < 0 || value > 1) {
          throw new IllegalArgumentException("O tensor de imagem deve conter valores finitos entre zero e um.");
        }
      }
      for (float value : batch.masks()) {
        if (value != 0 && value != 1) {
          throw new IllegalArgumentException("A máscara de treino deve conter somente zero e um.");
        }
      }
    }
  }

  static void requireFinite(float[] values) {
    for (float value : values) {
      if (!Float.isFinite(value)) {
        throw new IllegalArgumentException("Os parâmetros do modelo precisam ser finitos.");
      }
    }
  }

  record Batch(int samples, float[] images, float[] masks) {}
  record Input(int baseChannels, int height, int width, int seed, int epochs, float learningRate, List<Batch> batches,
      Map<String, float[]> initialParameters) {}
  record Epoch(int epoch, long samples, double loss) {}
  record Result(String architecture, String clinicalStatus, String pytorchVersion, int baseChannels, List<Epoch> epochs,
      Map<String, float[]> parameters) {}
}
