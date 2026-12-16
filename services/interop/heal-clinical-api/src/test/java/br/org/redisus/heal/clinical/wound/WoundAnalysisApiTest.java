package br.org.redisus.heal.clinical.wound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import br.org.redisus.heal.clinical.ai.GenerativeModel;
import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import br.org.redisus.heal.clinical.supabase.SupabaseUnavailableException;
import br.org.redisus.heal.platform.audit.AuditTrail;
import br.org.redisus.heal.wound.OpenCv;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic images and identifiers only. Supabase is replaced by an in-memory model of its RLS. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unused",
    "heal.clinical-api.supabase-url=https://supabase.test",
    "heal.clinical-api.supabase-publishable-key=sb_publishable_test",
    "heal.clinical-api.wound.max-concurrent=2"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class WoundAnalysisApiTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final AtomicInteger USERS = new AtomicInteger();

  @Autowired MockMvc mvc;
  @MockitoBean SupabaseClient supabase;
  @MockitoBean GenerativeModel model;
  @MockitoBean AuditTrail auditTrail;

  /** token -> owner, and rows by table; reads only see the caller's own rows, as RLS does. */
  private final Map<String, String> tokenOwner = new HashMap<>();
  private final Map<String, String> patients = new HashMap<>();
  private final Map<String, String[]> evaluations = new HashMap<>();
  private final List<Map<String, Object>> stored = new ArrayList<>();
  private boolean supabaseDown;
  private String uid;
  private String token;

  @BeforeAll
  static void natives() {
    OpenCv.load();
  }

  /** Signs in as a new person; the fake keeps every person's rows apart, as RLS does. */
  private void signInAsSomeoneElse() {
    uid = new UUID(0, 1000 + USERS.incrementAndGet()).toString();
    token = "token-" + uid;
    tokenOwner.put(token, uid);
  }

  @BeforeEach
  void fakeSupabase() {
    signInAsSomeoneElse();
    when(supabase.configured()).thenReturn(true);
    when(supabase.user(anyString())).thenAnswer(call -> JSON.readTree(
        "{\"id\":\"" + tokenOwner.get(call.<String>getArgument(0)) + "\",\"app_metadata\":{\"roles\":[\"nurse\"]}}"));
    when(supabase.rpc(anyString(), eq("current_session_is_active"), anyMap()))
        .thenReturn(JSON.getNodeFactory().booleanNode(true));
    when(supabase.select(anyString(), anyString(), anyMap())).thenAnswer(call -> {
      if (supabaseDown) {
        throw new SupabaseUnavailableException("down");
      }
      String owner = tokenOwner.get(call.<String>getArgument(0));
      String table = call.getArgument(1);
      Map<String, String> query = call.getArgument(2);
      var rows = JSON.createArrayNode();
      switch (table) {
        case "patients" -> {
          String id = query.get("id").substring(3);
          if (owner.equals(patients.get(id))) {
            rows.addObject().put("id", id);
          }
        }
        case "evaluations" -> {
          String id = query.get("id").substring(3);
          String[] evaluation = evaluations.get(id);
          if (evaluation != null && owner.equals(evaluation[0])) {
            rows.addObject().put("id", id).put("patient_id", evaluation[1]);
          }
        }
        case "wound_analysis_results" -> {
          for (Map<String, Object> row : stored) {
            boolean mine = owner.equals(row.get("owner_uid"));
            boolean byId = query.containsKey("id") && ("eq." + row.get("id")).equals(query.get("id"));
            boolean byKey = query.containsKey("idempotency_key")
                && ("eq." + row.get("idempotency_key")).equals(query.get("idempotency_key"));
            if (mine && (byId || byKey)) {
              rows.add(JSON.valueToTree(row));
            }
          }
        }
        default -> throw new IllegalStateException(table);
      }
      return rows;
    });
    when(supabase.insert(anyString(), eq("wound_analysis_results"), anyMap(), anyString())).thenAnswer(call -> {
      Map<String, Object> row = new HashMap<>(call.<Map<String, Object>>getArgument(2));
      boolean duplicate = row.get("idempotency_key") != null && stored.stream().anyMatch(existing ->
          existing.get("owner_uid").equals(row.get("owner_uid"))
              && row.get("idempotency_key").equals(existing.get("idempotency_key")));
      var rows = JSON.createArrayNode();
      if (!duplicate) {
        stored.add(row);
        rows.add(JSON.valueToTree(row));
      }
      return rows;
    });
  }

  // ---- images ----------------------------------------------------------------------------

  /** Skin background with an irregular lesion of red, yellow and dark bands plus noise. */
  static Mat syntheticWound() {
    Mat image = new Mat(270, 360, CvType.CV_8UC3, new Scalar(120, 150, 200));
    Point[] outline = new Point[24];
    for (int i = 0; i < outline.length; i++) {
      double angle = 2 * Math.PI * i / outline.length;
      double radius = 78 * (1 + 0.18 * Math.sin(3 * angle));
      outline[i] = new Point(190 + radius * Math.cos(angle), 135 + radius * Math.sin(angle));
    }
    Mat lesion = Mat.zeros(image.size(), CvType.CV_8UC1);
    Imgproc.fillPoly(lesion, List.of(new MatOfPoint(outline)), new Scalar(255));
    Mat bands = new Mat(image.size(), CvType.CV_8UC3, new Scalar(60, 50, 190));
    Imgproc.rectangle(bands, new Point(190, 0), new Point(230, 270), new Scalar(90, 200, 220), -1);
    Imgproc.rectangle(bands, new Point(230, 0), new Point(360, 270), new Scalar(25, 25, 32), -1);
    bands.copyTo(image, lesion);
    Mat noise = new Mat(image.size(), CvType.CV_16SC3);
    Core.setRNGSeed(7);
    Core.randn(noise, 0, 10);
    Mat noisy = new Mat();
    image.convertTo(noisy, CvType.CV_16SC3);
    Core.add(noisy, noise, noisy);
    noisy.convertTo(image, CvType.CV_8UC3);
    Imgproc.GaussianBlur(image, image, new org.opencv.core.Size(3, 3), 0.8);
    return image;
  }

  static byte[] encode(Mat image, String extension) {
    MatOfByte buffer = new MatOfByte();
    Imgcodecs.imencode(extension, image, buffer, new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 92));
    return buffer.toArray();
  }

  /** Inserts an EXIF block that asks viewers to rotate the picture 90 degrees clockwise. */
  static byte[] withRotateExif(byte[] jpeg) {
    byte[] tiff = {'E', 'x', 'i', 'f', 0, 0, 'I', 'I', 0x2A, 0, 8, 0, 0, 0, 1, 0, 0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0,
        0, 0, 0, 0};
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(jpeg, 0, 2);
    out.write(0xFF);
    out.write(0xE1);
    out.write((tiff.length + 2) >> 8);
    out.write((tiff.length + 2) & 0xFF);
    out.write(tiff, 0, tiff.length);
    out.write(jpeg, 2, jpeg.length - 2);
    return out.toByteArray();
  }

  private static byte[] jpeg() {
    return encode(syntheticWound(), ".jpg");
  }

  // ---- requests --------------------------------------------------------------------------

  private MockMultipartHttpServletRequestBuilder upload(byte[] image, String mime, String filename) {
    MockMultipartHttpServletRequestBuilder request = multipart(HttpMethod.POST, "/api/v1/wound-analyses");
    request.header("Authorization", "Bearer " + token);
    if (image != null) {
      MockPart part = new MockPart("image", filename, image);
      part.getHeaders().setContentType(MediaType.parseMediaType(mime));
      request.part(part);
    }
    return request;
  }

  private static MockMultipartHttpServletRequestBuilder withField(MockMultipartHttpServletRequestBuilder request,
      String name, String value) {
    return request.part(new MockPart(name, value.getBytes(StandardCharsets.UTF_8)));
  }

  private MockHttpServletResponse send(MockMultipartHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request).andReturn().getResponse();
  }

  private static JsonNode body(MockHttpServletResponse response) throws Exception {
    return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
  }

  private String roi(int width, int height, boolean confirmed) {
    return "{\"version\":\"1\",\"tool\":\"polygon\",\"confirmed\":" + confirmed + ",\"image_width\":" + width
        + ",\"image_height\":" + height
        + ",\"points\":[{\"x\":0.3,\"y\":0.2},{\"x\":0.8,\"y\":0.25},{\"x\":0.85,\"y\":0.8},{\"x\":0.35,\"y\":0.85}]}";
  }

  // ---- tests -----------------------------------------------------------------------------

  @Test
  void requiresAuthentication() throws Exception {
    mvc.perform(get("/api/v1/wound-analyses/capabilities")).andExpect(
        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
  }

  @Test
  void capabilitiesDescribeTheHeuristicEngineAndItsLimits() throws Exception {
    MockHttpServletResponse response = mvc.perform(get("/api/v1/wound-analyses/capabilities")
        .header("Authorization", "Bearer " + token)).andReturn().getResponse();
    JsonNode capabilities = body(response);
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(capabilities.get("api_version").asString()).isEqualTo("1.1.0");
    assertThat(capabilities.at("/runtime/status").asString()).isEqualTo("ready");
    assertThat(capabilities.at("/runtime/generative_fallback_allowed").asBoolean()).isFalse();
    assertThat(capabilities.at("/inputs/image_formats").size()).isEqualTo(3);
    assertThat(capabilities.at("/clinical_use/clinician_review_required").asBoolean()).isTrue();
  }

  @Test
  void createsAnAnalysisThatIsDecisionSupportAndStoresItForTheOwnerOnly(CapturedOutput output) throws Exception {
    MockHttpServletResponse response = send(upload(jpeg(), "image/jpeg", "ferida-maria-silva.jpg"));
    JsonNode result = body(response);

    assertThat(response.getStatus()).isEqualTo(201);
    assertThat(response.getHeader("Location")).isEqualTo("/api/v1/wound-analyses/" + result.get("analysis_id").asString());
    assertThat(result.get("resource_type").asString()).isEqualTo("wound_analysis");
    assertThat(result.get("is_valid_wound").asBoolean()).isTrue();
    assertThat(result.get("tissues").size()).isEqualTo(4);
    assertThat(result.at("/tissues/0/name").asString()).isEqualTo("Necrose de Coagulação (Escara)");
    assertThat(result.at("/execution/mode").asString()).isEqualTo("deterministic_fallback");
    assertThat(result.at("/execution/components/roi").asString()).isEqualTo("automatic");
    assertThat(result.at("/roi/source").asString()).isEqualTo("automatic");
    assertThat(result.at("/roi/confirmed").asBoolean()).isFalse();
    assertThat(result.at("/roi/area_ratio").asDouble()).isStrictlyBetween(0.0, 0.95);
    JsonNode bounds = result.at("/roi/analysis_bounding_box");
    assertThat(bounds.get("width").asDouble()).isPositive();
    assertThat(bounds.get("height").asDouble()).isPositive();
    assertThat(bounds.get("x").asDouble() + bounds.get("width").asDouble()).isLessThanOrEqualTo(1.002);
    assertThat(bounds.get("y").asDouble() + bounds.get("height").asDouble()).isLessThanOrEqualTo(1.002);
    assertThat(result.at("/inference/needs_expert_review").asBoolean()).isTrue();
    assertThat(result.at("/safety/decision_support_only").asBoolean()).isTrue();
    assertThat(result.at("/safety/clinician_review_required").asBoolean()).isTrue();
    assertThat(result.at("/visuals/detection/data_url").asString()).startsWith("data:image/jpeg;base64,");
    assertThat(result.at("/visuals/segmentation/data_url").asString()).startsWith("data:image/png;base64,");
    assertThat(result.at("/visuals/attention").isNull()).isTrue();
    assertThat(result.at("/persistence/backend").asString()).isEqualTo("supabase");
    // The uploaded file name often identifies the patient, so it is not echoed or kept.
    assertThat(response.getContentAsString()).doesNotContain("maria").doesNotContain("silva");
    assertThat(result.at("/metadata/image_filename").asString()).isEqualTo("image.jpg");
    assertThat(result.at("/metadata/image_sha256").asString()).hasSize(64);

    assertThat(stored).hasSize(1);
    assertThat(stored.get(0).get("owner_uid")).isEqualTo(uid);
    assertThat(stored.get(0).toString()).doesNotContain(token);
    assertThat(output.getAll()).doesNotContain(token).doesNotContain("maria");
  }

  @Test
  void retryWithTheSameKeyReplaysTheFirstResultAndADifferentImageConflicts() throws Exception {
    byte[] image = jpeg();
    MockHttpServletResponse first = send(upload(image, "image/jpeg", "a.jpg").header("Idempotency-Key", "retry-key-0001"));
    MockHttpServletResponse replay = send(upload(image, "image/jpeg", "a.jpg").header("Idempotency-Key", "retry-key-0001"));

    assertThat(first.getStatus()).isEqualTo(201);
    assertThat(replay.getStatus()).isEqualTo(200);
    assertThat(replay.getHeader("X-Idempotent-Replay")).isEqualTo("true");
    assertThat(replay.getHeader("Location")).isEqualTo(first.getHeader("Location"));
    assertThat(body(replay).get("analysis_id")).isEqualTo(body(first).get("analysis_id"));
    assertThat(stored).hasSize(1);

    Mat other = syntheticWound();
    Core.flip(other, other, 1);
    MockHttpServletResponse conflict =
        send(upload(encode(other, ".jpg"), "image/jpeg", "a.jpg").header("Idempotency-Key", "retry-key-0001"));
    assertThat(conflict.getStatus()).isEqualTo(409);
    assertThat(conflict.getContentType()).startsWith("application/problem+json");
    assertThat(body(conflict).get("code").asString()).isEqualTo("idempotency_conflict");
  }

  @Test
  void aKeyUsedByAnotherPersonIsNotVisibleToTheCaller() throws Exception {
    byte[] image = jpeg();
    send(upload(image, "image/jpeg", "a.jpg").header("Idempotency-Key", "shared-key-0001"));
    String firstUid = uid;

    signInAsSomeoneElse();
    assertThat(uid).isNotEqualTo(firstUid);
    MockHttpServletResponse mine = send(upload(image, "image/jpeg", "a.jpg").header("Idempotency-Key", "shared-key-0001"));
    assertThat(mine.getStatus()).isEqualTo(201);
    assertThat(mine.getHeader("X-Idempotent-Replay")).isNull();
  }

  @Test
  void anAnalysisCanBeReadBackByItsOwnerOnly() throws Exception {
    JsonNode created = body(send(upload(jpeg(), "image/jpeg", "a.jpg")));
    String path = "/api/v1/wound-analyses/" + created.get("analysis_id").asString();

    MockHttpServletResponse mine = mvc.perform(get(path).header("Authorization", "Bearer " + token)).andReturn().getResponse();
    assertThat(mine.getStatus()).isEqualTo(200);
    assertThat(body(mine).get("analysis_id")).isEqualTo(created.get("analysis_id"));

    signInAsSomeoneElse();
    MockHttpServletResponse foreign = mvc.perform(get(path).header("Authorization", "Bearer " + token)).andReturn().getResponse();
    assertThat(foreign.getStatus()).isEqualTo(404);
    MockHttpServletResponse malformed = mvc.perform(get("/api/v1/wound-analyses/not-a-uuid")
        .header("Authorization", "Bearer " + token)).andReturn().getResponse();
    assertThat(malformed.getStatus()).isEqualTo(404);
  }

  @Test
  void aPatientOfAnotherPersonIsNotFoundAndNothingIsAnalysed() throws Exception {
    String foreignPatient = UUID.randomUUID().toString();
    patients.put(foreignPatient, new UUID(0, 1).toString());

    MockHttpServletResponse response = send(withField(upload(jpeg(), "image/jpeg", "a.jpg"), "patient_id", foreignPatient));
    assertThat(response.getStatus()).isEqualTo(404);
    assertThat(stored).isEmpty();
    assertThat(send(withField(upload(jpeg(), "image/jpeg", "a.jpg"), "patient_id", "not-a-uuid")).getStatus()).isEqualTo(404);
  }

  @Test
  void patientAndEvaluationMustAgreeAndTheEvaluationDecidesThePatient() throws Exception {
    String patient = UUID.randomUUID().toString();
    String otherPatient = UUID.randomUUID().toString();
    String evaluation = UUID.randomUUID().toString();
    patients.put(patient, uid);
    patients.put(otherPatient, uid);
    evaluations.put(evaluation, new String[] {uid, patient});

    MockHttpServletResponse conflict = send(withField(withField(upload(jpeg(), "image/jpeg", "a.jpg"),
        "evaluation_id", evaluation), "patient_id", otherPatient));
    assertThat(conflict.getStatus()).isEqualTo(409);
    assertThat(body(conflict).get("code").asString()).isEqualTo("clinical_context_conflict");

    MockHttpServletResponse ok = send(withField(upload(jpeg(), "image/jpeg", "a.jpg"), "evaluation_id", evaluation));
    assertThat(ok.getStatus()).isEqualTo(201);
    assertThat(body(ok).at("/subject/patient_id").asString()).isEqualTo(patient);
    assertThat(body(ok).at("/subject/evaluation_id").asString()).isEqualTo(evaluation);
    assertThat(stored.get(0).get("patient_id")).isEqualTo(patient);
  }

  @Test
  void aManualRegionReplacesTheDetectorAndIsEchoed() throws Exception {
    MockHttpServletResponse response = send(withField(upload(jpeg(), "image/jpeg", "a.jpg"), "roi_payload", roi(360, 270, true)));
    JsonNode result = body(response);

    assertThat(response.getStatus()).isEqualTo(201);
    assertThat(result.at("/roi/source").asString()).isEqualTo("manual");
    assertThat(result.at("/roi/confirmed").asBoolean()).isTrue();
    assertThat(result.at("/rois").size()).isEqualTo(1);
    assertThat(result.at("/execution/components/roi").asString()).isEqualTo("manual");
    assertThat(result.at("/visuals/detection/label").asString()).isEqualTo("ROI manual confirmada");
    assertThat(result.at("/metadata/roi_count").asInt()).isEqualTo(1);
  }

  @Test
  void regionsAreCheckedAgainstTheUploadedImage() throws Exception {
    byte[] image = jpeg();
    assertThat(send(withField(upload(image, "image/jpeg", "a.jpg"), "roi_payload", roi(100, 100, true))).getStatus())
        .isEqualTo(422);
    assertThat(send(withField(upload(image, "image/jpeg", "a.jpg"), "roi_payload", roi(360, 270, false))).getStatus())
        .isEqualTo(422);

    MockHttpServletResponse malformed = send(withField(upload(image, "image/jpeg", "a.jpg"), "roi_payload", "{not json:ssn 123"));
    assertThat(malformed.getStatus()).isEqualTo(400);
    assertThat(malformed.getContentAsString()).doesNotContain("ssn 123");
    String many = "[" + String.join(",", java.util.Collections.nCopies(11, roi(360, 270, true))) + "]";
    assertThat(send(withField(upload(image, "image/jpeg", "a.jpg"), "roi_payload", many)).getStatus()).isEqualTo(400);
    assertThat(send(withField(upload(image, "image/jpeg", "a.jpg"), "roi_payload", "[]")).getStatus()).isEqualTo(400);
    assertThat(stored).isEmpty();
  }

  @Test
  void exifOrientationIsAppliedBeforeTheDimensionsAreCompared() throws Exception {
    byte[] rotated = withRotateExif(jpeg());
    JsonNode result = body(send(upload(rotated, "image/jpeg", "a.jpg")));

    assertThat(result.at("/metadata/image_width").asInt()).isEqualTo(270);
    assertThat(result.at("/metadata/image_height").asInt()).isEqualTo(360);
  }

  @Test
  void acceptsWebpAndPng() throws Exception {
    Mat wound = syntheticWound();
    assertThat(send(upload(encode(wound, ".webp"), "image/webp", "a.webp")).getStatus()).isEqualTo(201);
    assertThat(send(upload(encode(wound, ".png"), "image/png", "a.png")).getStatus()).isEqualTo(201);
  }

  @Test
  void noTissueEvidenceDoesNotBecomeNecrosis() throws Exception {
    Mat input = new Mat(128, 128, CvType.CV_8UC3, new Scalar(120, 150, 200));
    Imgproc.rectangle(input, new Point(25, 25), new Point(100, 100), new Scalar(220, 130, 60), -1);
    byte[] image = encode(input, ".png");
    input.release();
    String selection = """
        {"version":"1","tool":"polygon","confirmed":true,"image_width":128,"image_height":128,
         "points":[{"x":0.315,"y":0.315},{"x":0.354,"y":0.315},
                   {"x":0.354,"y":0.354},{"x":0.315,"y":0.354}]}
        """;
    MockHttpServletResponse response = send(withField(upload(image, "image/png", "synthetic.png"),
        "roi_payload", selection));
    JsonNode result = body(response);
    assertThat(response.getStatus()).isEqualTo(201);
    assertThat(result.get("is_valid_wound").asBoolean()).isFalse();
    assertThat(result.get("rejection_reason").asString()).contains("classificar os tecidos");
    assertThat(result.get("primary_tissue").asString()).isEmpty();
    assertThat(result.get("primary_justification").asString()).isEmpty();
    assertThat(result.get("tissues").size()).isZero();
    assertThat(result.at("/inference/tissue_percentages").size()).isZero();
    assertThat(result.at("/interpretation/requires_expert_review").asBoolean()).isTrue();
    assertThat(result.at("/visuals/segmentation").isNull()).isTrue();
  }

  @Test
  void aMissingAutomaticRegionRequiresReviewInsteadOfSegmentingTheWholeImage() throws Exception {
    // The colours pass the preliminary filter but no component can reach 1,200 pixels.
    Mat input = new Mat(32, 32, CvType.CV_8UC3, new Scalar(120, 150, 200));
    Imgproc.rectangle(input, new Point(16, 0), new Point(31, 31), new Scalar(45, 50, 160), -1);
    byte[] image = encode(input, ".png");
    input.release();

    MockHttpServletResponse response = send(upload(image, "image/png", "synthetic.png"));
    JsonNode result = body(response);
    assertThat(response.getStatus()).isEqualTo(201);
    assertThat(result.get("is_valid_wound").asBoolean()).isFalse();
    assertThat(result.get("api_version").asString()).isEqualTo("1.1.0");
    assertThat(result.get("rejection_reason").asString()).contains("delimitar", "manualmente");
    assertThat(result.at("/inference/tissue_percentages").size()).isZero();
    assertThat(result.get("wound_area_px").asLong()).isZero();
    assertThat(result.get("tissues").size()).isZero();
    assertThat(result.get("primary_tissue").asString()).isEmpty();
    assertThat(result.has("roi")).isFalse();
    assertThat(result.has("wound_segmentation")).isFalse();
    assertThat(result.at("/interpretation/requires_expert_review").asBoolean()).isTrue();
    for (String visual : List.of("detection", "segmentation", "combined")) {
      assertThat(result.at("/visuals/" + visual).isNull()).isTrue();
    }

    JsonNode manual = body(send(withField(upload(image, "image/png", "synthetic.png"),
        "roi_payload", roi(32, 32, true))));
    assertThat(manual.get("is_valid_wound").asBoolean()).isTrue();
    assertThat(manual.at("/roi/source").asString()).isEqualTo("manual");
    assertThat(manual.get("wound_area_px").asLong()).isBetween(1L, 1023L);
  }

  @Test
  void aPictureWithoutWoundFeaturesIsRejectedInTheResultNotAsAnError() throws Exception {
    byte[] flat = encode(new Mat(240, 320, CvType.CV_8UC3, new Scalar(128, 128, 128)), ".jpg");
    JsonNode result = body(send(upload(flat, "image/jpeg", "a.jpg")));

    assertThat(result.get("is_valid_wound").asBoolean()).isFalse();
    assertThat(result.get("rejection_reason").asString()).contains("não apresenta características");
    assertThat(result.at("/visuals/detection").isNull()).isTrue();
    assertThat(result.at("/interpretation/requires_expert_review").asBoolean()).isTrue();
  }

  @Test
  void refusesMalformedRequestsWithoutEchoingTheirContent() throws Exception {
    byte[] image = jpeg();
    MockHttpServletResponse noImage = send(upload(null, "image/jpeg", null));
    assertThat(noImage.getStatus()).isEqualTo(400);
    assertThat(body(noImage).get("code").asString()).isEqualTo("missing_image");

    assertThat(send(upload(image, "image/jpeg", "a.jpg").part(
        new MockPart("extra", "secret.png", image))).getStatus()).isEqualTo(400);
    assertThat(send(withField(upload(image, "image/jpeg", "a.jpg"), "notes", "Paciente com diabetes")).getStatus())
        .isEqualTo(400);
    assertThat(send(withField(upload(image, "image/jpeg", "a.jpg"), "patient_id", "x".repeat(81))).getStatus())
        .isEqualTo(400);
    assertThat(send(upload(image, "image/jpeg", "a.jpg").header("Idempotency-Key", "short")).getStatus()).isEqualTo(400);
    assertThat(send(upload(new byte[0], "image/jpeg", "a.jpg")).getStatus()).isEqualTo(400);
    assertThat(send(upload("not an image".getBytes(StandardCharsets.UTF_8), "image/jpeg", "a.jpg")).getStatus()).isEqualTo(415);
    assertThat(send(upload("GIF89a.....".getBytes(StandardCharsets.UTF_8), "image/gif", "a.gif")).getStatus()).isEqualTo(415);
    assertThat(send(upload(image, "image/png", "a.jpg")).getStatus()).isEqualTo(415);
    assertThat(send(upload(image, "image/jpeg", "a.png")).getStatus()).isEqualTo(415);

    MockHttpServletRequestBuilderHolder.assertJsonIsRefused(mvc, token);
  }

  @Test
  void anImageWithTooManyPixelsIsRefusedBeforeItIsDecoded() throws Exception {
    byte[] png = new byte[33];
    byte[] header = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0x13, (byte) 0x88,
        0, 0, 0x13, (byte) 0x88, 8, 2, 0, 0, 0};
    System.arraycopy(header, 0, png, 0, header.length);
    assertThat(send(upload(png, "image/png", "bomb.png")).getStatus()).isEqualTo(413);
  }

  @Test
  void whenSupabaseIsDownNothingIsAnalysedAndTheAnswerIsAProblem() throws Exception {
    String patient = UUID.randomUUID().toString();
    patients.put(patient, uid);
    supabaseDown = true;
    MockHttpServletResponse response = send(withField(upload(jpeg(), "image/jpeg", "a.jpg"), "patient_id", patient));

    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(body(response).get("code").asString()).isEqualTo("persistence_unavailable");
    assertThat(response.getContentAsString()).doesNotContain(token);
  }

  @Test
  void aResultThatCannotBeSavedIsNotReturned() throws Exception {
    when(supabase.insert(anyString(), eq("wound_analysis_results"), anyMap(), any())).thenReturn(JSON.createArrayNode());
    MockHttpServletResponse response = send(upload(jpeg(), "image/jpeg", "a.jpg"));

    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(body(response).get("code").asString()).isEqualTo("persistence_unavailable");
  }

  @Test
  void creationIsRateLimitedPerPerson() throws Exception {
    int last = 0;
    for (int i = 0; i < 25 && last != 429; i++) {
      last = send(upload(null, "image/jpeg", null)).getStatus();
    }
    assertThat(last).isEqualTo(429);
  }

  // ---- shared contract ---------------------------------------------------------------------

  private static final java.nio.file.Path EXAMPLE =
      java.nio.file.Path.of("..", "..", "..", "contracts", "clinical", "examples", "wound-analysis-result.example.json");
  /** 1x1 PNG: the example keeps the shape of the visuals without carrying an image. */
  private static final String PIXEL = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

  /** Structure of a JSON value: key sets, array element shape and scalar kinds; null matches anything. */
  static Object shape(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (node.isObject()) {
      java.util.TreeMap<String, Object> keys = new java.util.TreeMap<>();
      node.properties().forEach(entry -> keys.put(entry.getKey(), shape(entry.getValue())));
      return keys;
    }
    if (node.isArray()) {
      return node.isEmpty() ? List.of() : List.of(shape(node.get(0)));
    }
    return node.isBoolean() ? "boolean" : node.isNumber() ? "number" : "string";
  }

  static void assertSameShape(Object actual, Object expected, String path) {
    if (actual == null || expected == null) {
      return;
    }
    if (actual instanceof Map<?, ?> a && expected instanceof Map<?, ?> e) {
      assertThat(a.keySet()).as("keys at " + path).isEqualTo(e.keySet());
      a.forEach((key, value) -> assertSameShape(value, e.get(key), path + "/" + key));
    } else if (actual instanceof List<?> a && expected instanceof List<?> e) {
      if (!a.isEmpty() && !e.isEmpty()) {
        assertSameShape(a.get(0), e.get(0), path + "[]");
      }
    } else {
      assertThat(actual).as("type at " + path).isEqualTo(expected);
    }
  }

  @Test
  void theResultKeepsTheShapeOfTheSharedContractExample() throws Exception {
    JsonNode result = body(send(upload(jpeg(), "image/jpeg", "a.jpg")));

    String dump = System.getProperty("heal.contract.dump");
    if (dump != null) {
      var copy = (tools.jackson.databind.node.ObjectNode) result.deepCopy();
      for (String visual : List.of("detection", "segmentation", "combined")) {
        var node = (tools.jackson.databind.node.ObjectNode) copy.at("/visuals/" + visual);
        node.put("data_url", "data:" + node.get("mime_type").asString() + ";base64," + PIXEL);
      }
      copy.put("analysis_id", "00000000-0000-4000-8000-000000000001");
      copy.put("case_id", "00000000-0000-4000-8000-000000000001");
      copy.put("generated_at", "2026-01-01T12:00:00.000000+00:00");
      copy.put("processing_time_ms", 1.0);
      var links = (tools.jackson.databind.node.ObjectNode) copy.get("links");
      links.put("self", "/api/v1/wound-analyses/00000000-0000-4000-8000-000000000001");
      var metadata = (tools.jackson.databind.node.ObjectNode) copy.get("metadata");
      metadata.put("analysis_id", "00000000-0000-4000-8000-000000000001");
      metadata.put("evaluation_date", "2026-01-01T12:00:00.000000+00:00");
      metadata.put("image_sha256", "0".repeat(64));
      ((tools.jackson.databind.node.ObjectNode) copy.get("execution")).put("processing_time_ms", 1.0);
      java.nio.file.Files.writeString(java.nio.file.Path.of(dump), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(copy) + System.lineSeparator());
    }

    JsonNode example = JSON.readTree(java.nio.file.Files.readString(EXAMPLE));
    assertSameShape(shape(result), shape(example), "");
    assertThat(result.get("contract_version").asString()).isEqualTo(example.get("contract_version").asString())
        .isEqualTo(WoundAnalysisContract.CONTRACT_VERSION);
    assertThat(result.get("model_version").asString()).isEqualTo(WoundAnalysisContract.MODEL_VERSION);
    assertThat(result.at("/inference/wound_area_status").asString()).isEqualTo("unavailable_no_scale");
    assertThat(result.at("/inference/confidence_status").asString()).isEqualTo("unavailable_no_learned_model");
    assertThat(body(mvc.perform(get("/api/v1/wound-analyses/capabilities").header("Authorization", "Bearer " + token))
        .andReturn().getResponse()).get("contract_version").asString()).isEqualTo(result.get("contract_version").asString());
  }

  @Test
  void theLegacyAnalyzeRouteRunsTheSamePipelineAndAnnouncesItsSuccessor() throws Exception {
    byte[] image = jpeg();
    MockHttpServletResponse legacy = mvc.perform(
            multipart(HttpMethod.POST, "/api/v1/analyze").part(new MockPart("image", "a.jpg", image))
                .header("Authorization", "Bearer " + token))
        .andReturn().getResponse();
    JsonNode result = body(legacy);

    assertThat(legacy.getStatus()).isEqualTo(200);
    assertThat(legacy.getHeader("Deprecation")).isEqualTo("true");
    assertThat(legacy.getHeader("Link")).contains("/api/v1/wound-analyses").contains("successor-version");
    assertThat(result.get("resource_type").asString()).isEqualTo("wound_analysis");
    assertThat(result.get("contract_version").asString()).isEqualTo(WoundAnalysisContract.CONTRACT_VERSION);
    assertThat(result.at("/execution/mode").asString()).isEqualTo("deterministic_fallback");
    assertThat(stored).hasSize(1);

    MockHttpServletResponse unauthenticated = mvc.perform(multipart(HttpMethod.POST, "/api/v1/analyze")
        .part(new MockPart("image", "a.jpg", image))).andReturn().getResponse();
    assertThat(unauthenticated.getStatus()).isEqualTo(401);
  }

  /** The route takes uploads only: a JSON body has no image. */
  private static final class MockHttpServletRequestBuilderHolder {
    static void assertJsonIsRefused(MockMvc mvc, String token) throws Exception {
      MockHttpServletResponse response = mvc.perform(
              org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/wound-analyses")
                  .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content("{}"))
          .andReturn().getResponse();
      assertThat(response.getStatus()).isEqualTo(400);
    }
  }
}
