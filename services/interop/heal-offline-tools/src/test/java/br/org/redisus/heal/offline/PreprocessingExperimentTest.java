package br.org.redisus.heal.offline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreprocessingExperimentTest {
  @TempDir Path temporary;

  @Test
  void writesTenVariantsAComparisonGridAndRowsInTheLegacyOrder() throws Exception {
    Path input = Files.createDirectory(temporary.resolve("input"));
    Path output = input.resolve("results");
    writeFixture(input.resolve("sample.png"));
    for (int i = 0; i < 2; i++) {
      assertEquals(1, PreprocessingExperiment.run(input, output, true, 1));
    }
    var names = List.of("original", "median", "gaussian", "equalized_gray", "equalized_color", "clahe_color",
        "median_equalized", "gaussian_equalized", "median_clahe", "gaussian_clahe");
    var csv = Files.readAllLines(output.resolve("reports/preprocessing_results.csv"));
    assertEquals(names.size() + 1, csv.size());
    for (int i = 0; i < names.size(); i++) {
      String name = names.get(i);
      var image = ImageIO.read(output.resolve(name).resolve("sample_" + name + ".png").toFile());
      assertEquals(90, image.getWidth());
      assertEquals(80, image.getHeight());
      assertEquals(name.equals("equalized_gray") ? 1 : 3, image.getRaster().getNumBands());
      assertTrue(csv.get(i + 1).startsWith("sample.png," + name + ",90x80,not_available,"));
      assertTrue(csv.get(i + 1).endsWith(",ai_not_run"));
    }
    var grid = ImageIO.read(output.resolve("reports/comparison_grids/sample_comparison_grid.png").toFile());
    assertEquals(960, grid.getWidth());
    assertEquals(780, grid.getHeight());
  }

  @Test
  void usesTheCurrentJavaAnalyzerAndRejectsFileNameCollisions() throws Exception {
    Path input = Files.createDirectory(temporary.resolve("input"));
    Path output = temporary.resolve("output");
    writeFixture(input.resolve("sample-a.png"));
    assertEquals(1, PreprocessingExperiment.run(input, output, false, 1));
    var csv = Files.readAllLines(output.resolve("reports/preprocessing_results.csv"));
    for (String line : csv.subList(1, csv.size())) {
      assertTrue(line.contains(ClinicalWoundAnalyzer.VERSION));
    }
    var nested = Files.createDirectory(input.resolve("other"));
    Files.copy(input.resolve("sample-a.png"), nested.resolve("sample-a.png"));
    assertThrows(ToolException.class, () -> PreprocessingExperiment.run(input, output, true, 3));
  }

  private static void writeFixture(Path path) throws Exception {
    var canvas = new BufferedImage(90, 80, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < canvas.getHeight(); y++) {
      for (int x = 0; x < canvas.getWidth(); x++) {
        canvas.setRGB(x, y, (x * 54113 + y * 724021) & 0xffffff);
      }
    }
    ImageIO.write(canvas, "png", path.toFile());
  }
}
