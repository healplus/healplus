package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Per-file image and indexed-mask measurements used by the segmentation audit. */
final class SegmentationAuditProperties {
  private static final double SMALL_COMPONENT_RATIO = 0.0005;
  private static final double BLUR_VARIANCE_WARNING = 40.0;
  private static final double EXPOSURE_RATIO_WARNING = 0.30;
  private static final double SPECULAR_RATIO_WARNING = 0.05;

  private SegmentationAuditProperties() {}

  static Map<String, Object> image(Path path) throws IOException {
    Mat source = DatasetImages.readOpenCvUnchanged(path);
    try {
      int width = source.cols();
      int height = source.rows();
      int channels = source.channels();
      Mat gray = new Mat();
      Mat rgb = new Mat();
      Mat hsv = new Mat();
      Mat laplacian = new Mat();
      MatOfDouble mean = new MatOfDouble();
      MatOfDouble deviation = new MatOfDouble();
      try {
        if (channels == 1) {
          source.copyTo(gray);
          Imgproc.cvtColor(source, rgb, Imgproc.COLOR_GRAY2RGB);
        } else {
          Mat bgr = source;
          if (channels == 4) {
            bgr = new Mat();
            Imgproc.cvtColor(source, bgr, Imgproc.COLOR_BGRA2BGR);
          }
          try {
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.cvtColor(bgr, rgb, Imgproc.COLOR_BGR2RGB);
          } finally {
            if (channels == 4) bgr.release();
          }
        }
        Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV);
        Imgproc.Laplacian(gray, laplacian, CvType.CV_64F);
        Core.meanStdDev(laplacian, mean, deviation);
        double blurVariance = square(deviation.toArray()[0]);
        long pixels = (long) width * height;
        long underexposed = countAtMost(gray, 12);
        long overexposed = countAtLeast(gray, 243);
        long specular = countSpecular(hsv);
        double underexposedRatio = underexposed / (double) pixels;
        double overexposedRatio = overexposed / (double) pixels;
        double specularRatio = specular / (double) pixels;
        boolean[] exif = exifFlags(path);

        var warnings = new ArrayList<String>();
        if (channels != 3 && channels != 4) warnings.add("unexpected_image_channels");
        if (blurVariance < BLUR_VARIANCE_WARNING) warnings.add("possible_blur");
        if (underexposedRatio > EXPOSURE_RATIO_WARNING) warnings.add("possible_underexposure");
        if (overexposedRatio > EXPOSURE_RATIO_WARNING) warnings.add("possible_overexposure");
        if (specularRatio > SPECULAR_RATIO_WARNING) warnings.add("possible_specular_reflection");
        if (exif[1]) warnings.add("gps_exif_present");

        var result = new LinkedHashMap<String, Object>();
        result.put("width", width);
        result.put("height", height);
        result.put("channels", channels);
        result.put("format", imageFormat(path));
        result.put("has_exif", exif[0]);
        result.put("has_gps_exif", exif[1]);
        result.put("blur_variance", round(blurVariance, 4));
        result.put("underexposed_ratio", round(underexposedRatio, 6));
        result.put("overexposed_ratio", round(overexposedRatio, 6));
        result.put("specular_ratio", round(specularRatio, 6));
        result.put("warnings", warnings);
        return result;
      } finally {
        gray.release();
        rgb.release();
        hsv.release();
        laplacian.release();
        mean.release();
        deviation.release();
      }
    } finally {
      source.release();
    }
  }

  static Map<String, Object> mask(Path path, int width, int height, MaskTaxonomy taxonomy)
      throws IOException {
    Mat raw = DatasetImages.readOpenCvUnchanged(path);
    try {
      int w = raw.cols();
      int h = raw.rows();
      int channels = raw.channels();
      boolean indexed = channels == 1;
      var warnings = new ArrayList<String>();
      if (channels == 3 || channels == 4) {
        Mat first = new Mat(), second = new Mat(), third = new Mat(), difference = new Mat();
        try {
          Core.extractChannel(raw, first, 0);
          Core.extractChannel(raw, second, 1);
          Core.extractChannel(raw, third, 2);
          Core.compare(first, second, difference, Core.CMP_NE);
          boolean equal = Core.countNonZero(difference) == 0;
          Core.compare(second, third, difference, Core.CMP_NE);
          indexed = equal && Core.countNonZero(difference) == 0;
          if (indexed) warnings.add("redundant_mask_channels");
        } finally {
          first.release();
          second.release();
          third.release();
          difference.release();
        }
      }
      if (!indexed) {
        warnings.add("mask_not_indexed_single_channel");
        var result = new LinkedHashMap<String, Object>();
        result.put("width", w);
        result.put("height", h);
        result.put("class_values", List.of());
        result.put("class_pixel_counts", Map.of());
        result.put("foreground_ratio", null);
        result.put("ignore_ratio", null);
        result.put("components_per_class", Map.of());
        result.put("small_components_per_class", Map.of());
        result.put("warnings", warnings);
        return result;
      }

      Mat plane = new Mat();
      if (channels == 1) raw.copyTo(plane);
      else Core.extractChannel(raw, plane, 0);
      try {
        var counts = histogram(plane);
        boolean unexpected =
            counts.keySet().stream()
                .anyMatch(value -> value != taxonomy.ignoreIndex() && !taxonomy.valid(value));
        if (unexpected) warnings.add("unexpected_mask_values");
        if (width > 0 && height > 0 && (w != width || h != height))
          warnings.add("image_mask_size_mismatch");

        int total = w * h;
        int ignorePixels = counts.getOrDefault(taxonomy.ignoreIndex(), 0);
        int backgroundPixels = counts.getOrDefault(0, 0);
        int validPixels = Math.max(total - ignorePixels, 0);
        int foregroundPixels = 0;
        for (int value = 1; value < taxonomy.size(); value++) {
          foregroundPixels += counts.getOrDefault(value, 0);
        }
        if (foregroundPixels == 0) warnings.add("empty_foreground_mask");
        if (validPixels > 0 && backgroundPixels == 0) warnings.add("fully_filled_foreground_mask");

        int minimumArea = Math.max(4, (int) (total * SMALL_COMPONENT_RATIO));
        var componentsPerClass = new TreeMap<String, Integer>();
        var smallComponentsPerClass = new TreeMap<String, Integer>();
        for (int value = 1; value < taxonomy.size(); value++) {
          int[] areas = componentAreas(plane, value);
          int smallCount = 0;
          for (int area : areas) if (area < minimumArea) smallCount++;
          componentsPerClass.put(Integer.toString(value), areas.length);
          smallComponentsPerClass.put(Integer.toString(value), smallCount);
          if (areas.length > 1) warnings.add("disconnected_components_class_" + value);
          if (smallCount > 0) warnings.add("small_components_class_" + value);
        }

        var classPixelCounts = new TreeMap<String, Integer>();
        counts.forEach((value, count) -> classPixelCounts.put(value.toString(), count));
        var classValues = List.copyOf(counts.keySet());
        var result = new LinkedHashMap<String, Object>();
        result.put("width", w);
        result.put("height", h);
        result.put("class_values", classValues);
        result.put("class_pixel_counts", classPixelCounts);
        result.put(
            "foreground_ratio", round(foregroundPixels / (double) Math.max(validPixels, 1), 6));
        result.put("ignore_ratio", round(ignorePixels / (double) Math.max(total, 1), 6));
        result.put("components_per_class", componentsPerClass);
        result.put("small_components_per_class", smallComponentsPerClass);
        result.put("warnings", warnings.stream().distinct().sorted().toList());
        return result;
      } finally {
        plane.release();
      }
    } finally {
      raw.release();
    }
  }

  static String sha256(Path path) throws IOException {
    var digest = ArtifactFetcher.sha256();
    try (var input = new DigestInputStream(Files.newInputStream(path), digest)) {
      byte[] buffer = new byte[1024 * 1024];
      while (input.read(buffer) != -1) {
        // The digest stream updates the checksum while reading.
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  static long differenceHash(Path path) throws IOException {
    return GrayResampling.differenceHash(DatasetImages.read(path));
  }

  private static TreeMap<Integer, Integer> histogram(Mat plane) throws IOException {
    var counts = new TreeMap<Integer, Integer>();
    int pixels = plane.rows() * plane.cols();
    if (plane.depth() == CvType.CV_8U) {
      byte[] values = new byte[pixels];
      plane.get(0, 0, values);
      for (byte value : values) counts.merge(Byte.toUnsignedInt(value), 1, Integer::sum);
    } else if (plane.depth() == CvType.CV_16U) {
      short[] values = new short[pixels];
      plane.get(0, 0, values);
      for (short value : values) counts.merge(Short.toUnsignedInt(value), 1, Integer::sum);
    } else {
      throw new IOException("unsupported_mask_depth");
    }
    return counts;
  }

  private static int[] componentAreas(Mat plane, int value) {
    Mat binary = new Mat();
    Mat labels = new Mat();
    Mat stats = new Mat();
    Mat centroids = new Mat();
    try {
      Core.compare(plane, new Scalar(value), binary, Core.CMP_EQ);
      int count =
          Imgproc.connectedComponentsWithStats(binary, labels, stats, centroids, 8, CvType.CV_32S);
      int[] areas = new int[Math.max(0, count - 1)];
      for (int label = 1; label < count; label++)
        areas[label - 1] = (int) stats.get(label, Imgproc.CC_STAT_AREA)[0];
      return areas;
    } finally {
      binary.release();
      labels.release();
      stats.release();
      centroids.release();
    }
  }

  private static long countAtMost(Mat source, int threshold) {
    Mat selected = new Mat();
    try {
      Core.compare(source, new Scalar(threshold), selected, Core.CMP_LE);
      return Core.countNonZero(selected);
    } finally {
      selected.release();
    }
  }

  private static long countAtLeast(Mat source, int threshold) {
    Mat selected = new Mat();
    try {
      Core.compare(source, new Scalar(threshold), selected, Core.CMP_GE);
      return Core.countNonZero(selected);
    } finally {
      selected.release();
    }
  }

  private static long countSpecular(Mat hsv) {
    Mat saturation = new Mat();
    Mat value = new Mat();
    Mat lowSaturation = new Mat();
    Mat highValue = new Mat();
    Mat selected = new Mat();
    try {
      Core.extractChannel(hsv, saturation, 1);
      Core.extractChannel(hsv, value, 2);
      Core.compare(saturation, new Scalar(30), lowSaturation, Core.CMP_LE);
      Core.compare(value, new Scalar(245), highValue, Core.CMP_GE);
      Core.bitwise_and(lowSaturation, highValue, selected);
      return Core.countNonZero(selected);
    } finally {
      saturation.release();
      value.release();
      lowSaturation.release();
      highValue.release();
      selected.release();
    }
  }

  static boolean[] exifFlags(Path path) {
    // ImageIO's generic metadata trees can report implementation nodes rather than actual EXIF
    // tags.
    // Keep extraction limited to presence flags; no metadata value is retained or emitted.
    boolean[] flags = {false, false};
    try {
      byte[] bytes = readMetadataBytes(path);
      byte[] exif = exifPayload(bytes);
      if (exif != null) {
        flags[0] = hasAnyTiffFields(exif);
        flags[1] = hasGpsIfd(exif);
      }
    } catch (IOException ignored) {
      // Metadata inspection cannot make an otherwise decodable image fail.
    }
    return flags;
  }

  static int exifOrientation(Path path) {
    try {
      byte[] tiff = exifPayload(readMetadataBytes(path));
      return tiff == null ? 1 : (int) findTiffTag(tiff, 274, 1);
    } catch (IOException ignored) {
      return 1;
    }
  }

  private static byte[] readMetadataBytes(Path path) throws IOException {
    try (var input = Files.newInputStream(path)) {
      byte[] bytes = input.readNBytes(64 * 1024 * 1024 + 1);
      return bytes.length > 64 * 1024 * 1024 ? new byte[0] : bytes;
    }
  }

  private static byte[] exifPayload(byte[] bytes) {
    if (bytes.length >= 4 && u(bytes, 0) == 0xff && u(bytes, 1) == 0xd8) {
      for (int i = 2; i + 4 < bytes.length; ) {
        if (u(bytes, i) != 0xff) break;
        int marker = u(bytes, i + 1);
        if (marker == 0xda || marker == 0xd9) break;
        int length = (u(bytes, i + 2) << 8) | u(bytes, i + 3);
        if (length < 2 || i + 2 + length > bytes.length) break;
        if (marker == 0xe1 && length >= 8 && ascii(bytes, i + 4, "Exif\0\0"))
          return slice(bytes, i + 10, i + 2 + length);
        i += 2 + length;
      }
    }
    if (bytes.length >= 8 && ascii(bytes, 0, "II*\0")
        || bytes.length >= 8 && ascii(bytes, 0, "MM\0*")) return bytes;
    if (bytes.length >= 8 && ascii(bytes, 0, "\u0089PNG\r\n\u001a\n")) {
      for (int i = 8; i + 12 <= bytes.length; ) {
        int length = bigEndian(bytes, i);
        if (length < 0 || i + 12L + length > bytes.length) break;
        if (ascii(bytes, i + 4, "eXIf")) return slice(bytes, i + 8, i + 8 + length);
        i += 12 + length;
      }
    }
    if (bytes.length >= 12 && ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WEBP")) {
      for (int i = 12; i + 8 <= bytes.length; ) {
        int length = littleEndian(bytes, i + 4);
        if (length < 0 || i + 8L + length > bytes.length) break;
        if (ascii(bytes, i, "EXIF")) {
          int start = i + 8;
          if (length >= 6 && ascii(bytes, start, "Exif\0\0")) start += 6;
          return slice(bytes, start, i + 8 + length);
        }
        i += 8 + length + (length & 1);
      }
    }
    return null;
  }

  private static boolean hasGpsIfd(byte[] tiff) {
    return findTiffTag(tiff, 34853, 0) != 0;
  }

  private static boolean hasAnyTiffFields(byte[] tiff) {
    if (tiff.length < 8) return false;
    boolean little;
    if (ascii(tiff, 0, "II")) little = true;
    else if (ascii(tiff, 0, "MM")) little = false;
    else return false;
    int ifd = (int) readUnsigned(tiff, 4, 4, little);
    if (!inside(tiff, ifd, 2)) return false;
    int count = (int) readUnsigned(tiff, ifd, 2, little);
    return count > 0 && inside(tiff, ifd + 2, count * 12);
  }

  private static long findTiffTag(byte[] tiff, int tag, long defaultValue) {
    if (tiff.length < 8) return defaultValue;
    boolean little;
    if (ascii(tiff, 0, "II")) little = true;
    else if (ascii(tiff, 0, "MM")) little = false;
    else return defaultValue;
    int ifd = (int) readUnsigned(tiff, 4, 4, little);
    if (!inside(tiff, ifd, 2)) return defaultValue;
    int count = (int) readUnsigned(tiff, ifd, 2, little);
    for (int i = 0; i < count; i++) {
      int entry = ifd + 2 + 12 * i;
      if (!inside(tiff, entry, 12)) return defaultValue;
      if (readUnsigned(tiff, entry, 2, little) == tag) {
        int type = (int) readUnsigned(tiff, entry + 2, 2, little);
        long entries = readUnsigned(tiff, entry + 4, 4, little);
        if (tag == 34853) return 1;
        if (type == 3 && entries == 1) return readUnsigned(tiff, entry + 8, 2, little);
        return defaultValue;
      }
    }
    return defaultValue;
  }

  private static boolean inside(byte[] bytes, int offset, int length) {
    return offset >= 0 && length >= 0 && offset + (long) length <= bytes.length;
  }

  private static long readUnsigned(byte[] bytes, int offset, int length, boolean little) {
    long value = 0;
    for (int i = 0; i < length; i++) {
      int index = little ? offset + length - 1 - i : offset + i;
      value = (value << 8) | u(bytes, index);
    }
    return value;
  }

  private static int u(byte[] bytes, int index) {
    return Byte.toUnsignedInt(bytes[index]);
  }

  private static boolean ascii(byte[] bytes, int offset, String value) {
    if (!inside(bytes, offset, value.length())) return false;
    for (int i = 0; i < value.length(); i++)
      if (bytes[offset + i] != (byte) value.charAt(i)) return false;
    return true;
  }

  private static int bigEndian(byte[] bytes, int offset) {
    return (u(bytes, offset) << 24)
        | (u(bytes, offset + 1) << 16)
        | (u(bytes, offset + 2) << 8)
        | u(bytes, offset + 3);
  }

  private static int littleEndian(byte[] bytes, int offset) {
    return u(bytes, offset)
        | (u(bytes, offset + 1) << 8)
        | (u(bytes, offset + 2) << 16)
        | (u(bytes, offset + 3) << 24);
  }

  private static byte[] slice(byte[] bytes, int from, int to) {
    return java.util.Arrays.copyOfRange(bytes, from, to);
  }

  private static String imageFormat(Path path) throws IOException {
    try (var input = javax.imageio.ImageIO.createImageInputStream(path.toFile())) {
      if (input != null) {
        var readers = javax.imageio.ImageIO.getImageReaders(input);
        if (readers.hasNext()) {
          var reader = readers.next();
          try {
            return reader.getFormatName().toUpperCase(java.util.Locale.ROOT);
          } finally {
            reader.dispose();
          }
        }
      }
    }
    return DatasetImages.extension(path).toUpperCase(java.util.Locale.ROOT);
  }

  private static double square(double value) {
    return value * value;
  }

  private static double round(double value, int places) {
    double scale = Math.pow(10, places);
    return Math.round(value * scale) / scale;
  }
}
