package br.org.redisus.heal.clinical.pdf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Guards for untrusted LaTeX, ported from {@code integration.py}: a deny list of file and shell
 * primitives, and {@code \includegraphics} limited to embedded PNG/JPEG data URLs written to the
 * private work directory under fixed names, so no user-controlled path or URL reaches TeX.
 */
final class LatexSource {

  static final int MAX_CHARS = 1_500_000;
  static final int MAX_IMAGES = 12;
  static final int MAX_ENCODED_IMAGE_CHARS = 8_000_000;
  static final int MAX_IMAGE_BYTES = 6_000_000;

  private static final String MARKER = "\\includegraphics";
  private static final List<String> FORBIDDEN = List.of(
      "\\write18", "\\input", "\\include{", "\\openin", "\\openout", "\\read", "\\write", "\\immediate",
      "\\catcode", "\\csname", "\\newread", "\\newwrite");
  private static final Map<String, String> MEDIA = Map.of(
      "data:image/png;base64", ".png",
      "data:image/jpeg;base64", ".jpg",
      "data:image/jpg;base64", ".jpg");

  /** Rejected input; the message is a fixed English sentence, safe to return as {@code detail}. */
  static final class InvalidLatexException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    InvalidLatexException(String message) {
      super(message, null, false, false);
    }
  }

  private record Source(int start, int end, String value) {}

  private LatexSource() {}

  static void validateCommands(String latex) {
    String normalized = latex.toLowerCase(Locale.ROOT);
    if (FORBIDDEN.stream().anyMatch(normalized::contains)) {
      throw new InvalidLatexException("latex source contains a forbidden command");
    }
  }

  /** Writes the embedded images into {@code directory} and returns the source pointing at them. */
  static String materializeImages(String latex, Path directory) throws IOException {
    List<Source> sources = imageSources(latex);
    StringBuilder result = new StringBuilder(latex);
    for (int index = sources.size() - 1; index >= 0; index--) {
      Source source = sources.get(index);
      int comma = source.value().indexOf(',');
      String metadata = comma < 0 ? "" : source.value().substring(0, comma).toLowerCase(Locale.ROOT);
      String extension = MEDIA.get(metadata);
      if (comma < 0 || extension == null) {
        throw new InvalidLatexException("includegraphics accepts only embedded PNG or JPEG data URLs");
      }
      String encoded = source.value().substring(comma + 1).replaceAll("\\s+", "");
      if (encoded.length() > MAX_ENCODED_IMAGE_CHARS) {
        throw new InvalidLatexException("embedded image exceeds maximum size");
      }
      byte[] image;
      try {
        image = Base64.getDecoder().decode(encoded);
      } catch (IllegalArgumentException e) {
        throw new InvalidLatexException("invalid embedded image encoding");
      }
      if (image.length == 0 || image.length > MAX_IMAGE_BYTES) {
        throw new InvalidLatexException("embedded image exceeds maximum size");
      }
      String filename = "embedded_" + index + extension;
      Files.write(directory.resolve(filename), image);
      result.replace(source.start(), source.end(), filename);
    }
    return result.toString();
  }

  /** Bounded linear scan for {@code \includegraphics[...]{source}}. */
  private static List<Source> imageSources(String latex) {
    List<Source> sources = new ArrayList<>();
    int cursor = 0;
    int length = latex.length();
    while (cursor < length && sources.size() < MAX_IMAGES) {
      int markerStart = latex.indexOf(MARKER, cursor);
      if (markerStart < 0) {
        break;
      }
      int position = skipSpaces(latex, markerStart + MARKER.length());
      if (position < length && latex.charAt(position) == '[') {
        int optionEnd = latex.indexOf(']', position + 1);
        if (optionEnd < 0 || optionEnd - position > 512) {
          throw new InvalidLatexException("invalid includegraphics options");
        }
        position = optionEnd + 1;
      }
      position = skipSpaces(latex, position);
      if (position >= length || latex.charAt(position) != '{') {
        cursor = markerStart + MARKER.length();
        continue;
      }
      int sourceStart = position + 1;
      int sourceEnd = latex.indexOf('}', sourceStart);
      if (sourceEnd < 0) {
        throw new InvalidLatexException("unterminated includegraphics source");
      }
      sources.add(new Source(sourceStart, sourceEnd, latex.substring(sourceStart, sourceEnd).strip()));
      cursor = sourceEnd + 1;
    }
    if (latex.indexOf(MARKER, cursor) >= 0) {
      throw new InvalidLatexException("too many embedded images");
    }
    return sources;
  }

  private static int skipSpaces(String text, int position) {
    while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
      position++;
    }
    return position;
  }
}
