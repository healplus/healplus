package br.org.redisus.heal.training;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.List;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Editable binary ROI. Human foreground is nonzero, pseudo foreground is only 1. */
final class GuidedMask {
  static final int[] COLORS = {0, 0xef4444};
  private final ArrayDeque<byte[]> undo = new ArrayDeque<>();
  private final byte[][] mask;
  private final int width, height;
  private final int maxUndo;

  GuidedMask(int width, int height) {
    this.width = width;
    this.height = height;
    mask = new byte[height][width];
    maxUndo = Math.clamp((64L * 1024 * 1024) / (width * (long) height), 1, 32);
  }

  static GuidedMask load(GuidedWorkspace.Item item, BufferedImage image) throws IOException {
    var result = new GuidedMask(image.getWidth(), image.getHeight());
    boolean human = Files.isRegularFile(item.humanMask());
    if (!human
        && (!item.status().equals("pseudo_pending_review")
            || !Files.isRegularFile(item.pseudoMask()))) return result;
    BufferedImage raw = GuidedFiles.readImage((human ? item.humanMask() : item.pseudoMask()));
    if (raw == null
        || raw.getWidth() != result.width
        || raw.getHeight() != result.height
        || raw.getRaster().getNumBands() != 1) throw new IOException("Máscara inválida.");
    for (int y = 0; y < result.height; y++)
      for (int x = 0; x < result.width; x++) {
        int value = raw.getRaster().getSample(x, y, 0);
        result.mask[y][x] = (byte) ((human ? value > 0 : value == 1) ? 1 : 0);
      }
    return result;
  }

  byte[][] pixels() {
    return mask;
  }

  private byte[] flatten() {
    var flat = new byte[width * height];
    for (int y = 0; y < height; y++) System.arraycopy(mask[y], 0, flat, y * width, width);
    return flat;
  }

  private void remember(byte[] flat) {
    if (undo.size() >= maxUndo) undo.removeLast();
    undo.push(flat);
  }

  private void restore(byte[] flat) {
    for (int y = 0; y < height; y++) System.arraycopy(flat, y * width, mask[y], 0, width);
  }

  void clear() {
    remember(flatten());
    for (var row : mask) java.util.Arrays.fill(row, (byte) 0);
  }

  void undo() {
    if (!undo.isEmpty()) restore(undo.pop());
  }

  boolean trace(List<Point> points, boolean erase) {
    if (points.stream().distinct().limit(3).count() < 3) return false;
    nu.pattern.OpenCV.loadLocally();
    var mat = new Mat(height, width, CvType.CV_8UC1);
    var polygon = new MatOfPoint();
    try {
      var before = flatten();
      mat.put(0, 0, before);
      polygon.fromList(
          points.stream()
              .map(
                  p ->
                      new org.opencv.core.Point(
                          Math.clamp(p.x, 0, width - 1), Math.clamp(p.y, 0, height - 1)))
              .toList());
      Imgproc.fillPoly(mat, List.of(polygon), new Scalar(erase ? 0 : 1));
      remember(before);
      var data = new byte[before.length];
      mat.get(0, 0, data);
      restore(data);
      return true;
    } finally {
      polygon.release();
      mat.release();
    }
  }

  BufferedImage display() {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    var data = flatten();
    for (int i = 0; i < data.length; i++) if (data[i] != 0) data[i] = (byte) 255;
    image.getRaster().setDataElements(0, 0, width, height, data);
    return image;
  }
}
