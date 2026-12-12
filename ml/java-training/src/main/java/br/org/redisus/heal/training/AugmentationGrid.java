package br.org.redisus.heal.training;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SplittableRandom;
import javax.imageio.ImageIO;

/** Shared, local-only renderer. The caller verifies consent and protects source paths. */
final class AugmentationGrid {
  private AugmentationGrid() {}

  static void write(
      Path output,
      BufferedImage image,
      byte[][] mask,
      int[] colors,
      int count,
      int size,
      long seed,
      boolean verticalFlip)
      throws IOException {
    int columns = 4, rows = (count + columns - 1) / columns, tile = 256, label = 28;
    if ((long) columns * tile * rows * (tile + label) > 100_000_000L)
      throw new IllegalArgumentException("A grade solicitada excede o limite de memória.");
    BufferedImage grid =
        new BufferedImage(columns * tile, rows * (tile + label), BufferedImage.TYPE_INT_RGB);
    Graphics2D g = grid.createGraphics();
    try {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, grid.getWidth(), grid.getHeight());
      g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
      for (int i = 0; i < count; i++) {
        var augmented =
            SynchronizedAugmentation.augment(
                image, mask, new SplittableRandom(seed + i), verticalFlip);
        var boxed = SynchronizedAugmentation.letterbox(augmented.image(), augmented.mask(), size);
        BufferedImage preview = overlay(boxed.image(), boxed.mask(), colors);
        int x = (i % columns) * tile, y = (i / columns) * (tile + label);
        g.setRenderingHint(
            RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(preview, x, y, tile, tile, null);
        g.setColor(Color.DARK_GRAY);
        g.drawString("variação " + (i + 1), x + 6, y + tile + 19);
      }
    } finally {
      g.dispose();
    }
    Files.createDirectories(output.getParent());
    Path temporary = Files.createTempFile(output.getParent(), ".multiclass-preview-", ".png.part");
    try {
      if (!ImageIO.write(grid, "png", temporary.toFile())) throw new IOException("PNG unavailable");
      Files.move(
          temporary,
          output,
          java.nio.file.StandardCopyOption.REPLACE_EXISTING,
          java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  static BufferedImage overlay(BufferedImage image, byte[][] mask, int[] colors) {
    BufferedImage result =
        new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) {
        int base = image.getRGB(x, y) & 0xFFFFFF;
        int category = mask[y][x] & 255;
        int color = colors[category] & 0xFFFFFF;
        if (category == 0) result.setRGB(x, y, base);
        else {
          int r = (int) ((((base >>> 16) & 255) * 0.55) + (((color >>> 16) & 255) * 0.45));
          int g = (int) ((((base >>> 8) & 255) * 0.55) + (((color >>> 8) & 255) * 0.45));
          int b = (int) (((base & 255) * 0.55) + ((color & 255) * 0.45));
          result.setRGB(x, y, r << 16 | g << 8 | b);
        }
      }
    return result;
  }
}
