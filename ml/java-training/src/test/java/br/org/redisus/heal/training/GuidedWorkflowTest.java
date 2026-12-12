package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuidedWorkflowTest {
  @TempDir Path temp;

  @Test
  void polygonIncludesEdgesAndUndoRestoresBinaryMask() {
    var mask = new GuidedMask(10, 10);
    var square = List.of(new Point(2, 2), new Point(6, 2), new Point(6, 6), new Point(2, 6));
    assertFalse(mask.trace(square.subList(0, 2), false));
    assertTrue(mask.trace(square, false));
    int covered = 0;
    for (byte[] row : mask.pixels()) for (byte pixel : row) covered += pixel;
    assertEquals(25, covered);
    assertEquals(255, mask.display().getRaster().getSample(6, 6, 0));
    assertTrue(mask.trace(square, true));
    assertEquals(0, mask.pixels()[4][4]);
    mask.undo();
    assertEquals(1, mask.pixels()[4][4]);
    mask.clear();
    assertEquals(0, mask.pixels()[4][4]);
    mask.undo();
    mask.undo();
    assertEquals(0, mask.pixels()[4][4]);
  }

  @Test
  void failedPublicationKeepsPriorArtifactAndCleansTemporaryFiles() throws Exception {
    Path report = Files.writeString(temp.resolve("report.json"), "prior");
    assertThrows(
        java.io.IOException.class,
        () ->
            GuidedFiles.write(
                report,
                true,
                path -> {
                  Files.writeString(path, "incomplete");
                  throw new java.io.IOException();
                }));
    assertThrows(java.io.IOException.class, () -> GuidedFiles.json(report, List.of(), false));
    assertEquals("prior", Files.readString(report));
    try (var files = Files.list(temp)) {
      assertEquals(List.of(report), files.toList());
    }
    assertThrows(TrainingFailure.class, () -> GuidedFiles.groupLabel("../dataset"));
    assertThrows(TrainingFailure.class, () -> GuidedFiles.groupLabel("=123"));
  }

  @Test
  void authorizationAndOptionsAreCheckedBeforeIo() {
    Path root = temp.resolve("workspace");
    for (String mode :
        List.of(
            "annotate-guided",
            "continue-guided",
            "train-guided",
            "merge-guided-workspaces",
            "validate-guided")) {
      assertNotEquals(0, TrainingCli.run(new String[] {mode, "--workspace", root.toString()}));
    }
    assertNotEquals(0, run("annotate-guided", "--device", "cuda"));
    assertNotEquals(0, run("annotate-guided", "--target-human", "0"));
    assertNotEquals(0, run("train-guided", "--annotation-only"));
    assertFalse(Files.exists(root));
  }

  private int run(String mode, String... options) {
    var args =
        new ArrayList<>(
            List.of(
                mode,
                "--workspace",
                temp.resolve("workspace").toString(),
                "--confirm-authorized-data",
                "--image-size",
                "32",
                "--base-channels",
                "4",
                "--batch-size",
                "2"));
    args.addAll(List.of(options));
    return TrainingCli.run(args.toArray(String[]::new));
  }

  @Test
  void approvedWorkspaceRunsHeadlesslyAcrossCommands() throws Exception {
    Path root = temp.resolve("workspace"),
        images = Files.createDirectory(temp.resolve("sensitive-folder"));
    for (int i = 0; i < 4; i++) {
      var image = new BufferedImage(40, 32, BufferedImage.TYPE_INT_RGB);
      for (int y = 0; y < 32; y++)
        for (int x = 0; x < 40; x++) image.setRGB(x, y, (x * 5 << 16) | (y * 6 << 8) | i);
      ImageIO.write(image, "png", images.resolve("source-" + i + ".png").toFile());
    }
    var original = Files.readAllBytes(images.resolve("source-0.png"));
    var workspace = GuidedWorkspace.create(images, root);
    var mask = new byte[32][40];
    for (int y = 8; y < 24; y++) java.util.Arrays.fill(mask[y], 10, 30, (byte) 1);
    for (var item : workspace.items().subList(0, 2)) workspace.approve(item, mask);
    assertEquals(
        0,
        run(
            "annotate-guided",
            "--images",
            images.toString(),
            "--target-human",
            "2",
            "--annotation-only"));
    assertFalse(Files.exists(root.resolve("checkpoints")));
    assertNotEquals(0, run("continue-guided", "--review-count", "0"));
    assertEquals(
        0,
        run(
            "annotate-guided",
            "--target-human",
            "2",
            "--teacher-epochs",
            "1",
            "--student-epochs",
            "1",
            "--pseudo-review-count",
            "0",
            "--skip-pseudo-review"));
    assertNotNull(ImageIO.read(root.resolve("augmentation_preview_20.png").toFile()));
    Path teacher = root.resolve("checkpoints/teacher_last.pt");
    var bytes = Files.readAllBytes(teacher);
    assertEquals(0, run("continue-guided", "--review-count", "0", "--student-epochs", "1"));
    assertTrue(Files.isRegularFile(root.resolve("checkpoints/student_last.pt")));
    assertEquals(
        0, run("train-guided", "--initial-checkpoint", teacher.toString(), "--epochs", "1"));
    assertTrue(Files.isRegularFile(root.resolve("checkpoints/combined_supervised_last.pt")));
    String report = Files.readString(root.resolve("semi_supervised_pipeline_report.json"));
    assertFalse(report.contains("sensitive-folder"));
    assertFalse(report.contains(temp.getFileName().toString()));
    var json = TrainingCli.JSON.readTree(report);
    assertEquals(2, json.path("approved_human_masks").asInt());
    assertFalse(json.path("governance").path("clinical_use_allowed").asBoolean(true));
    assertArrayEquals(bytes, Files.readAllBytes(teacher));
    assertArrayEquals(original, Files.readAllBytes(images.resolve("source-0.png")));
  }
}
