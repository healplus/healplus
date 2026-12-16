package br.org.redisus.heal.training;

import ai.djl.Device;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.types.Shape;
import ai.djl.nn.Activation;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.nio.file.Path;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

final class ImageInference {
  private static final double ENTROPY_EPSILON = 1e-6;
  private static final double LOG_TWO = Math.log(2);

  private ImageInference() {}

  static Result predict(SegmentationModel checkpoint, Path imagePath, Path roiPath, String extension)
      throws IOException {
    nu.pattern.OpenCV.loadLocally();
    Mat source = decode(imagePath, Imgcodecs.IMREAD_COLOR);
    try {
      int width = source.cols();
      int height = source.rows();
      var image = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
      source.get(0, 0, ((DataBufferByte) image.getRaster().getDataBuffer()).getData());
      byte[] roi = roiPath == null ? null : readRoi(roiPath, width, height);
      try (var manager = NDManager.newBaseManager(Device.cpu(), "PyTorch")) {
        var model = checkpoint.build(manager);
        var restored = probabilities(manager, model, checkpoint.imageSize(), image);
        return segment(checkpoint, restored, roi, width, height, extension);
      }
    } finally {
      source.release();
    }
  }

  static float[] probabilities(NDManager manager, SmallUnet model, int size, BufferedImage image) {
    var input = new float[3 * size * size];
    var frame = TrainingImages.placeImage(image, size, input, 0);
    try (var step = manager.newSubManager()) {
      var logits = model.forward(step.create(input, new Shape(1, 3, size, size)));
      float[] scores = Activation.sigmoid(logits).toFloatArray();
      TrainingExperiment.requireFinite(scores);
      return restore(scores, size, frame, image.getWidth(), image.getHeight());
    }
  }

  private static Mat decode(Path path, int mode) throws IOException {
    var encoded = new MatOfByte(ImageManifest.imageBytes(path));
    try {
      Mat decoded = Imgcodecs.imdecode(encoded, mode);
      try {
        if (decoded.empty()) {
          throw new IOException("Formato de imagem ou máscara não reconhecido.");
        }
        ImageManifest.checkDimensions(decoded.cols(), decoded.rows());
        return decoded;
      } catch (IOException | RuntimeException failure) {
        decoded.release();
        throw failure;
      }
    } finally {
      encoded.release();
    }
  }

  private static byte[] readRoi(Path path, int width, int height) throws IOException {
    Mat roi = decode(path, Imgcodecs.IMREAD_GRAYSCALE);
    var resized = new Mat();
    try {
      Imgproc.resize(roi, resized, new Size(width, height), 0, 0, Imgproc.INTER_NEAREST);
      byte[] region = new byte[width * height];
      resized.get(0, 0, region);
      return region;
    } finally {
      roi.release();
      resized.release();
    }
  }

  private static float[] restore(float[] probabilities, int size, TrainingImages.Frame frame, int width, int height) {
    var square = new Mat(size, size, CvType.CV_32FC1);
    var result = new Mat();
    var crop = square.submat(new Rect(frame.left(), frame.top(), frame.width(), frame.height()));
    try {
      square.put(0, 0, probabilities);
      Imgproc.resize(crop, result, new Size(width, height), 0, 0, Imgproc.INTER_LINEAR);
      float[] restored = new float[width * height];
      result.get(0, 0, restored);
      return restored;
    } finally {
      crop.release();
      square.release();
      result.release();
    }
  }

