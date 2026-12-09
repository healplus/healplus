package br.org.redisus.heal.clinical.pdf;

import br.org.redisus.heal.clinical.security.AuthenticationFilter;
import br.org.redisus.heal.clinical.security.ClinicalUser;
import br.org.redisus.heal.clinical.security.RateLimiter;
import br.org.redisus.heal.clinical.web.ApiException;
import br.org.redisus.heal.clinical.web.JsonPayloads;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Set;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Compiles a clinical report written in LaTeX by the web app. Requires a clinical role. */
@RestController
public class PdfController {

  private final PdfCompiler compiler;
  private final RateLimiter rateLimiter;

  public PdfController(PdfCompiler compiler, RateLimiter rateLimiter) {
    this.compiler = compiler;
    this.rateLimiter = rateLimiter;
  }

  @PostMapping("/api/v1/generate-pdf")
  public ResponseEntity<byte[]> generate(HttpServletRequest request) throws IOException, InterruptedException {
    ClinicalUser user = AuthenticationFilter.current(request);
    if (!user.canWriteClinicalData()) {
      throw new ApiException(403, "generate clinical PDF reports requires nurse, doctor, or admin role");
    }
    rateLimiter.check("report", 10, user);
    JsonNode payload = readPayload(request);
    JsonNode latexNode = payload.get("latex_code");
    if (latexNode == null || !latexNode.isString() || latexNode.asString().isBlank()) {
      throw new ApiException(400, "latex_code is required");
    }
    String latex = latexNode.asString();
    if (latex.length() > LatexSource.MAX_CHARS) {
      throw new ApiException(413, "latex source exceeds maximum size");
    }
    PdfCompiler.Result result;
    try {
      LatexSource.validateCommands(latex);
      result = compiler.compile(latex);
    } catch (LatexSource.InvalidLatexException e) {
      throw new ApiException(400, e.getMessage());
    } catch (PdfCompiler.TooLargeException e) {
      throw new ApiException(413, e.getMessage());
    }
    return switch (result) {
      case PdfCompiler.Compiled compiled -> ResponseEntity.ok()
          .contentType(MediaType.APPLICATION_PDF)
          .header(HttpHeaders.CONTENT_DISPOSITION,
              ContentDisposition.attachment().filename("relatorio_clinico.pdf").build().toString())
          .body(compiled.pdf());
      case PdfCompiler.Failed failed -> throw new ApiException(422, "pdf_compilation_failed",
          "Falha ao compilar PDF", "O conteúdo do relatório não pôde ser compilado com segurança.");
      case PdfCompiler.TimedOut timedOut -> throw new ApiException(504, "pdf_compilation_timeout",
          "Tempo de compilação excedido", "A compilação segura do relatório excedeu o limite de tempo.");
    };
  }

  /** The PDF route reports unknown fields with its own message, as the Flask route did. */
  private static JsonNode readPayload(HttpServletRequest request) {
    try {
      return JsonPayloads.readObject(request, Set.of("latex_code"));
    } catch (ApiException e) {
      if (e.status() == 400 && e.detail().endsWith("Extra inputs are not permitted")) {
        throw new ApiException(400, "unexpected fields in PDF request");
      }
      if (e.status() == 400 && "json payload must be an object".equals(e.detail())) {
        throw new ApiException(400, "invalid or empty json payload");
      }
      throw e;
    }
  }
}
