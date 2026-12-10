package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.clinical.config.ClinicalApiProperties;
import br.org.redisus.heal.clinical.web.ApiException;
import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import br.org.redisus.heal.wound.ManualRoi;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.imgcodecs.Imgcodecs;

/**
 * Runs the Java clinical analyzer for one upload. The analysis is CPU and memory heavy, so only a
 * few run at once; the others wait briefly and then get a 503 instead of exhausting the process.
 */
class WoundAnalysisService {

  private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSxxx");

  private final ClinicalApiProperties.Wound limits;
  private final Clock clock;
  private final Semaphore permits;
  private volatile ClinicalWoundAnalyzer analyzer;

  WoundAnalysisService(ClinicalApiProperties.Wound limits, Clock clock) {
    this.limits = limits;
    this.clock = clock;
    this.permits = new Semaphore(Math.max(1, limits.maxConcurrent()), true);
  }

  /** Whether the OpenCV runtime could be loaded. Retried on each call until it succeeds. */
  boolean available() {
    return analyzer() != null;
  }

  private ClinicalWoundAnalyzer analyzer() {
    ClinicalWoundAnalyzer current = analyzer;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      if (analyzer == null) {
        try {
          analyzer = new ClinicalWoundAnalyzer();
        } catch (RuntimeException | LinkageError e) {
          return null;
        }
      }
      return analyzer;
    }
  }

  static String sha256(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Digest that decides whether a retry with the same Idempotency-Key is the same request: the
   * sanitised image, the clinical context and the regions, each length-prefixed.
   */
  static String requestHash(UploadedImage image, String patientId, String evaluationId, List<RoiPayload> regions) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, image.content());
      update(digest, (patientId == null ? "" : patientId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      update(digest, (evaluationId == null ? "" : evaluationId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      tools.jackson.databind.json.JsonMapper json = tools.jackson.databind.json.JsonMapper.builder().build();
      for (int i = 0; i < regions.size(); i++) {
        update(digest, json.writeValueAsBytes(regions.get(i).metadata(i + 1)));
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void update(MessageDigest digest, byte[] part) {
    digest.update(java.nio.ByteBuffer.allocate(8).putLong(part.length).array());
    digest.update(part);
  }

  /** The {@code wound_analysis} resource for this upload. */
  Map<String, Object> analyze(
      UploadedImage image, String analysisId, String patientId, String evaluationId, List<RoiPayload> regions) {
    ClinicalWoundAnalyzer engine = analyzer();
    if (engine == null) {
      throw unavailable();
    }
    boolean acquired;
    try {
      acquired = permits.tryAcquire(limits.acquireTimeout().toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw busy();
    }
    if (!acquired) {
      throw busy();
    }
    long started = System.nanoTime();
    Mat bgr = null;
    List<Mat> masks = List.of();
    try {
      bgr = Imgcodecs.imdecode(new MatOfByte(image.content()), Imgcodecs.IMREAD_COLOR);
      if (bgr.empty()) {
        throw new ApiException(415, "uploaded file is not a valid image");
      }
      List<Map<String, Object>> metadata = new ArrayList<>();
      for (int i = 0; i < regions.size(); i++) {
        metadata.add(regions.get(i).metadata(i + 1));
      }
      masks = RoiMasks.build(regions, bgr.cols(), bgr.rows());
      ManualRoi manual = new ManualRoi(masks, metadata, summary(metadata));

      long analysisStart = System.nanoTime();
      ClinicalWoundAnalyzer.Analysis analysis = engine.analyzeDetailed(bgr, manual);
      double analysisMs = (System.nanoTime() - analysisStart) / 1e6;

      String generatedAt = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC).format(ISO);
      double totalMs = (System.nanoTime() - started) / 1e6;
      return WoundAnalysisContract.result(analysis, analysisId, patientId, evaluationId, image,
          sha256(image.content()), metadata, manual.summary(), generatedAt, analysisMs, totalMs);
    } catch (LinkageError | OutOfMemoryError e) {
      throw unavailable();
    } finally {
      if (bgr != null) {
        bgr.release();
      }
      masks.forEach(Mat::release);
      permits.release();
    }
  }

  /** Metadata of the selection as a whole, as the Python route builds it. */
  static Map<String, Object> summary(List<Map<String, Object>> metadata) {
    if (metadata.isEmpty()) {
      return Map.of();
    }
    if (metadata.size() == 1) {
      return new LinkedHashMap<>(metadata.get(0));
    }
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("confirmed", true);
    summary.put("selection_count", metadata.size());
    summary.put("source", "manual");
    List<Object> tools = new ArrayList<>();
    for (Map<String, Object> item : metadata) {
      if (item.get("tool") != null) {
        tools.add(item.get("tool"));
      }
    }
    summary.put("tools", tools);
    summary.put("version", String.valueOf(metadata.get(0).get("version")));
    return summary;
  }

  private static ApiException unavailable() {
    return new ApiException(503, "analyzer_unavailable", "Motor clínico indisponível",
        "O motor canônico do HEAL+ não pôde ser inicializado. Tente novamente mais tarde.");
  }

  private static ApiException busy() {
    return new ApiException(503, "analyzer_busy", "Motor clínico ocupado",
        "Há muitas análises em andamento. Aguarde alguns segundos e tente novamente.");
  }
}
