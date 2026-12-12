package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.ndarray.NDManager;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

/** One model per pass, one native tensor scope per source image. */
final class GuidedPredictor implements AutoCloseable {
  private final NDManager manager;
  private final SmallUnet model;
  private final int imageSize;
  private final String version;

  private GuidedPredictor(NDManager manager, SegmentationModel checkpoint) throws IOException {
    this.manager = manager;
    this.model = checkpoint.build(manager);
    imageSize = checkpoint.imageSize();
    version = checkpoint.version();
  }

  static GuidedPredictor open(Path checkpoint) throws IOException {
    var parsed = SegmentationModel.read(checkpoint, false);
    nu.pattern.OpenCV.loadLocally();
    var manager = NDManager.newBaseManager(Device.cpu(), "PyTorch");
    try {
      return new GuidedPredictor(manager, parsed);
    } catch (RuntimeException | IOException failure) {
      manager.close();
      throw failure;
    }
  }

  float[][] predict(BufferedImage source) {
    int width = source.getWidth();
    int height = source.getHeight();
    float[] scores = ImageInference.probabilities(manager, model, imageSize, source);
    float[][] result = new float[height][width];
    for (int y = 0; y < height; y++) System.arraycopy(scores, y * width, result[y], 0, width);
    return result;
  }

  String version() {
    return version;
  }

  @Override
  public void close() {
    manager.close();
  }
}
