package br.org.redisus.heal.offline;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class Reports {
  private Reports() {}

  static void write(Path destination, Object report) throws IOException {
    Path target = destination.toAbsolutePath().normalize();
    Files.createDirectories(target.getParent());
    Path temporary = Files.createTempFile(target.getParent(), ".heal-report-", ".part");
    try {
      OfflineTools.JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), report);
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  static void print(PrintStream out, Object report) {
    out.println(OfflineTools.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
  }
}
