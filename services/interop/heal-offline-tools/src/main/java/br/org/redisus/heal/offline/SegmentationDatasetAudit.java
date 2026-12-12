package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Privacy-minimized release audit for an indexed segmentation dataset. */
final class SegmentationDatasetAudit {
  private static final int NEAR_DUPLICATE_DISTANCE = 3;
  private static final int MAX_NEAR_DUPLICATE_COMPARISONS = 250_000;

  private SegmentationDatasetAudit() {}

  static Map<String, Object> audit(SegmentationSamples.Discovery discovery, MaskTaxonomy taxonomy)
      throws IOException {
    List<SegmentationSamples.Sample> samples = discovery.samples();
    List<Map<String, Object>> rows = new ArrayList<>(), reviewQueue = new ArrayList<>();
    Map<String, List<String>> imageHashGroups = new LinkedHashMap<>();
    Map<String, String> imageHashBySample = new HashMap<>();
    List<ImageHash> imageHashes = new ArrayList<>();
    Map<Integer, Long> classPixels = new TreeMap<>(), classImages = new TreeMap<>();
    Map<String, Map<Integer, Long>> splitPixels = new TreeMap<>();
    Map<String, Long> formats = new TreeMap<>(),
        dimensions = new TreeMap<>(),
        channels = new TreeMap<>();
    int decodeFailures = 0;

    for (SegmentationSamples.Sample sample : samples) {
      List<String> reasons = new ArrayList<>();
      Map<String, Object> row =
          linked(
              "sample_id",
              sample.sampleId(),
              "split",
              orEmpty(sample.split()),
              "has_patient_group",
              nonempty(sample.patientToken()),
              "has_lesion_group",
              nonempty(sample.lesionToken()),
              "has_device_group",
              nonempty(sample.deviceToken()),
              "image_status",
              "missing",
              "mask_status",
              "missing");
      Integer imageWidth = null, imageHeight = null;
      if (!Files.exists(sample.imagePath())) {
        reasons.add("missing_image");
      } else {
        try {
          Map<String, Object> properties = SegmentationAuditProperties.image(sample.imagePath());
          imageWidth = integer(properties, "width");
          imageHeight = integer(properties, "height");
          row.put("image_status", "ok");
          for (String key :
              List.of(
                  "width",
                  "height",
                  "channels",
                  "format",
                  "blur_variance",
                  "underexposed_ratio",
                  "overexposed_ratio",
                  "specular_ratio",
                  "has_exif",
                  "has_gps_exif")) {
            row.put(key, properties.get(key));
          }
          reasons.addAll(strings(properties.get("warnings")));
          increment(formats, String.valueOf(properties.get("format")));
          increment(dimensions, imageWidth + "x" + imageHeight);
          increment(channels, String.valueOf(properties.get("channels")));
          String hash = SegmentationAuditProperties.sha256(sample.imagePath());
          imageHashGroups
              .computeIfAbsent(hash, ignored -> new ArrayList<>())
              .add(sample.sampleId());
          imageHashBySample.put(sample.sampleId(), hash);
          imageHashes.add(
              new ImageHash(
                  sample.sampleId(),
                  SegmentationAuditProperties.differenceHash(sample.imagePath())));
        } catch (IOException | RuntimeException ex) {
          decodeFailures++;
          reasons.add("image_decode_failed");
          row.put("image_status", "decode_failed");
        }
      }
      if (sample.maskPath() == null || !Files.exists(sample.maskPath())) {
        reasons.add("missing_mask");
      } else {
        try {
          Map<String, Object> properties =
              SegmentationAuditProperties.mask(
                  sample.maskPath(),
                  imageWidth == null ? -1 : imageWidth,
                  imageHeight == null ? -1 : imageHeight,
                  taxonomy);
          row.put("mask_status", "ok");
          row.put("mask_class_values", classValues(properties.get("class_values")));
          row.put("foreground_ratio", properties.get("foreground_ratio"));
          row.put("ignore_ratio", properties.get("ignore_ratio"));
          reasons.addAll(strings(properties.get("warnings")));
          Map<Integer, Long> split =
              splitPixels.computeIfAbsent(orUnassigned(sample.split()), ignored -> new TreeMap<>());
          Map<String, Object> counts = stringObjectMap(properties.get("class_pixel_counts"));
          for (var entry : counts.entrySet()) {
            int value = Integer.parseInt(entry.getKey());
            long count = ((Number) entry.getValue()).longValue();
            classPixels.merge(value, count, Long::sum);
            split.merge(value, count, Long::sum);
            if (count > 0) classImages.merge(value, 1L, Long::sum);
          }
        } catch (IOException | RuntimeException ex) {
          decodeFailures++;
          reasons.add("mask_decode_failed");
          row.put("mask_status", "decode_failed");
        }
      }
      reasons = new ArrayList<>(new TreeSet<>(reasons));
      row.put("review_reason_codes", String.join(",", reasons));
      row.put("status", reasons.isEmpty() ? "accepted" : "review");
      rows.add(row);
      if (!reasons.isEmpty())
        reviewQueue.add(linked("sample_id", sample.sampleId(), "reason_codes", reasons));
    }

    List<List<String>> duplicateGroups = new ArrayList<>();
    for (List<String> ids : imageHashGroups.values())
      if (ids.size() > 1) {
        ids.sort(String::compareTo);
        duplicateGroups.add(ids);
      }
    Map<String, String> splitBySample = new HashMap<>();
    for (var sample : samples) splitBySample.put(sample.sampleId(), sample.split());
    List<List<String>> crossSplitDuplicates =
        duplicateGroups.stream()
            .filter(
                group ->
                    group.stream()
                            .map(splitBySample::get)
                            .filter(SegmentationDatasetAudit::nonempty)
                            .distinct()
                            .count()
                        > 1)
            .toList();

    List<Map<String, Object>> nearPairs = new ArrayList<>();
    int comparisons = 0;
    boolean comparisonLimitReached = false;
    outer:
    for (int i = 0; i < imageHashes.size(); i++) {
      ImageHash left = imageHashes.get(i);
      for (int j = i + 1; j < imageHashes.size(); j++) {
        ImageHash right = imageHashes.get(j);
        if (++comparisons > MAX_NEAR_DUPLICATE_COMPARISONS) {
          comparisonLimitReached = true;
          break outer;
        }
        if (imageHashBySample.get(left.sampleId()).equals(imageHashBySample.get(right.sampleId())))
          continue;
        int distance = Long.bitCount(left.hash() ^ right.hash());
        if (distance <= NEAR_DUPLICATE_DISTANCE)
          nearPairs.add(
              linked(
                  "left_sample_id",
                  left.sampleId(),
                  "right_sample_id",
                  right.sampleId(),
                  "distance",
                  distance));
      }
    }
    List<Map<String, Object>> patientLeaks = leaks(samples, Group.PATIENT),
        lesionLeaks = leaks(samples, Group.LESION);
    List<Map<String, Object>> crossNear =
        nearPairs.stream()
            .filter(
                pair -> {
                  String a = splitBySample.get(pair.get("left_sample_id")),
                      b = splitBySample.get(pair.get("right_sample_id"));
                  return nonempty(a) && nonempty(b) && !a.equals(b);
                })
            .toList();
    long paired =
        rows.stream()
            .filter(
                row -> "ok".equals(row.get("image_status")) && "ok".equals(row.get("mask_status")))
            .count();
    long patientCoverage = samples.stream().filter(s -> nonempty(s.patientToken())).count();
    long lesionCoverage = samples.stream().filter(s -> nonempty(s.lesionToken())).count();

    List<String> blockers = new ArrayList<>();
    if (samples.isEmpty()) blockers.add("no_images_found");
    if (paired == 0) blockers.add("no_decodable_image_mask_pairs");
    if (!discovery.orphanMaskIds().isEmpty()) blockers.add("masks_without_images");
    if (decodeFailures > 0) blockers.add("undecodable_files");
    if (hasReason(reviewQueue, "unexpected_mask_values")) blockers.add("unexpected_mask_values");
    if (hasReason(reviewQueue, "image_mask_size_mismatch"))
      blockers.add("image_mask_size_mismatch");
    if (patientCoverage < samples.size()) blockers.add("patient_group_identifiers_incomplete");
    if (lesionCoverage < samples.size()) blockers.add("lesion_group_identifiers_incomplete");
    if (!patientLeaks.isEmpty()) blockers.add("patient_split_leak");
    if (!lesionLeaks.isEmpty()) blockers.add("lesion_split_leak");
    if (!crossSplitDuplicates.isEmpty()) blockers.add("exact_duplicate_cross_split");
    if (!crossNear.isEmpty()) blockers.add("near_duplicate_cross_split_requires_review");
    if (!taxonomy.clinicallyValidated()) blockers.add("taxonomy_requires_clinical_validation");

    List<Integer> allowed = new ArrayList<>();
    for (int value = 0; value < taxonomy.size(); value++) allowed.add(value);
    allowed.add(taxonomy.ignoreIndex());
    long totalClassPixels =
        classPixels.entrySet().stream()
            .filter(e -> e.getKey() != taxonomy.ignoreIndex())
            .mapToLong(Map.Entry::getValue)
            .sum();
    Map<String, Object> distribution = new LinkedHashMap<>();
    for (int value : allowed)
      distribution.put(
          String.valueOf(value),
          linked(
              "pixels",
              classPixels.getOrDefault(value, 0L),
              "ratio",
              round(
                  classPixels.getOrDefault(value, 0L) / (double) Math.max(totalClassPixels, 1), 8),
              "images",
              classImages.getOrDefault(value, 0L)));
    List<Integer> foreground =
        allowed.stream().filter(v -> v != taxonomy.ignoreIndex() && v != 0).toList();
    List<Integer> missingForeground =
        foreground.stream().filter(v -> classPixels.getOrDefault(v, 0L) == 0).toList();
    List<Long> nonzero =
        foreground.stream().map(classPixels::get).filter(v -> v != null && v > 0).toList();
    Double imbalance =
        nonzero.size() >= 2
            ? (double) nonzero.stream().mapToLong(Long::longValue).max().orElseThrow()
                / nonzero.stream().mapToLong(Long::longValue).min().orElseThrow()
            : null;
    if (paired > 0 && !missingForeground.isEmpty())
      blockers.add("trainable_foreground_classes_missing");

    TreeSet<String> splitNames = new TreeSet<>();
    for (var sample : samples) splitNames.add(orUnassigned(sample.split()));
    Map<String, Object> splitProfile = new LinkedHashMap<>();
    for (String split : splitNames) {
      Map<String, Object> classCounts = new LinkedHashMap<>();
      for (int value : allowed)
        classCounts.put(
            String.valueOf(value),
            splitPixels.getOrDefault(split, Map.of()).getOrDefault(value, 0L));
      splitProfile.put(
          split,
          linked(
              "images",
              samples.stream().filter(s -> orUnassigned(s.split()).equals(split)).count(),
              "patient_groups",
              splitGroups(samples, split, Group.PATIENT),
              "lesion_groups",
              splitGroups(samples, split, Group.LESION),
              "device_groups",
              splitGroups(samples, split, Group.DEVICE),
              "class_pixels",
              classCounts));
    }
    blockers = new ArrayList<>(new TreeSet<>(blockers));

    return linked(
        "schema_version",
        "1.0",
        "generated_at",
        Instant.now().toString(),
        "privacy",
        linked(
            "raw_paths_in_report",
            false,
            "raw_group_identifiers_in_report",
            false,
            "clinical_previews_generated",
            false),
        "taxonomy",
        linked(
            "version",
            taxonomy.version(),
            "status",
            taxonomy.status(),
            "clinically_validated",
            taxonomy.clinicallyValidated(),
            "ignore_index",
            taxonomy.ignoreIndex(),
            "allowed_mask_values",
            allowed),
        "summary",
        linked(
            "images_discovered",
            samples.size(),
            "masks_discovered",
            samples.stream().filter(s -> s.maskPath() != null).count()
                + discovery.orphanMaskIds().size(),
            "paired_decodable_samples",
            paired,
            "images_without_masks",
            samples.stream().filter(s -> s.maskPath() == null).count(),
            "masks_without_images",
            discovery.orphanMaskIds().size(),
            "samples_requiring_review",
            reviewQueue.size(),
            "patient_group_coverage",
            patientCoverage,
            "lesion_group_coverage",
            lesionCoverage,
            "decode_failures",
            decodeFailures),
        "image_profile",
        linked("formats", formats, "dimensions", dimensions, "channels", channels),
        "class_distribution",
        distribution,
        "class_balance",
        linked(
            "missing_foreground_class_values",
            missingForeground,
            "max_to_min_present_foreground_pixel_ratio",
            imbalance == null ? null : round(imbalance, 4),
            "warning",
            imbalance != null && imbalance >= 10.0
                ? "high_pixel_imbalance_requires_weighting_or_sampling_review"
                : null),
        "group_profiles",
        linked(
            "patient_images_per_group_histogram",
            histogram(samples, Group.PATIENT),
            "lesion_images_per_group_histogram",
            histogram(samples, Group.LESION),
            "device_images_per_group_histogram",
            histogram(samples, Group.DEVICE),
            "skin_tone",
            linked(
                "collected",
                false,
                "reason",
                "not_processed_without_explicit_authorized_metadata")),
        "split_profile",
        splitProfile,
        "mask_encoding",
        linked(
            "expected",
            "indexed_single_channel",
            "classes_mutually_exclusive_by_encoding",
            true,
            "overlap_check",
            "not_applicable_to_valid_indexed_masks"),
        "duplicates",
        linked(
            "exact_duplicate_groups",
            duplicateGroups,
            "cross_split_exact_duplicate_groups",
            crossSplitDuplicates,
            "near_duplicate_distance",
            NEAR_DUPLICATE_DISTANCE,
            "near_duplicate_pairs",
            nearPairs,
            "cross_split_near_duplicate_pairs",
            crossNear,
            "comparisons",
            comparisons,
            "comparison_limit_reached",
            comparisonLimitReached),
        "split_integrity",
        linked("patient_leaks", patientLeaks, "lesion_leaks", lesionLeaks),
        "orphan_mask_ids",
        discovery.orphanMaskIds(),
        "release_blockers",
        blockers,
        "samples",
        rows,
        "review_queue",
        reviewQueue);
  }

