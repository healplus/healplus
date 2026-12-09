package br.org.redisus.heal.clinical.pdf;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Runs {@code pdflatex} in a private temporary directory: no shell escape, halt on the first
 * error, TeX file access restricted to that directory, and a hard timeout per pass. The LaTeX log
 * is discarded because it quotes the clinical content of the report.
 */
public class PdfCompiler {

  public sealed interface Result permits Compiled, Failed, TimedOut {}

  public record Compiled(byte[] pdf) implements Result {}

  public record Failed() implements Result {}

  public record TimedOut() implements Result {}

  /** The generated document exceeds the configured ceiling. */
  public static final class TooLargeException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    TooLargeException() {
      super("generated PDF exceeds maximum size", null, false, false);
    }
  }

  private final ClinicalApiProperties.Pdf settings;

  public PdfCompiler(ClinicalApiProperties.Pdf settings) {
    this.settings = settings;
  }

  public Result compile(String latex) throws IOException, InterruptedException {
    Path workdir = Files.createTempDirectory("heal_pdf_").toRealPath();
    try {
      String source = LatexSource.materializeImages(latex, workdir);
      Files.writeString(workdir.resolve("report.tex"), source, StandardCharsets.UTF_8);
      List<String> command = List.of(
          settings.command(), "-no-shell-escape", "-halt-on-error", "-interaction=nonstopmode",
          "-output-directory", workdir.toString(), "report.tex");
      // Two passes, as in the Python service, so references and page counts settle.
      for (int pass = 0; pass < 2; pass++) {
        ProcessBuilder builder = new ProcessBuilder(command)
            .directory(workdir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        // Only what TeX needs: the JVM environment holds database and provider secrets, and
        // kpathsea expands $VAR inside file names.
        Map<String, String> environment = builder.environment();
        String path = environment.get("PATH");
        String systemRoot = environment.get("SystemRoot");
        environment.clear();
        if (path != null) {
          environment.put("PATH", path);
        }
        if (systemRoot != null) {
          environment.put("SystemRoot", systemRoot);
        }
        // The runtime user has no home directory; caches go to the private work directory.
        environment.put("HOME", workdir.toString());
        environment.put("TEXMFVAR", workdir.resolve(".texmf-var").toString());
        environment.put("TEXMFCACHE", workdir.resolve(".texmf-cache").toString());
        environment.put("openin_any", "p");
        environment.put("openout_any", "p");
        environment.put("TEXMFOUTPUT", workdir.toString());
        Process process;
        try {
          process = builder.start();
        } catch (IOException e) {
          return new Failed();
        }
        if (!process.waitFor(settings.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
          process.destroyForcibly();
          process.waitFor(5, TimeUnit.SECONDS);
          return new TimedOut();
        }
        if (process.exitValue() != 0) {
          return new Failed();
        }
      }
      Path pdf = workdir.resolve("report.pdf");
      if (!Files.isRegularFile(pdf)) {
        return new Failed();
      }
      if (Files.size(pdf) > settings.maxPdfBytes()) {
        throw new TooLargeException();
      }
      return new Compiled(Files.readAllBytes(pdf));
    } finally {
      deleteRecursively(workdir);
    }
  }

  private static void deleteRecursively(Path root) {
    try (Stream<Path> paths = Files.walk(root)) {
      paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
    } catch (IOException ignored) {
      // Temporary directory; the OS cleans it if this fails.
    }
  }
}
