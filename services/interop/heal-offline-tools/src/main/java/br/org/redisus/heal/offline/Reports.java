package br.org.redisus.heal.offline;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

final class Reports {
  private Reports() {}

  static void write(Path destination, Object report) throws IOException {
    replace(destination, temporary ->
        OfflineTools.JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), report));
  }

  static void writeText(Path destination, CharSequence content) throws IOException {
    replace(destination, temporary -> Files.writeString(temporary, content));
  }

  static void writeBytes(Path destination, byte[] content) throws IOException {
    replace(destination, temporary -> Files.write(temporary, content));
  }

  private static void replace(Path destination, Writer writer) throws IOException {
    Path target = destination.toAbsolutePath().normalize();
    Files.createDirectories(target.getParent());
    Path temporary = Files.createTempFile(target.getParent(), ".heal-report-", ".part");
    try {
      writer.write(temporary);
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  static String csvRow(List<?> values) {
    return String.join(",", values.stream().map(Reports::csvField).toList()) + "\r\n";
  }

  private static String csvField(Object value) {
    String text = value == null ? "" : value.toString();
    if (text.indexOf(',') >= 0 || text.indexOf('"') >= 0 || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0) {
      return '"' + text.replace("\"", "\"\"") + '"';
    }
    return text;
  }

  @FunctionalInterface
  private interface Writer {
    void write(Path temporary) throws IOException;
  }

  static void print(PrintStream out, Object report) {
    out.println(OfflineTools.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
  }
}
