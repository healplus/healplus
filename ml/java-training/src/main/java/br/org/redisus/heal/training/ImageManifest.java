package br.org.redisus.heal.training;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import tools.jackson.databind.JsonNode;

final class ImageManifest {
  private ImageManifest() {}

  static Dataset read(Path source, double min, double max) throws IOException {
    return read(source, min, max, null);
  }

  static Dataset read(Path source, double min, double max, DatasetProvenance.Collector provenance) throws IOException {
    if (!Files.isRegularFile(source) || Files.size(source) > 32L * 1024 * 1024) {
      throw new IOException("Informe um manifesto JSONL local de até 32 MiB.");
    }
    var samples = new ArrayList<Sample>();
    var hashes = new HashSet<String>();
    var fingerprint = digest();
    var ratios = new ArrayList<Double>();
    int missing = 0;
    int invalid = 0;
    int differentSize = 0;
    int outOfRange = 0;
    int records = 0;
    try (var reader = Files.newBufferedReader(source, StandardCharsets.UTF_8)) {
      String line;
      while ((line = reader.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        records++;
        if (records > 100_000) {
          throw new IOException("O manifesto excede 100 mil registros.");
        }
        JsonNode row = TrainingCli.JSON.readTree(line);
        if (!row.isObject() || !row.path("image").isString() || !row.path("mask").isString()
            || row.path("image").asString().isBlank() || row.path("mask").asString().isBlank()) {
          invalid++;
          continue;
        }
        if (provenance != null) {
          provenance.add(row);
        }
        Path image = Path.of(row.path("image").asString());
        Path mask = Path.of(row.path("mask").asString());
        if (!Files.isRegularFile(image) || !Files.isRegularFile(mask)) {
          missing++;
          continue;
        }
        BufferedImage imagePixels;
        BufferedImage maskPixels;
        byte[] imageDigest;
        byte[] maskDigest;
        try {
          byte[] imageBytes = imageBytes(image);
          byte[] maskBytes = imageBytes(mask);
          imageDigest = digest().digest(imageBytes);
          String hash = HexFormat.of().formatHex(imageDigest);
          if (row.hasNonNull("image_sha256") && !hash.equalsIgnoreCase(row.path("image_sha256").asString(""))) {
            invalid++;
            continue;
          }
          hashes.add(hash);
          imagePixels = decode(imageBytes);
          maskPixels = decode(maskBytes);
          maskDigest = digest().digest(maskBytes);
        } catch (IOException failure) {
          invalid++;
          continue;
        }
        if (imagePixels.getWidth() != maskPixels.getWidth() || imagePixels.getHeight() != maskPixels.getHeight()) {
          differentSize++;
          continue;
        }
        int count = 0;
        int width = maskPixels.getWidth();
        int height = maskPixels.getHeight();
        for (int y = 0; y < height; y++) {
          for (int x = 0; x < width; x++) {
            if (maskValue(maskPixels, x, y) > 0) {
              count++;
            }
          }
        }
        double ratio = (double) count / (width * height);
        ratios.add(ratio);
        if (ratio < min || ratio > max) {
          outOfRange++;
        }
        fingerprint.update(imageDigest);
        fingerprint.update(maskDigest);
        samples.add(new Sample(image, mask, imageDigest, maskDigest));
      }
    }
    ratios.sort(Double::compare);
    var report = new Audit(records, missing, differentSize, invalid, outOfRange,
        missing + differentSize + invalid + outOfRange, ratios.isEmpty() ? null : ratios.getFirst(),
        ratios.isEmpty() ? null : ratios.get(ratios.size() / 2), ratios.isEmpty() ? null : ratios.getLast());
    return new Dataset(List.copyOf(samples), java.util.Set.copyOf(hashes),
        HexFormat.of().formatHex(fingerprint.digest()), report);
  }

  static byte[] imageBytes(Path path) throws IOException {
    int limit = 64 * 1024 * 1024;
    if (Files.size(path) > limit) {
      throw new IOException("Imagem acima do limite de tamanho.");
    }
    try (var stream = Files.newInputStream(path)) {
      byte[] bytes = stream.readNBytes(limit + 1);
      if (bytes.length > limit) {
        throw new IOException("Imagem acima do limite de tamanho.");
      }
      return bytes;
    }
  }

  private static BufferedImage decode(byte[] contents) throws IOException {
    try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(contents))) {
      var readers = ImageIO.getImageReaders(stream);
      if (!readers.hasNext()) {
        throw new IOException("Formato de imagem ou máscara não reconhecido.");
      }
      var reader = readers.next();
      try {
        reader.setInput(stream, true, true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        checkDimensions(width, height);
        return reader.read(0);
      } finally {
        reader.dispose();
      }
    }
  }

  static void checkDimensions(int width, int height) throws IOException {
    if (width < 1 || height < 1 || width > 16_384 || height > 16_384 || (long) width * height > 40_000_000) {
      throw new IOException("Dimensões de imagem acima do limite.");
    }
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 indisponível", failure);
    }
  }

  static int maskValue(BufferedImage image, int x, int y) {
    if (image.getColorModel().getColorSpace().getType() == java.awt.color.ColorSpace.TYPE_GRAY
        && !(image.getColorModel() instanceof java.awt.image.IndexColorModel)) {
      return Math.min(255, image.getRaster().getSample(x, y, 0));
    }
    return luminance(image.getRGB(x, y));
  }

  static int luminance(int rgb) {
    return (19595 * ((rgb >>> 16) & 255) + 38470 * ((rgb >>> 8) & 255) + 7471 * (rgb & 255) + 32768) >> 16;
  }

  record Sample(Path image, Path mask, byte[] imageHash, byte[] maskHash) {
    BufferedImage imagePixels() throws IOException {
      return verifiedPixels(image, imageHash);
    }

    BufferedImage maskPixels() throws IOException {
      return verifiedPixels(mask, maskHash);
    }

    private static BufferedImage verifiedPixels(Path path, byte[] expected) throws IOException {
      byte[] bytes = imageBytes(path);
      if (!MessageDigest.isEqual(digest().digest(bytes), expected)) {
        throw new IOException("Um arquivo do manifesto mudou após a auditoria.");
      }
      return decode(bytes);
    }
  }

  record Dataset(List<Sample> samples, java.util.Set<String> hashes, String fingerprint, Audit audit) {}
  record Audit(int records, int missingFiles, int sizeMismatches, int invalidFiles, int ratioWarnings, int failures,
      Double positiveRatioMin, Double positiveRatioMedian, Double positiveRatioMax) {
    boolean hasUnusableFiles() {
      return missingFiles != 0 || sizeMismatches != 0 || invalidFiles != 0;
    }
  }
}
