package br.org.redisus.heal.training;

import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.SplittableRandom;
import javax.imageio.ImageIO;

/** Opt-in local preview of synchronized multiclass augmentations. */
public final class MulticlassPreviewCli {
  private MulticlassPreviewCli() {}

  public static int run(String[] args) {
    try {
      if (args.length == 2 && args[1].equals("--help")) {
        help();
        return 0;
      }
      var options = Options.parse(args);
      if (!options.consent) {
        System.err.println(
            "Preview bloqueado. Após confirmar um ambiente autorizado, informe"
                + " --allow-local-clinical-previews.");
        return 2;
      }
      if (options.count < 20) throw new IllegalArgumentException("--count deve ser pelo menos 20.");
      if (options.index < 0 || options.size < 32 || options.size > 2048 || options.count > 100)
        throw new IllegalArgumentException(
            "Índice, quantidade ou tamanho de imagem fora dos limites.");
      Path output = options.output.toAbsolutePath().normalize();
      var samples = MulticlassDatasetAccess.discover(options.root, options.manifest);
      if (aliases(output, options.manifest) || aliases(output, options.taxonomy))
        throw new IllegalArgumentException(
            "A saída não pode substituir o manifesto nem a taxonomia.");
      for (var item : samples) {
        if (aliases(output, item.image()) || (item.mask() != null && aliases(output, item.mask())))
          throw new IllegalArgumentException(
              "A saída não pode substituir arquivos do conjunto de origem.");
      }
      if (options.index >= samples.size())
        throw new IllegalArgumentException("--sample-index está fora do conjunto auditado.");
      var sample = samples.get(options.index);
      var pixels = MulticlassDatasetAccess.load(sample);
      var palette = MulticlassDatasetAccess.palette(options.taxonomy);
      validateLabels(pixels.mask(), palette.classes(), palette.ignoreIndex());
      int columns = 4, rows = (options.count + columns - 1) / columns, tile = 256, label = 28;
      if ((long) columns * tile * rows * (tile + label) > 100_000_000L)
        throw new IllegalArgumentException("A grade solicitada excede o limite de memória.");
      BufferedImage grid =
          new BufferedImage(columns * tile, rows * (tile + label), BufferedImage.TYPE_INT_RGB);
      Graphics2D g = grid.createGraphics();
      try {
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, grid.getWidth(), grid.getHeight());
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        for (int i = 0; i < options.count; i++) {
          var augmented =
              SynchronizedAugmentation.augment(
                  pixels.image(),
                  pixels.mask(),
                  new SplittableRandom(options.seed + i),
                  options.verticalFlip);
          var boxed =
              SynchronizedAugmentation.letterbox(augmented.image(), augmented.mask(), options.size);
          BufferedImage preview = overlay(boxed.image(), boxed.mask(), palette.colors());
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
      Path temporary =
          Files.createTempFile(output.getParent(), ".multiclass-preview-", ".png.part");
      try {
        if (!ImageIO.write(grid, "png", temporary.toFile()))
          throw new IOException("PNG unavailable");
        Files.move(
            temporary,
            output,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(temporary);
      }
      System.out.println("Grade local gerada com " + options.count + " variações.");
      return 0;
    } catch (IOException | IllegalArgumentException failure) {
      System.err.println(
          "Falha ao gerar o preview. Confira os caminhos, a taxonomia e os limites informados.");
      return 2;
    }
  }

  private static BufferedImage overlay(BufferedImage image, byte[][] mask, int[] colors) {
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

  private static void validateLabels(byte[][] mask, int classes, int ignoreIndex) {
    for (byte[] row : mask)
      for (byte raw : row) {
        int label = raw & 255;
        if (label != ignoreIndex && (label < 0 || label >= classes))
          throw new IllegalArgumentException("A máscara contém rótulos fora da taxonomia.");
      }
  }

  private static boolean sameExisting(Path left, Path right) throws IOException {
    return Files.exists(left) && Files.exists(right) && Files.isSameFile(left, right);
  }

  private static boolean aliases(Path output, Path source) throws IOException {
    Path normalizedSource = source.toAbsolutePath().normalize();
    if (output.equals(normalizedSource)) return true;
    if (!Files.exists(output) || !Files.exists(source)) return false;
    return output.toRealPath().equals(source.toRealPath()) || sameExisting(output, source);
  }

  private static void help() {
    System.out.println(
        "preview-multiclass-augmentations --dataset-root DIR --manifest FILE --output PNG");
    System.out.println(
        "  [--taxonomy JSON] [--sample-index N] [--count N] [--image-size N] [--seed N]");
    System.out.println("  [--allow-vertical-flip] --allow-local-clinical-previews");
    System.out.println(
        "  Exibe uma grade local de ao menos 20 variações; a saída não pode substituir entradas.");
  }

  private record Options(
      Path root,
      Path manifest,
      Path taxonomy,
      Path output,
      int index,
      int count,
      int size,
      long seed,
      boolean verticalFlip,
      boolean consent) {
    static Options parse(String[] args) {
      Path root = null,
          manifest = null,
          taxonomy = Path.of("ml/configs/tissue_taxonomy_v0.json"),
          output = null;
      int index = 0, count = 20, size = 256;
      long seed = 42;
      boolean vertical = false, consent = false;
      Set<String> seen = new HashSet<>();
      for (int i = 1; i < args.length; i++) {
        String key = args[i];
        if (key.equals("--allow-vertical-flip")) {
          vertical = true;
          continue;
        }
        if (key.equals("--allow-local-clinical-previews")) {
          consent = true;
          continue;
        }
        if (!seen.add(key) || i + 1 >= args.length)
          throw new IllegalArgumentException("Argumentos de preview inválidos.");
        String value = args[++i];
        try {
          switch (key) {
            case "--dataset-root" -> root = Path.of(value);
            case "--manifest" -> manifest = Path.of(value);
            case "--taxonomy" -> taxonomy = Path.of(value);
            case "--output" -> output = Path.of(value);
            case "--sample-index" -> index = Integer.parseInt(value);
            case "--count" -> count = Integer.parseInt(value);
            case "--image-size" -> size = Integer.parseInt(value);
            case "--seed" -> seed = Long.parseLong(value);
            default -> throw new IllegalArgumentException("Argumento desconhecido: " + key);
          }
        } catch (NumberFormatException invalid) {
          throw new IllegalArgumentException("Valor numérico inválido: " + key);
        }
      }
      if (root == null || manifest == null || output == null)
        throw new IllegalArgumentException("Informe --dataset-root, --manifest e --output.");
      return new Options(
          root, manifest, taxonomy, output, index, count, size, seed, vertical, consent);
    }
  }
}
