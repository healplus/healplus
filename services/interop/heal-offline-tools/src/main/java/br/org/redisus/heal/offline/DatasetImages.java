package br.org.redisus.heal.offline;

import br.org.redisus.heal.wound.OpenCv;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.imgcodecs.Imgcodecs;

final class DatasetImages {
  private static final Set<String> MASK_EXTENSIONS = Set.of("png", "jpg", "jpeg", "bmp", "tif", "tiff");
  private static final long MAX_PIXELS = 40_000_000;
  private static final int MAX_SIDE = 16_384;

  private DatasetImages() {}

  static List<Path> list(Path root, boolean includeWebp) throws IOException {
    if (!Files.isDirectory(root)) {
      throw new ToolException("A pasta de imagens não foi encontrada.");
    }
    try (var paths = Files.walk(root)) {
      return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
          .filter(path -> MASK_EXTENSIONS.contains(extension(path)) || (includeWebp && extension(path).equals("webp")))
          .sorted()
          .toList();
    } catch (java.io.UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  static BufferedImage read(Path path) throws IOException {
    try (var input = new FileImageInputStream(path.toFile())) {
      var readers = ImageIO.getImageReaders(input);
      if (readers.hasNext()) {
        var reader = readers.next();
        try {
          reader.setInput(input, true, true);
          validateSize(reader.getWidth(0), reader.getHeight(0));
          return reader.read(0);
        } finally {
          reader.dispose();
        }
      }
    }
    if (extension(path).equals("webp")) {
      return readWebp(path);
    }
    throw new IOException("undecodable_image");
  }

  static Mat readOpenCvColor(Path path) throws IOException {
    return readOpenCv(path, Imgcodecs.IMREAD_COLOR);
  }

  static Mat readOpenCvUnchanged(Path path) throws IOException {
    return readOpenCv(path, Imgcodecs.IMREAD_UNCHANGED);
  }

  private static Mat readOpenCv(Path path, int mode) throws IOException {
    int byteLimit = 64 * 1024 * 1024;
    byte[] bytes;
    try (var source = Files.newInputStream(path)) {
      bytes = source.readNBytes(byteLimit + 1);
    }
    if (bytes.length > byteLimit) {
      throw new IOException("image_limit");
    }
    if (extension(path).equals("webp")) {
      validateWebpHeader(Arrays.copyOfRange(bytes, 0, Math.min(30, bytes.length)));
    } else {
      try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
        var readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) {
          throw new IOException("undecodable_image");
        }
        var reader = readers.next();
        try {
          reader.setInput(input, true, true);
          validateSize(reader.getWidth(0), reader.getHeight(0));
        } finally {
          reader.dispose();
        }
      }
    }
    OpenCv.load();
    var encoded = new MatOfByte(bytes);
    try {
      Mat result = Imgcodecs.imdecode(encoded, mode);
      try {
        validateSize(result.cols(), result.rows());
        return result;
      } catch (IOException failure) {
        result.release();
        throw failure;
      }
    } catch (org.opencv.core.CvException failure) {
      throw new IOException("undecodable_image");
    } finally {
      encoded.release();
    }
  }

  private static BufferedImage readWebp(Path path) throws IOException {
    // OpenCV supports WebP but takes a native filesystem path. Decode bytes for Unicode paths on Windows.
    try (var input = Files.newInputStream(path)) {
      byte[] header = input.readNBytes(30);
      validateWebpHeader(header);
      int maximum = 64 * 1024 * 1024;
      byte[] tail = input.readNBytes(maximum - header.length + 1);
      if (tail.length > maximum - header.length) {
        throw new IOException("image_limit");
      }
      byte[] content = java.util.Arrays.copyOf(header, header.length + tail.length);
      System.arraycopy(tail, 0, content, header.length, tail.length);
      OpenCv.load();
      var encoded = new org.opencv.core.MatOfByte(content);
      try {
        var decoded = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR | Imgcodecs.IMREAD_IGNORE_ORIENTATION);
        try {
          if (decoded.empty()) {
            throw new IOException("undecodable_image");
          }
          validateSize(decoded.cols(), decoded.rows());
          var image = new BufferedImage(decoded.cols(), decoded.rows(), BufferedImage.TYPE_3BYTE_BGR);
          decoded.get(0, 0, ((java.awt.image.DataBufferByte) image.getRaster().getDataBuffer()).getData());
          return image;
        } finally {
          decoded.release();
        }
      } catch (org.opencv.core.CvException failure) {
        throw new IOException("undecodable_image");
      } finally {
        encoded.release();
      }
    }
  }

  private static void validateWebpHeader(byte[] header) throws IOException {
    if (header.length != 30 || !ascii(header, 0, 4).equals("RIFF") || !ascii(header, 8, 4).equals("WEBP")) {
      throw new IOException("undecodable_image");
    }
    switch (ascii(header, 12, 4)) {
      case "VP8X" -> validateSize(littleEndian(header, 24, 3) + 1, littleEndian(header, 27, 3) + 1);
      case "VP8L" -> {
        int packed = littleEndian(header, 21, 4);
        validateSize((packed & 0x3fff) + 1, ((packed >>> 14) & 0x3fff) + 1);
      }
      case "VP8 " -> validateSize(littleEndian(header, 26, 2) & 0x3fff, littleEndian(header, 28, 2) & 0x3fff);
      default -> throw new IOException("undecodable_image");
    }
  }

  private static String ascii(byte[] bytes, int start, int length) {
    return new String(bytes, start, length, java.nio.charset.StandardCharsets.US_ASCII);
  }

  private static int littleEndian(byte[] bytes, int start, int length) {
    int value = 0;
    for (int i = 0; i < length; i++) {
      value |= Byte.toUnsignedInt(bytes[start + i]) << (8 * i);
    }
    return value;
  }

  static void validateSize(int width, int height) throws IOException {
    if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE || (long) width * height > MAX_PIXELS) {
      throw new IOException("image_limit");
    }
  }

  static int luminance(BufferedImage image, int x, int y) {
    if (image.getColorModel().getNumColorComponents() == 1
        && !(image.getColorModel() instanceof IndexColorModel)) {
      return Math.min(255, image.getRaster().getSample(x, y, 0));
    }
    int rgb = image.getRGB(x, y);
    int red = (rgb >> 16) & 255;
    int green = (rgb >> 8) & 255;
    int blue = rgb & 255;
    return (19595 * red + 38470 * green + 7471 * blue + 32768) >> 16;
  }

  static String extension(Path path) {
    String name = path.getFileName().toString();
    int dot = name.lastIndexOf('.');
    return dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
  }

  static String portable(Path path) {
    return path.toString().replace(path.getFileSystem().getSeparator(), "/");
  }
}
