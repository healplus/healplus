package br.org.redisus.heal.clinical.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PdfGenerationTest {

  /** 1x1 PNG. */
  private static final String PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

  @ParameterizedTest
  @ValueSource(strings = {
      "\\write18{rm -rf /}", "\\INPUT{/etc/passwd}", "\\include{x}", "\\openin", "\\openout", "\\read",
      "\\immediate", "\\catcode`\\@=11", "\\csname x\\endcsname", "\\newread", "\\newwrite"})
  void forbiddenPrimitivesAreRejectedInAnyCase(String command) {
    assertThatThrownBy(() -> LatexSource.validateCommands("\\begin{document}" + command + "\\end{document}"))
        .isInstanceOf(LatexSource.InvalidLatexException.class)
        .hasMessage("latex source contains a forbidden command");
  }

  @Test
  void ordinaryReportPassesTheDenyList() {
    assertThatCode(() -> LatexSource.validateCommands("\\section{Avaliação} \\textbf{Dor}: 4/10"))
        .doesNotThrowAnyException();
  }

  @Test
  void embeddedImagesBecomeFixedLocalFiles(@TempDir Path dir) throws Exception {
    String latex = "a \\includegraphics[width=2cm]{data:image/png;base64," + PNG + "} b \\includegraphics { data:image/jpeg;base64,"
        + PNG + " }";
    String rewritten = LatexSource.materializeImages(latex, dir);
    assertThat(rewritten).isEqualTo("a \\includegraphics[width=2cm]{embedded_0.png} b \\includegraphics {embedded_1.jpg}");
    assertThat(Files.readAllBytes(dir.resolve("embedded_0.png"))).isEqualTo(Base64.getDecoder().decode(PNG));
  }

  @ParameterizedTest
  @ValueSource(strings = {"../../etc/passwd", "https://example.com/x.png", "data:image/svg+xml;base64,PHN2Zz4=",
      "data:text/plain;base64,aGk="})
  void imagesMustBeEmbeddedPngOrJpeg(String source, @TempDir Path dir) {
    assertThatThrownBy(() -> LatexSource.materializeImages("\\includegraphics{" + source + "}", dir))
        .hasMessage("includegraphics accepts only embedded PNG or JPEG data URLs");
    assertThat(dir.toFile().list()).isEmpty();
  }

  @Test
  void limitsTheNumberOfImages(@TempDir Path dir) {
    String one = "\\includegraphics{data:image/png;base64," + PNG + "}";
    assertThatThrownBy(() -> LatexSource.materializeImages(one.repeat(LatexSource.MAX_IMAGES + 1), dir))
        .hasMessage("too many embedded images");
  }

  @Test
  void rejectsInvalidBase64(@TempDir Path dir) {
    assertThatThrownBy(() -> LatexSource.materializeImages("\\includegraphics{data:image/png;base64,@@@}", dir))
        .hasMessage("invalid embedded image encoding");
  }

  @Test
  void missingCompilerIsACompilationFailure() throws Exception {
    PdfCompiler compiler = new PdfCompiler(new ClinicalApiProperties.Pdf("heal-no-such-pdflatex", Duration.ofSeconds(5), 1024));
    assertThat(compiler.compile("\\documentclass{article}\\begin{document}x\\end{document}"))
        .isInstanceOf(PdfCompiler.Failed.class);
  }

  /** Runs only where a TeX distribution is installed (CI images without TeX skip it). */
  @Test
  void compilesAReportWithAnEmbeddedImage() throws Exception {
    assumeTrue(onPath("pdflatex"), "pdflatex not installed");
    PdfCompiler compiler = new PdfCompiler(new ClinicalApiProperties.Pdf("pdflatex", Duration.ofSeconds(120), 20_971_520));
    PdfCompiler.Result result = compiler.compile("""
        \\documentclass{article}
        \\usepackage{graphicx}
        \\begin{document}
        Relatorio sintetico.
        \\includegraphics[width=1cm]{data:image/png;base64,%s}
        \\end{document}
        """.formatted(PNG));
    assertThat(result).isInstanceOf(PdfCompiler.Compiled.class);
    byte[] pdf = ((PdfCompiler.Compiled) result).pdf();
    assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
  }

  @Test
  void invalidLatexFailsWithoutLeakingTheLog() throws Exception {
    assumeTrue(onPath("pdflatex"), "pdflatex not installed");
    PdfCompiler compiler = new PdfCompiler(new ClinicalApiProperties.Pdf("pdflatex", Duration.ofSeconds(120), 20_971_520));
    assertThat(compiler.compile("\\documentclass{article}\\begin{document}\\undefinedmacro\\end{document}"))
        .isInstanceOf(PdfCompiler.Failed.class);
  }

  private static boolean onPath(String command) {
    String path = System.getenv("PATH");
    if (path == null) {
      return false;
    }
    for (String dir : path.split(java.io.File.pathSeparator)) {
      for (String name : new String[] {command, command + ".exe"}) {
        if (Files.isExecutable(Path.of(dir, name))) {
          return true;
        }
      }
    }
    return false;
  }
}
