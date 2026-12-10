package br.org.redisus.heal.clinical.wound;

/**
 * Reads the format and pixel size from the first bytes of an image, so oversized or malformed
 * files are refused before a decoder allocates memory for them.
 */
final class ImageHeaders {

  enum Format {
    JPEG("image/jpeg", ".jpg"),
    PNG("image/png", ".png"),
    WEBP("image/webp", ".webp");

    final String mimeType;
    final String extension;

    Format(String mimeType, String extension) {
      this.mimeType = mimeType;
      this.extension = extension;
    }
  }

  record Size(int width, int height) {}

  private ImageHeaders() {}

  static Format format(byte[] b) {
    if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
      return Format.JPEG;
    }
    if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
        && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) {
      return Format.PNG;
    }
    if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
        && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
      return Format.WEBP;
    }
    return null;
  }

  /** Formats that are recognised but not accepted, to answer "unsupported" instead of "invalid". */
  static boolean knownUnsupported(byte[] b) {
    return startsWith(b, "GIF8") || startsWith(b, "BM")
        || (b.length >= 4 && ((b[0] == 'I' && b[1] == 'I' && b[2] == 0x2A && b[3] == 0) || (b[0] == 'M' && b[1] == 'M' && b[2] == 0 && b[3] == 0x2A)));
  }

  private static boolean startsWith(byte[] b, String prefix) {
    if (b.length < prefix.length()) {
      return false;
    }
    for (int i = 0; i < prefix.length(); i++) {
      if (b[i] != prefix.charAt(i)) {
        return false;
      }
    }
    return true;
  }

  /** Pixel size from the header, or empty when the structure is truncated or inconsistent. */
  static java.util.Optional<Size> size(byte[] b, Format format) {
    return switch (format) {
      case PNG -> png(b);
      case JPEG -> jpeg(b);
      case WEBP -> webp(b);
    };
  }

  private static java.util.Optional<Size> png(byte[] b) {
    if (b.length < 24 || b[12] != 'I' || b[13] != 'H' || b[14] != 'D' || b[15] != 'R') {
      return java.util.Optional.empty();
    }
    return java.util.Optional.of(new Size(be32(b, 16), be32(b, 20)));
  }

  private static java.util.Optional<Size> jpeg(byte[] b) {
    int i = 2;
    while (i + 3 < b.length) {
      if ((b[i] & 0xFF) != 0xFF) {
        return java.util.Optional.empty();
      }
      int marker = b[i + 1] & 0xFF;
      if (marker == 0xFF) {
        i++;
        continue;
      }
      if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
        i += 2;
        continue;
      }
      int length = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
      boolean frame = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
      if (frame) {
        if (i + 9 > b.length) {
          return java.util.Optional.empty();
        }
        int height = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
        int width = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
        return java.util.Optional.of(new Size(width, height));
      }
      if (marker == 0xDA || length < 2) {
        return java.util.Optional.empty();
      }
      i += 2 + length;
    }
    return java.util.Optional.empty();
  }

  private static java.util.Optional<Size> webp(byte[] b) {
    if (b.length < 30) {
      return java.util.Optional.empty();
    }
    String chunk = new String(b, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
    switch (chunk) {
      case "VP8 ":
        if ((b[23] & 0xFF) != 0x9D || (b[24] & 0xFF) != 0x01 || (b[25] & 0xFF) != 0x2A) {
          return java.util.Optional.empty();
        }
        return java.util.Optional.of(new Size(le16(b, 26) & 0x3FFF, le16(b, 28) & 0x3FFF));
      case "VP8L":
        if ((b[20] & 0xFF) != 0x2F) {
          return java.util.Optional.empty();
        }
        int bits = (b[21] & 0xFF) | ((b[22] & 0xFF) << 8) | ((b[23] & 0xFF) << 16) | ((b[24] & 0xFF) << 24);
        return java.util.Optional.of(new Size((bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1));
      case "VP8X":
        return java.util.Optional.of(new Size(le24(b, 24) + 1, le24(b, 27) + 1));
      default:
        return java.util.Optional.empty();
    }
  }

  private static int be32(byte[] b, int at) {
    return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
  }

  private static int le16(byte[] b, int at) {
    return (b[at] & 0xFF) | ((b[at + 1] & 0xFF) << 8);
  }

  private static int le24(byte[] b, int at) {
    return (b[at] & 0xFF) | ((b[at + 1] & 0xFF) << 8) | ((b[at + 2] & 0xFF) << 16);
  }
}
