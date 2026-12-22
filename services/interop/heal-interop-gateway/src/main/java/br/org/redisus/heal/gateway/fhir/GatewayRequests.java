package br.org.redisus.heal.gateway.fhir;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.security.SmartAccess;
import br.org.redisus.heal.gateway.security.SmartAccessResolver;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.parser.StrictErrorHandler;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/** Shared request parsing, response building and identity lookup for gateway controllers. */
@Component
public class GatewayRequests {

  static final Pattern TYPE = Pattern.compile("^[A-Z][A-Za-z]{1,63}$");
  static final Pattern ID = Pattern.compile("^[A-Za-z0-9\\-.]{1,64}$");

  private final FhirContext context;
  private final SmartAccessResolver resolver;
  private final ResponseRewriter rewriter;

  public GatewayRequests(FhirContext context, SmartAccessResolver resolver, ResponseRewriter rewriter) {
    this.context = context;
    this.resolver = resolver;
    this.rewriter = rewriter;
  }

  public SmartAccess access() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (!(authentication instanceof JwtAuthenticationToken token)) {
      throw FhirProblem.forbidden("unauthenticated", "Autenticação obrigatória.");
    }
    return resolver.resolve(token.getToken());
  }

  public static String requireType(String type) {
    if (type == null || !TYPE.matcher(type).matches()) {
      throw FhirProblem.badRequest("invalid_type", "Tipo de recurso inválido.");
    }
    return type;
  }

  public static String requireId(String id) {
    if (id == null || !ID.matcher(id).matches()) {
      throw FhirProblem.badRequest("invalid_id", "Identificador FHIR inválido.");
    }
    return id;
  }

  public static void requireFhirJson(HttpServletRequest request) {
    String encoding = request.getHeader(HttpHeaders.CONTENT_ENCODING);
    try {
      if ((encoding == null || "identity".equalsIgnoreCase(encoding))
          && InternalFhirClient.FHIR_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(request.getContentType()))) {
        return;
      }
    } catch (IllegalArgumentException ignored) {
      // Do not include untrusted headers in the OperationOutcome.
    }
    throw new FhirProblem(415, org.hl7.fhir.r4.model.OperationOutcome.IssueType.NOTSUPPORTED,
        "unsupported_content_type", "Use application/fhir+json sem compressão HTTP.");
  }

  public static byte[] readBody(HttpServletRequest request, int maxBytes) {
    long declared = request.getContentLengthLong();
    if (declared > maxBytes) {
      throw new FhirProblem(413, org.hl7.fhir.r4.model.OperationOutcome.IssueType.TOOLONG, "payload_too_large",
          "Conteúdo acima do limite aceito pelo gateway.");
    }
    try (InputStream in = request.getInputStream()) {
      byte[] body = in.readNBytes(maxBytes + 1);
      if (body.length > maxBytes) {
        throw new FhirProblem(413, org.hl7.fhir.r4.model.OperationOutcome.IssueType.TOOLONG, "payload_too_large",
            "Conteúdo acima do limite aceito pelo gateway.");
      }
      if (body.length == 0) {
        throw FhirProblem.badRequest("empty_body", "Envie um recurso FHIR em JSON.");
      }
      return body;
    } catch (IOException e) {
      throw FhirProblem.badRequest("unreadable_body", "Não foi possível ler o conteúdo enviado.");
    }
  }

  /** Strict parse: unknown elements and malformed values are rejected, never silently dropped. */
  public Resource parseStrict(byte[] body) {
    IParser parser = context.newJsonParser().setParserErrorHandler(new StrictErrorHandler());
    try {
      IBaseResource parsed = parser.parseResource(new String(body, StandardCharsets.UTF_8));
      if (!(parsed instanceof Resource resource)) {
        throw FhirProblem.badRequest("invalid_resource", "Recurso FHIR R4 inválido.");
      }
      return resource;
    } catch (DataFormatException e) {
      // The parser message can quote the payload; it is not returned.
      throw FhirProblem.badRequest("invalid_json", "JSON FHIR R4 inválido ou com elementos desconhecidos.");
    }
  }

  public IBaseResource parseStoreResponse(byte[] body) {
    try {
      return context.newJsonParser().parseResource(new String(body, StandardCharsets.UTF_8));
    } catch (DataFormatException e) {
      throw FhirProblem.upstream();
    }
  }

  /** Serializes a resource for the store, without public URL rewriting. */
  public byte[] encode(IBaseResource resource) {
    return context.newJsonParser().encodeResourceToString(resource).getBytes(StandardCharsets.UTF_8);
  }

  public ResponseEntity<String> fhirResponse(int status, IBaseResource resource, HttpHeaders extra) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(InternalFhirClient.FHIR_JSON);
    headers.setCacheControl(CacheControl.noStore());
    if (extra != null) {
      headers.addAll(extra);
    }
    return ResponseEntity.status(status).headers(headers).body(rewriter.serialize(resource));
  }

  public static String correlationHeader() {
    return HealFhir.CORRELATION_HEADER;
  }
}
