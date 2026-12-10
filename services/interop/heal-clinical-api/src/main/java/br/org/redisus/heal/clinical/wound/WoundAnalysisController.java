package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import br.org.redisus.heal.clinical.security.AuthenticationFilter;
import br.org.redisus.heal.clinical.security.ClinicalUser;
import br.org.redisus.heal.clinical.security.RateLimiter;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import br.org.redisus.heal.clinical.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * {@code /api/v1/wound-analyses}: synchronous analysis of one clinical photo with the heuristic
 * engine, retrievable later and safe to retry with an {@code Idempotency-Key}. The result is
 * decision support for a health professional, never a diagnosis.
 */
@RestController
public class WoundAnalysisController {

  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9._:-]{8,128}$");
  private static final Set<String> FORM_FIELDS = Set.of("patient_id", "evaluation_id", "roi_payload");
  private static final int MAX_ID_CHARS = 80;
  private static final int MAX_ROI_BYTES = 1 << 20;

  private final RateLimiter rateLimiter;
  private final WoundAnalysisStore store;
  private final WoundAnalysisService service;
  private final ClinicalApiProperties.Wound limits;

  public WoundAnalysisController(
      RateLimiter rateLimiter, WoundAnalysisStore store, WoundAnalysisService service, ClinicalApiProperties properties) {
    this.rateLimiter = rateLimiter;
    this.store = store;
    this.service = service;
    this.limits = properties.wound();
  }

  @GetMapping("/api/v1/wound-analyses/capabilities")
  public Map<String, Object> capabilities(HttpServletRequest request) {
    ClinicalUser user = AuthenticationFilter.current(request);
    rateLimiter.check("wound_analysis_read", 120, user);
    return WoundAnalysisContract.capabilities(service.available());
  }

  @GetMapping("/api/v1/wound-analyses/{analysisId}")
  public ResponseEntity<JsonNode> get(@PathVariable String analysisId, HttpServletRequest request) {
    ClinicalUser user = AuthenticationFilter.current(request);
    rateLimiter.check("wound_analysis_read", 120, user);
    String id = uuid(analysisId).orElseThrow(WoundAnalysisController::analysisNotFound);
    try {
      return store.find(user.token(), id)
          .map(stored -> ResponseEntity.ok(stored.payload()))
          .orElseThrow(WoundAnalysisController::analysisNotFound);
    } catch (SupabaseUnavailableException e) {
      throw persistenceUnavailable();
    }
  }

  /**
   * Legacy route kept for existing consumers. It has no analysis of its own: it runs the same
   * pipeline, contract and persistence as {@code POST /wound-analyses} and only changes the status
   * code ({@code 200}, as before) and announces the successor.
   */
  @PostMapping("/api/v1/analyze")
  public ResponseEntity<?> legacyAnalyze(HttpServletRequest request) throws IOException {
    ResponseEntity<?> answer = create(request);
    if (!answer.getStatusCode().is2xxSuccessful()) {
      return answer;
    }
    ResponseEntity.BodyBuilder legacy = ResponseEntity.ok()
        .header("Deprecation", "true")
        .header(HttpHeaders.LINK, "</api/v1/wound-analyses>; rel=\"successor-version\"");
    String replay = answer.getHeaders().getFirst("X-Idempotent-Replay");
    if (replay != null) {
      legacy.header("X-Idempotent-Replay", replay);
    }
    String location = answer.getHeaders().getFirst(HttpHeaders.LOCATION);
    if (location != null) {
      legacy.header(HttpHeaders.LOCATION, location);
    }
    return legacy.body(answer.getBody());
  }

  @PostMapping("/api/v1/wound-analyses")
  public ResponseEntity<?> create(HttpServletRequest request) throws IOException {
    ClinicalUser user = AuthenticationFilter.current(request);
    rateLimiter.check("wound_analysis", 20, user);

    Upload upload = readParts(request);
    String patientId = upload.fields.get("patient_id");
    String evaluationId = upload.fields.get("evaluation_id");
    if (!store.configured()) {
      throw persistenceUnavailable();
    }

    try {
      if (evaluationId != null) {
        String evaluation = uuid(evaluationId).orElseThrow(() -> new ApiException(404, "evaluation not found"));
        String owner = store.evaluationPatient(user.token(), evaluation)
            .orElseThrow(() -> new ApiException(404, "evaluation not found"));
        if (patientId != null && !uuid(patientId).map(owner::equalsIgnoreCase).orElse(false)) {
          throw new ApiException(409, "clinical_context_conflict", "Contexto clínico conflitante",
              "patient_id não corresponde ao paciente da evaluation_id informada.");
        }
        patientId = owner.toLowerCase(Locale.ROOT);
        evaluationId = evaluation;
      } else if (patientId != null) {
        String patient = uuid(patientId).orElseThrow(() -> new ApiException(404, "patient not found"));
        if (!store.ownsPatient(user.token(), patient)) {
          throw new ApiException(404, "patient not found");
        }
        patientId = patient;
      }

      List<RoiPayload> regions = RoiPayload.parse(upload.fields.get("roi_payload"));
      UploadedImage image = UploadedImage.validate(upload.image, upload.imageType, upload.imageName,
          limits.maxUploadBytes(), limits.maxMegapixels());
      checkRegions(regions, image);
      String key = idempotencyKey(request);
      String requestHash = WoundAnalysisService.requestHash(image, patientId, evaluationId, regions);

      if (key != null) {
        Optional<WoundAnalysisStore.Stored> previous = store.findByKey(user.token(), user.uid(), key);
        if (previous.isPresent()) {
          return replay(previous.get(), requestHash);
        }
      }

      String analysisId = UUID.randomUUID().toString();
      Map<String, Object> result = service.analyze(image, analysisId, patientId, evaluationId, regions);
      Map<String, Object> persistence = new java.util.LinkedHashMap<>();
      persistence.put("stored", true);
      persistence.put("backend", "supabase");
      result.put("persistence", persistence);

      boolean saved = store.save(user.token(), user.uid(), analysisId, patientId, evaluationId, requestHash, key, result);
      if (!saved) {
        // Another request with this key finished first: answer with its result when it is the same request.
        Optional<WoundAnalysisStore.Stored> winner = key == null ? Optional.empty() : store.findByKey(user.token(), user.uid(), key);
        if (winner.isPresent()) {
          return replay(winner.get(), requestHash);
        }
        throw persistenceUnavailable();
      }
      return ResponseEntity.status(201).header(HttpHeaders.LOCATION, "/api/v1/wound-analyses/" + analysisId).body(result);
    } catch (SupabaseUnavailableException e) {
      throw persistenceUnavailable();
    }
  }

  private static ResponseEntity<JsonNode> replay(WoundAnalysisStore.Stored previous, String requestHash) {
    if (!previous.requestHash().equals(requestHash)) {
      throw new ApiException(409, "idempotency_conflict", "Chave de idempotência reutilizada",
          "A mesma Idempotency-Key já foi usada com outra imagem ou contexto clínico.");
    }
    return ResponseEntity.ok()
        .header("X-Idempotent-Replay", "true")
        .header(HttpHeaders.LOCATION, "/api/v1/wound-analyses/" + previous.id())
        .body(previous.payload());
  }

  private static void checkRegions(List<RoiPayload> regions, UploadedImage image) {
    for (int i = 0; i < regions.size(); i++) {
      RoiPayload region = regions.get(i);
      if (!region.confirmed()) {
        throw new ApiException(422, "unprocessable_entity", "Unprocessable Entity",
            "roi_payload[" + i + "] must be confirmed before analysis");
      }
      if (region.imageWidth() != image.width() || region.imageHeight() != image.height()) {
        throw new ApiException(422, "unprocessable_entity", "Unprocessable Entity",
            "roi_payload[" + i + "] image dimensions do not match the uploaded image (" + image.width() + "x"
                + image.height() + ")");
      }
    }
  }

  private static String idempotencyKey(HttpServletRequest request) {
    String key = request.getHeader("Idempotency-Key");
    if (key == null || key.isBlank()) {
      return null;
    }
    key = key.strip();
    if (!IDEMPOTENCY_KEY.matcher(key).matches()) {
      throw new ApiException(400, "Idempotency-Key must contain 8 to 128 safe characters");
    }
    return key;
  }

  /** What the request carried: the image and the text fields, each bounded. */
  private record Upload(byte[] image, String imageType, String imageName, Map<String, String> fields) {}

  private Upload readParts(HttpServletRequest request) throws IOException {
    String type = request.getContentType();
    if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
      throw missingImage();
    }
    Part image = null;
    Set<String> unexpectedFiles = new TreeSet<>();
    Set<String> unexpectedFields = new TreeSet<>();
    Map<String, String> fields = new java.util.HashMap<>();
    List<Part> texts = new ArrayList<>();
    for (Part part : parts(request)) {
      if (part.getSubmittedFileName() != null) {
        if (part.getName().equals("image") && image == null) {
          image = part;
        } else {
          unexpectedFiles.add(part.getName());
        }
      } else {
        texts.add(part);
      }
    }
    if (image == null) {
      throw missingImage();
    }
    if (!unexpectedFiles.isEmpty()) {
      throw new ApiException(400, "unexpected file fields: " + String.join(", ", unexpectedFiles));
    }
    for (Part part : texts) {
      if (!FORM_FIELDS.contains(part.getName())) {
        unexpectedFields.add(part.getName());
      }
    }
    if (!unexpectedFields.isEmpty()) {
      throw new ApiException(400, "unexpected form fields: " + String.join(", ", unexpectedFields));
    }
    for (Part part : texts) {
      boolean roi = part.getName().equals("roi_payload");
      int cap = roi ? MAX_ROI_BYTES : MAX_ID_CHARS * 4;
      byte[] bytes = part.getInputStream().readNBytes(cap + 1);
      if (bytes.length > cap) {
        throw new ApiException(400, part.getName() + " exceeds maximum length");
      }
      String value = new String(bytes, StandardCharsets.UTF_8);
      if (!roi) {
        value = value.strip();
        if (value.length() > MAX_ID_CHARS) {
          throw new ApiException(400, part.getName() + " exceeds maximum length");
        }
        if (value.isEmpty()) {
          continue;
        }
      }
      fields.put(part.getName(), value);
    }
    byte[] raw = image.getInputStream().readNBytes(limits.maxUploadBytes() + 1);
    return new Upload(raw, image.getContentType(), image.getSubmittedFileName(), fields);
  }

  /** Tomcat enforces the size limits while parsing: those surface as IllegalStateException. */
  private static java.util.Collection<Part> parts(HttpServletRequest request) throws IOException {
    try {
      return request.getParts();
    } catch (IllegalStateException e) {
      throw new ApiException(413, "uploaded image exceeds maximum size");
    } catch (jakarta.servlet.ServletException e) {
      throw new ApiException(400, "malformed multipart request");
    }
  }

  private static Optional<String> uuid(String value) {
    try {
      return Optional.of(UUID.fromString(value.strip()).toString());
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static ApiException missingImage() {
    return new ApiException(400, "missing_image", "Imagem obrigatória",
        "Envie a imagem clínica no campo multipart 'image'.");
  }

  private static ApiException analysisNotFound() {
    return new ApiException(404, "wound analysis not found");
  }

  private static ApiException persistenceUnavailable() {
    return new ApiException(503, "persistence_unavailable", "Persistência indisponível",
        "O armazenamento oficial de análises não está disponível.");
  }
}
