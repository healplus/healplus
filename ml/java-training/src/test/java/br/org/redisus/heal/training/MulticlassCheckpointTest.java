package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MulticlassCheckpointTest {
  @TempDir Path temporary;

  @Test
  void malformedOptimizerStepIsRejectedAsInvalidCheckpoint() throws Exception {
    var tensor = new TorchPickle.Tensor(new long[] {1}, new float[] {0});
    Path checkpoint = temporary.resolve("invalid.pt");
    TorchCheckpointFile.write(
        checkpoint,
        Map.of(
            "model_architecture",
            "compact_groupnorm_unet",
            "classes",
            4,
            "model_state_dict",
            Map.of("parameter", tensor),
            "optimizer_state_dict",
            Map.of(
                "param_groups",
                    List.of(Map.of("params", List.of(0), "weight_decay", 1e-4, "eps", 1e-8)),
                "state",
                    Map.of(
                        0,
                        Map.of("step", "not-a-tensor", "exp_avg", tensor, "exp_avg_sq", tensor)))));
    assertThrows(IOException.class, () -> MulticlassCheckpoint.Resume.read(checkpoint, 4));
  }
}
