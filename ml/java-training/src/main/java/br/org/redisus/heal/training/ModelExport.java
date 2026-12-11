package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.MalformedModelException;
import ai.djl.Model;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.translate.NoopTranslator;
import ai.djl.translate.TranslateException;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

final class ModelExport {
  private static final double MAX_ERROR = 1e-4;

  private ModelExport() {}

  static Metadata write(SegmentationModel checkpoint, String format, Path temporary, Path source, Path output,
      Path modelCard) throws IOException, OrtException, MalformedModelException, TranslateException {
    try (var manager = NDManager.newBaseManager(Device.cpu(), "PyTorch")) {
      checkpoint.build(manager);
    }
    var graph = SmallUnetGraph.create(checkpoint.parameters());
    double error;
    if (format.equals("onnx")) {
      Files.write(temporary, OnnxExport.write(checkpoint, graph));
      error = verifyOnnx(checkpoint, temporary);
    } else {
      TorchScriptExport.write(temporary, checkpoint, graph);
      error = verifyTorchScript(checkpoint, temporary);
    }
    return new Metadata(source.toString(), format, output.toString(), Files.size(temporary), SmallUnet.ARCHITECTURE,
        checkpoint.channels(), checkpoint.imageSize(), checkpoint.threshold(), checkpoint.version(),
        checkpoint.clinicalStatus(), checkpoint.licenseScope(), modelCard.toString(), error);
  }

  private static double verifyOnnx(SegmentationModel checkpoint, Path file) throws OrtException, IOException {
    var runtime = OrtEnvironment.getEnvironment();
    try (var options = new OrtSession.SessionOptions()) {
      options.setIntraOpNumThreads(1);
      try (var session = runtime.createSession(file.toString(), options)) {
        double error = 0;
        for (int batch : new int[] {1, 2}) {
          Shape input = inputShape(checkpoint, batch);
          float[] pixels = example(input);
          try (var tensor = OnnxTensor.createTensor(runtime, FloatBuffer.wrap(pixels), input.getShape());
              var outputs = session.run(Map.of("image", tensor))) {
            var logits = (OnnxTensor) outputs.get("logits").orElseThrow();
            error = Math.max(error, compare(checkpoint, input, pixels,
                logits.getInfo().getShape(), logits.getFloatBuffer()));
          }
        }
        return error;
      }
    }
  }

  private static double verifyTorchScript(SegmentationModel checkpoint, Path file)
      throws IOException, MalformedModelException, TranslateException {
    try (var model = Model.newInstance("heal-export", Device.cpu(), "PyTorch");
        var stream = Files.newInputStream(file)) {
      model.load(stream);
      try (var predictor = model.newPredictor(new NoopTranslator())) {
        double error = 0;
        for (int batch : new int[] {1, 2}) {
          Shape input = inputShape(checkpoint, batch);
          float[] pixels = example(input);
          try (var manager = model.getNDManager().newSubManager();
              var outputs = predictor.predict(new NDList(manager.create(pixels, input)))) {
            var logits = outputs.singletonOrThrow();
            error = Math.max(error, compare(checkpoint, input, pixels,
                logits.getShape().getShape(), FloatBuffer.wrap(logits.toFloatArray())));
          }
        }
        return error;
      }
    }
  }

  private static Shape inputShape(SegmentationModel checkpoint, int batch) {
    return new Shape(batch, 3, checkpoint.imageSize(), checkpoint.imageSize());
  }

  private static float[] example(Shape shape) {
    float[] pixels = new float[Math.toIntExact(shape.size())];
    if (shape.get(0) > 1) {
      var random = new java.util.Random(42);
      for (int i = 0; i < pixels.length; i++) {
        pixels[i] = random.nextFloat();
      }
    }
    return pixels;
  }

  private static double compare(SegmentationModel checkpoint, Shape input, float[] pixels, long[] actualShape,
      FloatBuffer actual) throws IOException {
    long[] expectedShape = {input.get(0), 1, input.get(2), input.get(3)};
    if (!Arrays.equals(actualShape, expectedShape)) {
      throw new TrainingFailure("O modelo exportado produziu dimensões incompatíveis.");
    }
    float[] expected;
    try (var manager = NDManager.newBaseManager(Device.cpu(), "PyTorch")) {
      var model = checkpoint.build(manager);
      expected = model.forward(manager.create(pixels, input)).toFloatArray();
    }
    if (actual.remaining() != expected.length) {
      throw new TrainingFailure("O modelo exportado produziu uma saída incompleta.");
    }
    double max = 0;
    for (float value : expected) {
      max = Math.max(max, Math.abs((double) value - actual.get()));
    }
    if (!(max <= MAX_ERROR)) {
      throw new TrainingFailure("O modelo exportado divergiu do checkpoint durante a verificação numérica.");
    }
    return max;
  }

  record Metadata(String checkpoint, String format, String output, long bytes, String architecture,
      int baseChannels, int imageSize, double decisionThreshold, String modelVersion, String clinicalStatus,
      String licenseScope, String modelCard, double verificationMaxAbsError) {}
}
