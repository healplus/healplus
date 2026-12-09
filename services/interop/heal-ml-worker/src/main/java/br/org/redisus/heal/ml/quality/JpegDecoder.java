package br.org.redisus.heal.ml.quality;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.imgcodecs.Imgcodecs;

/**
 * Bounded decoding of untrusted JPEGs, mirroring {@code src/image_quality/decoder.py}.
 *
 * <p>Dimensions, component count and multi-picture markers are read from the JPEG header before
 * any pixel is allocated. OpenCV then decodes with the EXIF orientation applied, as
 * {@code ImageOps.exif_transpose} does in Python. Metadata is never retained.
 */
public final class JpegDecoder {

  public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
  public static final long MAX_IMAGE_PIXELS = 12_000_000L;
  public static final int MIN_SIDE = 16;

  /** Decoded pixels in OpenCV's BGR order; the caller releases {@link #bgr()}. */
  public record DecodedImage(Mat bgr, int width, int height, boolean monochrome) {}

  /** Stable reason codes, safe to log and to store in {@code Task.statusReason}. */
  public static final class UnreadableImageException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String reason;

    UnreadableImageException(String reason) {
      super(reason, null, false, false);
      this.reason = reason;
    }

    public String reason() {
      return reason;
    }
  }

  private record Header(int width, int height, int components) {}

  private JpegDecoder() {}

  public static DecodedImage decode(byte[] raw, String contentType) {
    OpenCvRuntime.load();
    if (!"image/jpeg".equals(contentType)) {
      throw new UnreadableImageException("image_unsupported_type");
    }
    if (raw == null || raw.length == 0 || raw.length > MAX_IMAGE_BYTES) {
      throw new UnreadableImageException("image_size_out_of_bounds");
    }
    Header header = readHeader(raw);
    if ((long) header.width() * header.height() > MAX_IMAGE_PIXELS) {
      throw new UnreadableImageException("image_too_many_pixels");
    }
    if (Math.min(header.width(), header.height()) < MIN_SIDE) {
      throw new UnreadableImageException("image_too_small");
    }
    if (header.components() != 1 && header.components() != 3) {
      // CMYK and other layouts: Python rejects anything that is not RGB or grayscale.
      throw new UnreadableImageException("image_unsupported_color");
    }
    MatOfByte encoded = new MatOfByte(raw);
    Mat bgr = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR);
    encoded.release();
    if (bgr.empty()) {
      bgr.release();
      throw new UnreadableImageException("image_unreadable");
    }
    return new DecodedImage(bgr, bgr.cols(), bgr.rows(), isMonochrome(bgr));
  }

  private static boolean isMonochrome(Mat bgr) {
    java.util.List<Mat> channels = new java.util.ArrayList<>(3);
    Core.split(bgr, channels);
    Mat diff = new Mat();
    try {
      Core.absdiff(channels.get(0), channels.get(1), diff);
      if (Core.countNonZero(diff) != 0) {
        return false;
      }
      Core.absdiff(channels.get(1), channels.get(2), diff);
      return Core.countNonZero(diff) == 0;
    } finally {
      diff.release();
      channels.forEach(Mat::release);
    }
  }

  /** Walks the marker segments up to the first SOF; rejects anything that is not one JPEG. */
  static Header readHeader(byte[] data) {
    if (data.length < 4 || (data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) {
      throw new UnreadableImageException("image_type_mismatch");
    }
    int offset = 2;
    while (offset + 4 <= data.length) {
      if ((data[offset] & 0xFF) != 0xFF) {
        break;
      }
      int marker = data[offset + 1] & 0xFF;
      if (marker == 0xFF) {
        offset++;
        continue;
      }
      if (marker == 0xD9 || marker == 0xDA) {
        break;
      }
      int length = ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
      if (length < 2 || offset + 2 + length > data.length) {
        break;
      }
      int body = offset + 4;
      if (marker == 0xE2 && length >= 6 && data[body] == 'M' && data[body + 1] == 'P'
          && data[body + 2] == 'F' && data[body + 3] == 0) {
        // Multi-picture (MPO) files are a different format for Pillow; refuse them as well.
        throw new UnreadableImageException("image_type_mismatch");
      }
      boolean startOfFrame = marker >= 0xC0 && marker <= 0xCF
          && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
      if (startOfFrame) {
        if (length < 8 || (data[body] & 0xFF) != 8) {
          throw new UnreadableImageException("image_unsupported_color");
        }
        int height = ((data[body + 1] & 0xFF) << 8) | (data[body + 2] & 0xFF);
        int width = ((data[body + 3] & 0xFF) << 8) | (data[body + 4] & 0xFF);
        return new Header(width, height, data[body + 5] & 0xFF);
      }
      offset += 2 + length;
    }
    throw new UnreadableImageException("image_unreadable");
  }
}
