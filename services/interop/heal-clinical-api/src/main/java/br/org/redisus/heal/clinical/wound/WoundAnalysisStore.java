package br.org.redisus.heal.clinical.wound;

import br.org.redisus.heal.clinical.supabase.SupabaseClient;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Wound analyses live in Supabase ({@code wound_analysis_results}), read and written with the
 * caller's own token: row level security keeps each result, patient and evaluation private to its
 * owner, so there is no separate authorisation code to get wrong.
 */
class WoundAnalysisStore {

  /** A stored analysis and the data needed to decide whether a retry is the same request. */
  record Stored(String id, String requestHash, JsonNode payload) {}

  private static final String TABLE = "wound_analysis_results";
  private static final String COLUMNS = "id,request_hash,payload";

  private final SupabaseClient supabase;

  WoundAnalysisStore(SupabaseClient supabase) {
    this.supabase = supabase;
  }

  boolean configured() {
    return supabase.configured();
  }

  /** Whether the caller owns this patient. Ids reach the filter only after UUID validation. */
  boolean ownsPatient(String token, String patientId) {
    return !supabase.select(token, "patients", Map.of("id", "eq." + patientId, "select", "id", "limit", "1")).isEmpty();
  }

  /** The patient of an evaluation the caller owns, empty when there is none. */
  Optional<String> evaluationPatient(String token, String evaluationId) {
    JsonNode rows = supabase.select(token, "evaluations",
        Map.of("id", "eq." + evaluationId, "select", "id,patient_id", "limit", "1"));
    if (rows.isEmpty() || rows.get(0).get("patient_id") == null) {
      return Optional.empty();
    }
    return Optional.of(rows.get(0).get("patient_id").asString());
  }

  Optional<Stored> find(String token, String analysisId) {
    return first(supabase.select(token, TABLE, Map.of("id", "eq." + analysisId, "select", COLUMNS, "limit", "1")));
  }

  /** The caller's analysis created with this key. The owner filter is explicit as well as RLS. */
  Optional<Stored> findByKey(String token, String ownerUid, String key) {
    return first(supabase.select(token, TABLE, Map.of(
        "owner_uid", "eq." + ownerUid, "idempotency_key", "eq." + key, "select", COLUMNS, "limit", "1")));
  }

  /**
   * @return false when another request with the same idempotency key won the race
   */
  boolean save(String token, String ownerUid, String analysisId, String patientId, String evaluationId,
      String requestHash, String idempotencyKey, Map<String, Object> payload) {
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("id", analysisId);
    row.put("owner_uid", ownerUid);
    row.put("patient_id", patientId);
    row.put("evaluation_id", evaluationId);
    row.put("request_hash", requestHash);
    row.put("idempotency_key", idempotencyKey);
    row.put("status", "completed");
    row.put("payload", payload);
    return !supabase.insert(token, TABLE, row, "owner_uid,idempotency_key").isEmpty();
  }

  private static Optional<Stored> first(JsonNode rows) {
    if (rows.isEmpty()) {
      return Optional.empty();
    }
    JsonNode row = rows.get(0);
    return Optional.of(new Stored(row.get("id").asString(), row.get("request_hash").asString(), row.get("payload")));
  }
}
