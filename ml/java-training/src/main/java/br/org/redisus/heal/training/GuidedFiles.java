package br.org.redisus.heal.training;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/** Local artifacts are staged beside their destination. Validation files are create-only. */
final class GuidedFiles {
  private GuidedFiles() {}

  @FunctionalInterface
  interface Writer {
    void write(Path temporary) throws IOException;
  }

  static Path destination(Path path) throws IOException {
    Path output = path.toAbsolutePath().normalize();
    Path existing = output;
    while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS))
      existing = existing.getParent();
    if (existing == null || !Files.isDirectory(existing, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Invalid workspace directory");
    return existing.toRealPath().resolve(existing.relativize(output)).normalize();
  }

  static String sha256(Path file) throws IOException {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        byte[] buffer = new byte[65536];
        int length;
        while ((length = input.read(buffer)) >= 0) digest.update(buffer, 0, length);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static void json(Path path, Object value, boolean replace) throws IOException {
    write(
        path,
        replace,
        temp -> TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), value));
  }

  static void png(Path path, BufferedImage image, boolean replace) throws IOException {
    write(
        path,
        replace,
        temp -> {
          if (!ImageIO.write(image, "PNG", temp.toFile())) throw new IOException("PNG unavailable");
        });
  }

  static void write(Path path, boolean replace, Writer writer) throws IOException {
    Path target = path.toAbsolutePath().normalize();
    Path parent = target.getParent();
    if (parent == null || Files.isSymbolicLink(parent) || Files.isSymbolicLink(target))
      throw new IOException("Unsafe artifact path");
    Files.createDirectories(parent);
    Path temp = Files.createTempFile(parent, ".guided-", ".part");
    try {
      writer.write(temp);
      if (!replace) {
        Files.move(temp, target);
        return;
      }
      try {
        Files.move(
            temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException unsupported) {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  static String groupLabel(String label) {
    if (!label.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} _.-]{0,79}"))
      throw new TrainingFailure(
          "Use um código curto para o grupo de origem, sem caminhos ou identificadores pessoais.");
    return label;
  }

  static BufferedImage binaryMask(byte[][] values, int width, int height) {
    BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    if (values.length != height)
      throw new IllegalArgumentException("mask must match normalized image dimensions");
    for (int y = 0; y < height; y++) {
      if (values[y] == null || values[y].length != width)
        throw new IllegalArgumentException("mask must match normalized image dimensions");
      for (int x = 0; x < width; x++)
        output.getRaster().setSample(x, y, 0, values[y][x] == 0 ? 0 : 255);
    }
    return output;
  }

  static BufferedImage labelMask(byte[][] values, int width, int height) {
    BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    if (values.length != height)
      throw new IllegalArgumentException("mask must match normalized image dimensions");
    for (int y = 0; y < height; y++) {
      if (values[y] == null || values[y].length != width)
        throw new IllegalArgumentException("mask must match normalized image dimensions");
      for (int x = 0; x < width; x++) {
        int value = Byte.toUnsignedInt(values[y][x]);
        if (value != 0 && value != 1 && value != 255)
          throw new IllegalArgumentException("pseudo mask values must be 0, 1, or 255");
        output.getRaster().setSample(x, y, 0, value);
      }
    }
    return output;
  }

  static BufferedImage readImage(Path path) throws IOException {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
        || Files.size(path) > 64L * 1024 * 1024) throw new IOException("image or mask is invalid");
    try (ImageInputStream input = ImageIO.createImageInputStream(path.toFile())) {
      if (input == null) throw new IOException("image could not be decoded");
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw new IOException("image could not be decoded");
      ImageReader reader = readers.next();
      try {
        reader.setInput(input, true, true);
        int width = reader.getWidth(0), height = reader.getHeight(0);
        if (width < 1
            || height < 1
            || width > 16384
            || height > 16384
            || width * (long) height > 30_000_000L)
          throw new IOException("image or mask dimensions are invalid");
        BufferedImage image = reader.read(0);
        if (image == null) throw new IOException("image could not be decoded");
        return image;
      } finally {
        reader.dispose();
      }
    }
  }
}
