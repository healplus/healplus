package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.clinical.web.ApiException;
import java.util.Locale;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.imgcodecs.Imgcodecs;

/**
 * An uploaded clinical image after validation and sanitising: the bytes are the decoded pixels
 * re-encoded without metadata (EXIF, GPS, embedded thumbnails), with the camera orientation applied.
 *
 * @param content sanitised bytes; what is hashed, analysed and never stored
 * @param width pixel width after orientation
 * @param height pixel height after orientation
 */
record UploadedImage(byte[] content, String mimeType, String extension, int width, int height) {

  /**
   * Same rules as the Python upload validation: size, real format (JPEG, PNG or WebP by content),
   * pixel budget, declared type and file extension, then a lossless-as-possible re-encode.
   */
  static UploadedImage validate(byte[] raw, String declaredMime, String filename, int maxBytes, int maxMegapixels) {
    if (raw.length == 0) {
      throw new ApiException(400, "empty image upload");
    }
    if (raw.length > maxBytes) {
      throw new ApiException(413, "uploaded image exceeds maximum size");
    }
    ImageHeaders.Format format = ImageHeaders.format(raw);
    if (format == null) {
      throw ImageHeaders.knownUnsupported(raw)
          ? new ApiException(415, "unsupported image format")
          : new ApiException(415, "uploaded file is not a valid image");
    }
    ImageHeaders.Size size = ImageHeaders.size(raw, format)
        .orElseThrow(() -> new ApiException(415, "uploaded file is not a valid image"));
    if (size.width() <= 0 || size.height() <= 0) {
      throw new ApiException(415, "invalid image dimensions");
    }
    if ((long) size.width() * size.height() > (long) maxMegapixels * 1_000_000L) {
      throw new ApiException(413, "image resolution exceeds maximum megapixels");
    }
    String declared = declaredMime == null ? "" : declaredMime.strip().toLowerCase(Locale.ROOT);
    if (!declared.isEmpty() && !declared.equals(format.mimeType) && !declared.equals("application/octet-stream")) {
      throw new ApiException(415, "declared mime type does not match image content");
    }
    String extension = extensionOf(filename);
    if (!extension.isEmpty() && !extension.equals(format.extension)
        && !(format == ImageHeaders.Format.JPEG && extension.equals(".jpeg"))) {
      throw new ApiException(415, "file extension does not match image content");
    }

    Mat decoded = Imgcodecs.imdecode(new MatOfByte(raw), Imgcodecs.IMREAD_COLOR);
    try {
      if (decoded.empty()) {
        throw new ApiException(415, "uploaded file is not a valid image");
      }
      MatOfByte encoded = new MatOfByte();
      MatOfInt params = switch (format) {
        case JPEG -> new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 95, Imgcodecs.IMWRITE_JPEG_OPTIMIZE, 1);
        case PNG -> new MatOfInt(Imgcodecs.IMWRITE_PNG_COMPRESSION, 6);
        // A quality above 100 selects lossless WebP, so sanitising never degrades the pixels.
        case WEBP -> new MatOfInt(Imgcodecs.IMWRITE_WEBP_QUALITY, 101);
      };
      if (!Imgcodecs.imencode(format.extension, decoded, encoded, params)) {
        throw new ApiException(415, "uploaded file is not a valid image");
      }
      return new UploadedImage(encoded.toArray(), format.mimeType, format.extension, decoded.cols(), decoded.rows());
    } finally {
      decoded.release();
    }
  }

  private static String extensionOf(String filename) {
    if (filename == null) {
      return "";
    }
    String name = filename.substring(Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
    int dot = name.lastIndexOf('.');
    return dot <= 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
  }
}