  private static Result segment(SegmentationModel model, float[] probabilities, byte[] roi,
      int width, int height, String extension) throws IOException {
    byte[] mask = new byte[probabilities.length];
    float threshold = (float) model.threshold();
    int valid = 0;
    double entropy = 0;
    for (int i = 0; i < probabilities.length; i++) {
      if (roi == null || roi[i] != 0) {
        valid++;
        double p = Math.clamp(probabilities[i], ENTROPY_EPSILON, 1 - ENTROPY_EPSILON);
        entropy -= (p * Math.log(p) + (1 - p) * Math.log1p(-p)) / LOG_TWO;
      } else {
        probabilities[i] = 0;
      }
      mask[i] = probabilities[i] >= threshold ? (byte) 255 : 0;
    }
    clean(mask, width, height, roi);
    int foreground = 0;
    double confidence = 0;
    for (int i = 0; i < mask.length; i++) {
      if (mask[i] != 0) {
        foreground++;
        confidence += probabilities[i];
      }
    }
    confidence = foreground == 0 ? 0 : confidence / foreground;
    double coverage = (double) foreground / Math.max(valid, 1);
    String reason = abstention(coverage, confidence);
    var metadata = new Metadata(reason.equals("accepted"), reason, model.threshold(), round(confidence),
        round(coverage), valid == 0 ? 1 : round(entropy / valid), SmallUnet.ARCHITECTURE, model.version(),
        model.epoch(), model.clinicalStatus(), model.licenseScope(),
        "Resultado experimental assistivo. Não usar como diagnóstico autônomo.");
    return new Result(encode(mask, width, height, extension), metadata);
  }

  static byte[][] cleanBinary(byte[][] mask) {
    int height=mask.length,width=mask[0].length;
    var pixels=new byte[height*width];
    for(int y=0;y<height;y++) System.arraycopy(mask[y],0,pixels,y*width,width);
    nu.pattern.OpenCV.loadLocally();
    clean(pixels, width, height, null);
    var result=new byte[height][width];
    for(int y=0;y<height;y++)for(int x=0;x<width;x++) result[y][x]=(byte)(pixels[y*width+x]==0?0:1);
    return result;
  }

  private static void clean(byte[] mask, int width, int height, byte[] roi) {
    var binary = new Mat(height, width, CvType.CV_8UC1);
    var kernel = Mat.ones(3, 3, CvType.CV_8UC1);
    var labels = new Mat();
    var stats = new Mat();
    var centroids = new Mat();
    try {
      binary.put(0, 0, mask);
      Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_OPEN, kernel);
      Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_CLOSE, kernel, new Point(-1, -1), 2);
      // Closing may fill holes or bridge excluded pixels. Constrain the mask before measuring
      // components so that an excluded strip cannot join two otherwise undersized regions.
      if (roi != null) {
        binary.get(0, 0, mask);
        for (int i = 0; i < mask.length; i++) {
          if (roi[i] == 0) {
            mask[i] = 0;
          }
        }
        binary.put(0, 0, mask);
      }
      int components = Imgproc.connectedComponentsWithStats(binary, labels, stats, centroids, 8, CvType.CV_32S);
      int minArea = Math.max(16, (int) Math.rint(mask.length * 0.0005));
      var keep = new boolean[components];
      int[] row = new int[width];
      int[] area = new int[1];
      for (int i = 1; i < components; i++) {
        stats.get(i, Imgproc.CC_STAT_AREA, area);
        keep[i] = area[0] >= minArea;
      }
      for (int y = 0; y < height; y++) {
        labels.get(y, 0, row);
        for (int x = 0; x < width; x++) {
          mask[y * width + x] = keep[row[x]] ? (byte) 255 : 0;
        }
      }
    } finally {
      binary.release();
      kernel.release();
      labels.release();
      stats.release();
      centroids.release();
    }
  }

  private static byte[] encode(byte[] pixels, int width, int height, String extension) throws IOException {
    var mask = new Mat(height, width, CvType.CV_8UC1);
    var encoded = new MatOfByte();
    try {
      mask.put(0, 0, pixels);
      if (!Imgcodecs.imencode(extension, mask, encoded)) {
        throw new IOException("Falha ao codificar a máscara.");
      }
      return encoded.toArray();
    } finally {
      encoded.release();
      mask.release();
    }
  }

  private static String abstention(double coverage, double confidence) {
    if (coverage < 0.002) {
      return "predicted_wound_too_small_or_empty";
    }
    if (coverage > 0.95) {
      return "predicted_wound_too_large";
    }
    return confidence < 0.60 ? "low_foreground_confidence" : "accepted";
  }

  private static double round(double value) {
    return Math.rint(value * 1_000_000) / 1_000_000;
  }

  record Result(byte[] mask, Metadata metadata) {}

  record Metadata(boolean accepted, String reason, double threshold, double foregroundConfidence,
      double coverageRatio, double meanEntropy, String modelArchitecture, String modelVersion, Integer checkpointEpoch,
      String clinicalStatus, String licenseScope, String disclaimer) {}
}