  private record ImageHash(String sampleId, long hash) {}

  private enum Group {
    PATIENT,
    LESION,
    DEVICE
  }

  private static boolean nonempty(String value) {
    return value != null && !value.isBlank();
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  private static String orUnassigned(String value) {
    return nonempty(value) ? value : "unassigned";
  }

  private static int integer(Map<String, Object> map, String key) {
    return ((Number) map.get(key)).intValue();
  }

  private static void increment(Map<String, Long> map, String key) {
    map.merge(key, 1L, Long::sum);
  }

  private static double round(double value, int places) {
    double factor = Math.pow(10, places);
    return Math.round(value * factor) / factor;
  }

  private static List<String> strings(Object value) {
    if (!(value instanceof Iterable<?> iterable)) return List.of();
    List<String> result = new ArrayList<>();
    for (Object item : iterable) result.add(String.valueOf(item));
    return result;
  }

  private static String classValues(Object value) {
    List<?> list = value instanceof List<?> items ? items : List.of();
    return String.join(",", list.stream().map(String::valueOf).toList());
  }

  private static Map<String, Object> stringObjectMap(Object value) {
    if (!(value instanceof Map<?, ?> map)) return Map.of();
    Map<String, Object> out = new TreeMap<>();
    map.forEach((k, v) -> out.put(String.valueOf(k), v));
    return out;
  }

  private static boolean hasReason(List<Map<String, Object>> queue, String code) {
    return queue.stream().anyMatch(item -> strings(item.get("reason_codes")).contains(code));
  }

  private static Map<String, Object> linked(Object... values) {
    Map<String, Object> result = new LinkedHashMap<>();
    for (int i = 0; i < values.length; i += 2) result.put((String) values[i], values[i + 1]);
    return result;
  }

  private static String token(SegmentationSamples.Sample sample, Group group) {
    return switch (group) {
      case PATIENT -> sample.patientToken();
      case LESION -> sample.lesionToken();
      case DEVICE -> sample.deviceToken();
    };
  }

  private static List<Map<String, Object>> leaks(
      List<SegmentationSamples.Sample> samples, Group group) {
    Map<String, Set<String>> byToken = new TreeMap<>();
    for (var sample : samples)
      if (nonempty(token(sample, group)) && nonempty(sample.split()))
        byToken
            .computeIfAbsent(token(sample, group), ignored -> new TreeSet<>())
            .add(sample.split());
    List<Map<String, Object>> result = new ArrayList<>();
    byToken.forEach(
        (key, value) -> {
          if (value.size() > 1)
            result.add(linked("group_token", key, "splits", new ArrayList<>(value)));
        });
    return result;
  }

  private static int splitGroups(
      List<SegmentationSamples.Sample> samples, String split, Group group) {
    Set<String> result = new HashSet<>();
    for (var sample : samples)
      if (orUnassigned(sample.split()).equals(split) && nonempty(token(sample, group)))
        result.add(token(sample, group));
    return result.size();
  }

  private static Map<String, Integer> histogram(
      List<SegmentationSamples.Sample> samples, Group group) {
    Map<String, Integer> sizes = new HashMap<>();
    for (var sample : samples)
      if (nonempty(token(sample, group))) sizes.merge(token(sample, group), 1, Integer::sum);
    Map<String, Integer> result = new TreeMap<>();
    for (int size : sizes.values()) result.merge(String.valueOf(size), 1, Integer::sum);
    return result;
  }
}
