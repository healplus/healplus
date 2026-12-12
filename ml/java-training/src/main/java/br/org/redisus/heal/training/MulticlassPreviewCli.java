package br.org.redisus.heal.training;

import br.org.redisus.heal.offline.MulticlassDatasetAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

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
      AugmentationGrid.write(
          output,
          pixels.image(),
          pixels.mask(),
          palette.colors(),
          options.count,
          options.size,
          options.seed,
          options.verticalFlip);
      System.out.println("Grade local gerada com " + options.count + " variações.");
      return 0;
    } catch (IOException | IllegalArgumentException failure) {
      System.err.println(
          "Falha ao gerar o preview. Confira os caminhos, a taxonomia e os limites informados.");
      return 2;
    }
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
