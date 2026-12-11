package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SegmentationMetricsTest {
  @Test
  void matchesTheSyntheticBinaryMetricsContract() {
    boolean[] truth = {true, true, false, false};
    boolean[] prediction = {true, true, true, false};
    int[] labels = {1, 1, 0, 0};
    float[] scores = {0.95f, 0.88f, 0.55f, 0.05f};

    assertEquals(5.0 / 6.0, SegmentationMetrics.binaryDiceScore(prediction, truth, 1), 1e-12);
    assertEquals(3.0 / 4.0, SegmentationMetrics.binaryIouScore(prediction, truth, 1), 1e-12);
    assertTrue(SegmentationMetrics.binaryAveragePrecision(labels, scores) > 0.99);
    assertTrue(SegmentationMetrics.binaryEce(labels, scores, 0.5, 15, 200_000) < 0.2);
  }

  @Test
  void computesMulticlassRowsAndWeightedDiceWithZeroSupportProtection() {
    int[] predictions = {0, 1, 2, 2, 2, 1};
    int[] targets = {0, 1, 1, 2, 2, 1};
    long[][] confusion = SegmentationMetrics.multiclassConfusionMatrix(predictions, targets, 3);

    assertArrayEquals(new long[] {1, 0, 0}, confusion[0]);
    assertArrayEquals(new long[] {0, 2, 1}, confusion[1]);
    assertArrayEquals(new long[] {0, 0, 2}, confusion[2]);
    assertArrayEquals(new double[] {1, 2.0 / 3.0, 1}, SegmentationMetrics.perClassRecall(confusion), 1e-12);
    assertArrayEquals(new double[] {1, 1, 2.0 / 3.0}, SegmentationMetrics.perClassPrecision(confusion), 1e-12);
    assertArrayEquals(new double[] {1, 2.0 / 3.0, 2.0 / 3.0}, SegmentationMetrics.perClassIou(confusion), 1e-12);
    assertArrayEquals(new double[] {1, 0.8, 0.8}, SegmentationMetrics.perClassDice(confusion), 1e-12);
    assertEquals((1 + 3 * 0.8 + 2 * 0.8) / 6, SegmentationMetrics.weightedDice(confusion), 1e-12);

    long[][] empty = new long[3][3];
    assertEquals(0, SegmentationMetrics.weightedDice(empty));
    assertArrayEquals(new double[] {0, 0, 0}, SegmentationMetrics.perClassSpecificity(empty), 1e-12);
  }

  @Test
  void ignoresInvalidTargetsAndKeepsCalibrationDeterministic() {
    long[][] confusion = SegmentationMetrics.multiclassConfusionMatrix(new int[] {0, 1, 2},
        new int[] {-1, 1, 4}, 3);
    assertEquals(0, confusion[0][0]);
    assertEquals(1, confusion[1][1]);
    assertEquals(0, confusion[2][2]);
    int[] labels = new int[250_001];
    float[] scores = new float[250_001];
    for (int index = 0; index < labels.length; index++) {
      labels[index] = index % 2;
      scores[index] = labels[index] == 1 ? 1f : 0f;
    }
    assertEquals(0, SegmentationMetrics.binaryEce(labels, scores, 0.5, 15, 200_000), 1e-12);
  }
}
