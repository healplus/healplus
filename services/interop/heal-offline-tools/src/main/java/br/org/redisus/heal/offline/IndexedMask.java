package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Path;

/** Keeps palette indices distinct from display colors. */
record IndexedMask(int width, int height, byte[] values) {
  static IndexedMask read(Path path) throws IOException {
    var image = DatasetImages.read(path);
    var raster = image.getRaster();
    int width = image.getWidth();
    int height = image.getHeight();
    byte[] values = new byte[width * height];
    boolean oneBand = raster.getNumBands() == 1;
    boolean grayAlpha = image.getColorModel().getNumColorComponents() == 1 && !oneBand;
    if (grayAlpha) {
      throw new IOException("invalid_indexed_mask");
    }
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int value;
        if (oneBand) {
          value = raster.getSample(x, y, 0);
        } else {
          int rgb = image.getRGB(x, y);
          value = rgb & 255;
          if (((rgb >>> 8) & 255) != value || ((rgb >>> 16) & 255) != value) {
            throw new IOException("invalid_indexed_mask");
          }
        }
        if (value < 0 || value > 255) {
          throw new IOException("invalid_indexed_mask");
        }
        values[y * width + x] = (byte) value;
      }
    }
    return new IndexedMask(width, height, values);
  }
}
