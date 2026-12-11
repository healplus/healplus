package br.org.redisus.heal.offline;

import br.org.redisus.heal.wound.ClinicalWoundAnalyzer;
import br.org.redisus.heal.wound.ManualRoi;
import br.org.redisus.heal.wound.OpenCv;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

final class PreprocessingExperiment {
  private static final String NA = "not_available";
  private static final List<PreprocessingFilters> GRID = List.of(PreprocessingFilters.ORIGINAL,
      PreprocessingFilters.MEDIAN, PreprocessingFilters.GAUSSIAN, PreprocessingFilters.EQUALIZED_COLOR,
      PreprocessingFilters.MEDIAN_EQUALIZED, PreprocessingFilters.GAUSSIAN_EQUALIZED, PreprocessingFilters.CLAHE_COLOR);
  private static final int COLUMNS = 3;
  private static final int TILE_WIDTH = 320;
  private static final int TILE_HEIGHT = 260;
  private static final int LABEL_HEIGHT = 36;
  private static final String CSV_HEADER = "image_name,preprocessing_method,image_resolution,model_used,"
      + "confidence_score,detected_area,roi_count,predicted_class,processing_time_ms,notes\r\n";

  private PreprocessingExperiment() {}

  static int run(Path input, Path output, boolean skipAnalysis, int maxImages) throws IOException {
    Path sourceRoot = input.toAbsolutePath().normalize();
    Path destination = output.toAbsolutePath().normalize();
    if (sourceRoot.equals(destination)) {
      throw new ToolException("Escolha uma saída diferente da pasta de entrada.");
    }
    boolean nestedOutput = destination.startsWith(sourceRoot);
    var images = DatasetImages.list(input, true).stream()
        .filter(path -> !nestedOutput || !path.toAbsolutePath().normalize().startsWith(destination)).limit(maxImages).toList();
    ensureUniqueNames(images);
    OpenCv.load();
    var analyzer = skipAnalysis ? null : new ClinicalWoundAnalyzer();
    var report = new StringBuilder(CSV_HEADER);
    for (var method : PreprocessingFilters.values()) {
      Files.createDirectories(output.resolve(method.key()));
    }
    Files.createDirectories(output.resolve("reports/comparison_grids"));
    for (Path image : images) {
      process(image, output, analyzer, report);
    }
    Reports.writeText(output.resolve("reports/preprocessing_results.csv"), report);
    return images.size();
  }

  private static void ensureUniqueNames(List<Path> images) {
    var names = new HashSet<String>();
    for (Path image : images) {
      if (!names.add(stem(image).toLowerCase(Locale.ROOT))) {
        throw new ToolException("Há nomes de imagem que produziriam o mesmo arquivo de saída.");
      }
    }
  }

  private static void process(Path path, Path output, ClinicalWoundAnalyzer analyzer, StringBuilder report)
      throws IOException {
    Mat source = DatasetImages.readOpenCvColor(path);
    var variant = new Mat();
    var grid = new Mat(TILE_HEIGHT * ((GRID.size() + COLUMNS - 1) / COLUMNS),
        TILE_WIDTH * COLUMNS, CvType.CV_8UC3, Scalar.all(255));
    try {
      for (var method : PreprocessingFilters.values()) {
        long start = System.nanoTime();
        method.apply(source, variant);
        long filteringTime = System.nanoTime() - start;
        String suffix = variant.channels() == 1 ? ".png" : "." + DatasetImages.extension(path);
        String outputName = stem(path) + "_" + method.key() + suffix;
        writeImage(output.resolve(method.key()).resolve(outputName), variant, suffix);
        int tile = GRID.indexOf(method);
        if (tile >= 0) {
          addToGrid(grid, variant, method.key(), tile);
        }
        var result = measure(analyzer, variant, filteringTime);
        report.append(Reports.csvRow(List.of(path.getFileName().toString(), method.key(),
            variant.cols() + "x" + variant.rows(), result.model(), NA, result.area(), result.rois(),
            result.primary(), result.processingTime(), result.notes())));
      }
      writeImage(output.resolve("reports/comparison_grids").resolve(stem(path) + "_comparison_grid.png"), grid, ".png");
    } finally {
      grid.release();
      variant.release();
      source.release();
    }
  }

  private static Metrics measure(ClinicalWoundAnalyzer analyzer, Mat variant, long filteringTime) {
    if (analyzer == null) {
      return new Metrics(NA, NA, NA, NA, millis(filteringTime), "ai_not_run");
    }
    var color = new Mat();
    long start = System.nanoTime();
    try {
      Mat input = asColor(variant, color);
      var report = analyzer.analyzeDetailed(input, ManualRoi.NONE);
      String notes = report.valid() ? "valid_wound" : "invalid_or_rejected: " + report.rejection();
      int rois = report.rois().size();
      String roiCount = rois > 0 ? Integer.toString(rois) : report.roi() != null ? "1" : NA;
      String tissue = report.primaryTissue() == null ? NA : report.primaryTissue().key();
      return new Metrics(ClinicalWoundAnalyzer.VERSION, Long.toString(report.woundAreaPixels()), roiCount, tissue,
          millis(System.nanoTime() - start), notes);
    } catch (org.opencv.core.CvException | IllegalArgumentException failure) {
      return new Metrics(ClinicalWoundAnalyzer.VERSION, NA, NA, NA, millis(filteringTime), "analysis_error");
    } finally {
      color.release();
    }
  }

  private static Mat asColor(Mat variant, Mat color) {
    if (variant.channels() == 3) {
      return variant;
    }
    Imgproc.cvtColor(variant, color, Imgproc.COLOR_GRAY2BGR);
    return color;
  }

  private static void addToGrid(Mat grid, Mat variant, String title, int index) {
    int y = (index / COLUMNS) * TILE_HEIGHT;
    int x = (index % COLUMNS) * TILE_WIDTH;
    var tile = grid.submat(y + LABEL_HEIGHT, y + TILE_HEIGHT, x, x + TILE_WIDTH);
    var color = new Mat();
    try {
      Imgproc.resize(asColor(variant, color), tile, new Size(TILE_WIDTH, TILE_HEIGHT - LABEL_HEIGHT),
          0, 0, Imgproc.INTER_AREA);
      Imgproc.putText(grid, title, new Point(x + 10, y + 24), Imgproc.FONT_HERSHEY_SIMPLEX,
          0.65, Scalar.all(40), 2, Imgproc.LINE_AA, false);
    } finally {
      color.release();
      tile.release();
    }
  }

  private static void writeImage(Path path, Mat image, String suffix) throws IOException {
    var encoded = new MatOfByte();
    try {
      if (!Imgcodecs.imencode(suffix, image, encoded)) {
        throw new IOException("image_encoding_failed");
      }
      Reports.writeBytes(path, encoded.toArray());
    } catch (org.opencv.core.CvException failure) {
      throw new IOException("image_encoding_failed");
    } finally {
      encoded.release();
    }
  }

  private static String millis(long nanos) {
    return String.format(Locale.ROOT, "%.2f", nanos / 1_000_000.0);
  }

  private static String stem(Path path) {
    String name = path.getFileName().toString();
    return name.substring(0, name.lastIndexOf('.')).replaceAll("[^\\p{L}\\p{N}_-]", "_");
  }

  private record Metrics(String model, String area, String rois, String primary, String processingTime, String notes) {}
}
