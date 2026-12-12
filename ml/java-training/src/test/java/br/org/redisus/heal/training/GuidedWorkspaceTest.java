package br.org.redisus.heal.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuidedWorkspaceTest {
  @TempDir Path temporary;

  @Test
  void createsPathFreeWorkspaceDeduplicatesAndResumesPythonCompatibleApproval() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    Path original = images.resolve("wound-original.png");
    writeImage(original, 19, 13, 0x4499dd);
    Files.copy(original, images.resolve("same-content.png"));
    Path workspacePath = temporary.resolve("workspace");

    GuidedWorkspace workspace = GuidedWorkspace.create(images, workspacePath);
    assertEquals(1, workspace.items().size());
    var item = workspace.items().getFirst();
    byte[][] binary = new byte[13][19];
    for (int y = 2; y < 11; y++) for (int x = 3; x < 12; x++) binary[y][x] = 1;
    byte[] sourceBefore = Files.readAllBytes(original);
    workspace.saveHuman(item, binary, true, "human_manual");

    GuidedWorkspace resumed = GuidedWorkspace.create(images, workspacePath);
    assertEquals(1, resumed.approvedCount());
    assertEquals("approved", resumed.items().getFirst().status());
    assertEquals("human_manual", resumed.record(item.id()).get("provenance"));
    String manifest = Files.readString(workspacePath.resolve("annotation_progress.json"));
    assertTrue(manifest.contains("human_masks/" + item.id() + ".png"));
    assertFalse(manifest.contains(images.toAbsolutePath().toString()));
    assertFalse(manifest.contains("wound-original.png"));
    assertTrue(java.util.Arrays.equals(sourceBefore, Files.readAllBytes(original)));
  }

  @Test
  void rejectsUnsafeManifestPathsAndMaskDimensions() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    writeImage(images.resolve("image.png"), 12, 9, 0xaabbcc);
    Path workspacePath = temporary.resolve("workspace");
    GuidedWorkspace workspace = GuidedWorkspace.create(images, workspacePath);
    String manifestPath = workspacePath.resolve("annotation_progress.json").toString();
    Files.writeString(
        Path.of(manifestPath),
        "{\"records\":[{\"sample_id\":\"sample-0000000000000000\",\"normalized_image\":\"../outside.png\"}]}");
    assertThrows(IOException.class, () -> GuidedWorkspace.open(workspacePath));
  }

  @Test
  void legacyUnlabeledWorkspaceWithoutRecordsOpensAndSubsetResumePreservesApprovedData()
      throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    writeImage(images.resolve("a.png"), 15, 10, 0x223344);
    writeImage(images.resolve("b.png"), 15, 10, 0x556677);
    Path workspacePath = temporary.resolve("workspace");
    GuidedWorkspace workspace = GuidedWorkspace.create(images, workspacePath);
    var approved = workspace.items().getFirst();
    byte[][] mask = new byte[10][15];
    for (int y = 1; y < 9; y++) for (int x = 2; x < 13; x++) mask[y][x] = 1;
    workspace.approve(approved, mask);
    Path subset = Files.createDirectory(temporary.resolve("subset"));
    Files.copy(images.resolve("b.png"), subset.resolve("b.png"));
    GuidedWorkspace.create(subset, workspacePath);
    GuidedWorkspace reopened = GuidedWorkspace.open(workspacePath);
    assertEquals(1, reopened.approvedCount());
    assertTrue(reopened.record(approved.id()).containsKey("human_mask"));

    Files.writeString(workspacePath.resolve("annotation_progress.json"), "{\"records\":[]}");
    GuidedWorkspace legacy = GuidedWorkspace.open(workspacePath);
    assertEquals(2, legacy.items().size());
    assertTrue(legacy.items().stream().allMatch(item -> "unlabeled".equals(item.status())));
    legacy.approve(legacy.items().getFirst(), mask);
    legacy.updatePseudo(
        legacy.items().getLast(),
        mask,
        "pseudo_pending_review",
        Map.of("pseudo_training_eligible", false));
    GuidedWorkspace saved = GuidedWorkspace.open(workspacePath);
    assertEquals(1, saved.approvedCount());
    assertEquals(0, GuidedTraining.eligibleCount(saved));
  }

  @Test
  void refusesMissingEmptyAndNonBinaryApprovedMasks() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    writeImage(images.resolve("a.png"), 18, 14, 0x456789);
    Path workspacePath = temporary.resolve("workspace");
    GuidedWorkspace workspace = GuidedWorkspace.create(images, workspacePath);
    var item = workspace.items().getFirst();
    byte[][] mask = new byte[14][18];
    for (int y = 2; y < 12; y++) for (int x = 2; x < 16; x++) mask[y][x] = 1;
    workspace.approve(item, mask);
    Files.delete(item.humanMask());
    assertThrows(IOException.class, () -> GuidedWorkspace.open(workspacePath));
    workspace.approve(item, mask);
    BufferedImage empty = new BufferedImage(18, 14, BufferedImage.TYPE_BYTE_GRAY);
    ImageIO.write(empty, "PNG", item.humanMask().toFile());
    assertThrows(IOException.class, () -> GuidedWorkspace.open(workspacePath));
    BufferedImage illegal = new BufferedImage(18, 14, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 2; y < 12; y++)
      for (int x = 2; x < 16; x++) illegal.getRaster().setSample(x, y, 0, 128);
    ImageIO.write(illegal, "PNG", item.humanMask().toFile());
    assertThrows(IOException.class, () -> GuidedWorkspace.open(workspacePath));
  }

  @Test
  void validationCloneContainsOnlyApprovedImagesAndNoPseudoMasks() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    writeImage(images.resolve("a.png"), 20, 16, 0x224466);
    writeImage(images.resolve("b.png"), 20, 16, 0x6688aa);
    GuidedWorkspace workspace = GuidedWorkspace.create(images, temporary.resolve("workspace"));
    var item = workspace.items().getFirst();
    byte[][] mask = new byte[16][20];
    for (int y = 2; y < 14; y++) for (int x = 2; x < 17; x++) mask[y][x] = 1;
    workspace.approve(item, mask);
    GuidedWorkspace validation = workspace.cloneForValidation(temporary.resolve("validation"));
    assertEquals(1, validation.items().size());
    assertEquals("approved", validation.items().getFirst().status());
    assertTrue(Files.isRegularFile(validation.items().getFirst().humanMask()));
    assertFalse(Files.exists(validation.items().getFirst().pseudoMask()));
  }

  @Test
  void pseudoLifecycleKeepsPythonStatusesAndRequiresHumanApproval() throws Exception {
    Path images = Files.createDirectory(temporary.resolve("images"));
    writeImage(images.resolve("a.png"), 18, 14, 0x236589);
    GuidedWorkspace workspace = GuidedWorkspace.create(images, temporary.resolve("workspace"));
    var item = workspace.items().getFirst();
    byte[][] labels = new byte[14][18];
    for (int y = 2; y < 12; y++) for (int x = 3; x < 15; x++) labels[y][x] = 1;
    workspace.updatePseudo(
        item,
        labels,
        "pseudo_pending_review",
        Map.of(
            "pseudo_confidence",
            0.82,
            "confident_pixel_ratio",
            0.73,
            "foreground_ratio",
            0.41,
            "teacher_version",
            "synthetic-test",
            "pseudo_training_eligible",
            true,
            "suggestion_type",
            "confidence_filtered_pseudo_label"));
    assertEquals("pseudo_pending_review", workspace.items().getFirst().status());
    workspace.rejectPseudo(workspace.items().getFirst());
    assertEquals("pseudo_rejected", workspace.items().getFirst().status());
    assertEquals(false, workspace.record(item.id()).get("pseudo_training_eligible"));
    assertFalse(Files.exists(item.pseudoMask()));
    assertThrows(IOException.class, () -> workspace.approvePseudo(item));
    labels[0][0] = (byte) 255;
    workspace.updatePseudo(
        item, labels, "pseudo_pending_review", Map.of("pseudo_training_eligible", false));
    assertEquals(0, GuidedTraining.eligibleCount(workspace));
    workspace.approvePseudo(workspace.items().getFirst());
    assertEquals(0, ImageIO.read(item.humanMask().toFile()).getRaster().getSample(0, 0, 0));
    assertEquals("approved", workspace.items().getFirst().status());
    assertEquals("human_reviewed_pseudo", workspace.record(item.id()).get("provenance"));
  }

  @Test
  void combinedWorkspaceRequiresExplicitAuthorizationAndDeduplicatesAcrossGroups()
      throws Exception {
    Path first = Files.createDirectory(temporary.resolve("first"));
    Path second = Files.createDirectory(temporary.resolve("second"));
    writeImage(first.resolve("a.png"), 14, 11, 0x123456);
    Files.copy(first.resolve("a.png"), second.resolve("duplicate.png"));
    Path reviewedImages = Files.createDirectory(temporary.resolve("reviewed-images"));
    Files.copy(first.resolve("a.png"), reviewedImages.resolve("reviewed.png"));
    GuidedWorkspace reviewed =
        GuidedWorkspace.create(reviewedImages, temporary.resolve("reviewed"));
    byte[][] mask = new byte[11][14];
    for (int y = 1; y < 10; y++) for (int x = 1; x < 13; x++) mask[y][x] = 1;
    reviewed.approve(reviewed.items().getFirst(), mask);

    Path output = temporary.resolve("combined");
    assertEquals(
        2,
        GuidedMerge.run(
            new String[] {
              "merge-guided-workspaces",
              "--image-group",
              "clinic-a=" + first,
              "--image-group",
              "clinic-b=" + second,
              "--reviewed-workspace",
              temporary.resolve("reviewed").toString(),
              "--output",
              output.toString()
            }));
    assertFalse(Files.exists(output.resolve("annotation_progress.json")));
    assertEquals(
        0,
        GuidedMerge.run(
            new String[] {
              "merge-guided-workspaces",
              "--image-group",
              "clinic-a=" + first,
              "--image-group",
              "clinic-b=" + second,
              "--reviewed-workspace",
              temporary.resolve("reviewed").toString(),
              "--output",
              output.toString(),
              "--confirm-authorized-data"
            }));
    GuidedWorkspace merged = GuidedWorkspace.open(output);
    assertEquals(1, merged.items().size());
    assertEquals(java.util.List.of("clinic-a", "clinic-b"), merged.items().getFirst().groups());
    assertEquals(1, merged.approvedCount());
    assertTrue(Files.isRegularFile(merged.items().getFirst().humanMask()));
    assertFalse(
        Files.readString(output.resolve("annotation_progress.json")).contains(first.toString()));
  }

  @Test
  void mergeHelpWorksWithoutConsentAndOutputCannotOverlapAnInput() throws Exception {
    assertEquals(0, GuidedMerge.run(new String[] {"merge-guided-workspaces", "--help"}));
    Path images = Files.createDirectory(temporary.resolve("images"));
    writeImage(images.resolve("a.png"), 8, 7, 0x102030);
    Path reviewedImages = Files.createDirectory(temporary.resolve("reviewed-images"));
    writeImage(reviewedImages.resolve("r.png"), 8, 7, 0x405060);
    Path reviewed = temporary.resolve("reviewed");
    GuidedWorkspace.create(reviewedImages, reviewed);
    assertEquals(
        1,
        GuidedMerge.run(
            new String[] {
              "merge-guided-workspaces",
              "--image-group",
              "source=" + images,
              "--reviewed-workspace",
              reviewed.toString(),
              "--output",
              images.resolve("combined").toString(),
              "--confirm-authorized-data"
            }));
    assertFalse(Files.exists(images.resolve("combined")));
  }

  private static void writeImage(Path path, int width, int height, int color) throws IOException {
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < height; y++)
      for (int x = 0; x < width; x++) image.setRGB(x, y, color ^ (x * 997 + y * 31));
    ImageIO.write(image, "PNG", path.toFile());
  }
}
