package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class ClassificationAudit {
  private ClassificationAudit() {}

  static Report audit(Path root, int distanceThreshold) throws IOException {
    var byDigest = new LinkedHashMap<String, List<ImageRecord>>();
    var classCounts = new TreeMap<String, Integer>();
    var failures = new ArrayList<Failure>();
    int files = 0;
    for (Path path : DatasetImages.list(root, true)) {
      Path relative = root.relativize(path);
      String label = relative.getNameCount() == 1 ? "__unlabeled__" : relative.getName(0).toString();
      try {
        long hash = GrayResampling.differenceHash(DatasetImages.read(path));
        var entry = new ImageRecord(DatasetImages.portable(relative), label, hash);
        byDigest.computeIfAbsent(ArtifactFetcher.sha256(path), key -> new ArrayList<>()).add(entry);
        classCounts.merge(label, 1, Integer::sum);
        files++;
      } catch (IOException failure) {
        failures.add(new Failure(DatasetImages.portable(relative), "undecodable_image"));
      }
    }

    var uniqueCounts = new TreeMap<String, Integer>();
    var conflicts = new ArrayList<Conflict>();
    int duplicateGroups = 0;
    int conflictGroups = 0;
    int conflictFiles = 0;
    for (var entry : byDigest.entrySet()) {
      var group = entry.getValue();
      var labels = group.stream().map(ImageRecord::label).distinct().sorted().toList();
      if (group.size() > 1) {
        duplicateGroups++;
      }
      if (labels.size() > 1) {
        conflictGroups++;
        conflictFiles += group.size();
        if (conflicts.size() < 50) {
          conflicts.add(new Conflict(entry.getKey(), labels, group.stream().map(ImageRecord::path).toList()));
        }
      } else {
        uniqueCounts.merge(labels.getFirst(), 1, Integer::sum);
      }
    }
    var blockers = new ArrayList<String>();
    if (!failures.isEmpty()) {
      blockers.add("undecodable_images");
    }
    if (conflictGroups > 0) {
      blockers.add("exact_images_with_conflicting_labels");
    }
    if (duplicateGroups > 0) {
      blockers.add("exact_duplicates_require_grouped_split");
    }
    blockers.add("patient_identifiers_unavailable_for_patient_level_split");

    var near = findNearDuplicates(byDigest.values().stream().map(List::getFirst).toList(), distanceThreshold);
    return new Report(DatasetImages.portable(root), files, files, failures, byDigest.size(), duplicateGroups,
        files - byDigest.size(), conflictGroups, conflictFiles, classCounts, uniqueCounts, conflicts,
        distanceThreshold, near.pairs(), near.crossLabelPairs(), near.examples(), false, blockers);
  }

  private static NearCounts findNearDuplicates(List<ImageRecord> images, int distanceThreshold) {
    long pairs = 0;
    long crossLabelPairs = 0;
    var examples = new ArrayList<NearExample>();
    for (int i = 0; i < images.size(); i++) {
      var left = images.get(i);
      for (int j = i + 1; j < images.size(); j++) {
        var right = images.get(j);
        int distance = Long.bitCount(left.hash() ^ right.hash());
        if (distance > distanceThreshold) {
          continue;
        }
        pairs++;
        boolean crossLabel = !left.label().equals(right.label());
        if (crossLabel) {
          crossLabelPairs++;
        }
        if (examples.size() < 100) {
          examples.add(new NearExample(distance, left.path(), left.label(), right.path(), right.label(), crossLabel));
        }
      }
    }
    return new NearCounts(pairs, crossLabelPairs, examples);
  }

  private record ImageRecord(String path, String label, long hash) {}
  record Failure(String path, String error) {}
  record Conflict(String sha256, List<String> labels, List<String> paths) {}
  record NearExample(int distance, String left, String leftLabel, String right, String rightLabel, boolean crossLabel) {}
  private record NearCounts(long pairs, long crossLabelPairs, List<NearExample> examples) {}

  record Report(String root, int files, int decodableFiles, List<Failure> decodeFailures,
      int uniqueExactHashes, int duplicateGroups, int duplicateExtraFiles, int crossLabelExactConflictGroups,
      int crossLabelExactConflictFiles, Map<String, Integer> classCountsRaw, Map<String, Integer> classCountsUniqueNonConflicting,
      List<Conflict> exactConflictExamples, int nearDuplicateDistance, long nearDuplicatePairs,
      long nearDuplicateCrossLabelPairs, List<NearExample> nearDuplicateExamples, boolean patientLevelSplitPossible,
      List<String> releaseBlockers) {}
}
