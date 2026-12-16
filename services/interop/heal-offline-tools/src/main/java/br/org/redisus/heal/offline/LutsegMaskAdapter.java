package br.org.redisus.heal.offline;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;

/** Experimental LUTSeg label harmonization. This does not validate the tissue taxonomy. */
final class LutsegMaskAdapter {
  static final String ACCEPT_RESEARCH_ONLY = "accept-research-only";
  private static final int IGNORE = 255;
  private static final int[] TARGET_IDS = {0, IGNORE, 2, 1, 3, IGNORE};

  private LutsegMaskAdapter() {}

  static Map<String, Object> convert(Path input, Path output) throws IOException {
    Path target = output.toAbsolutePath().normalize();
    if (!DatasetImages.extension(input).equals("png") || !DatasetImages.extension(target).equals("png")) {
      throw new ToolException("Informe caminhos PNG para a máscara LUTSeg e a saída.");
    }
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
      throw new ToolException("A máscara de saída já existe; use um novo caminho.");
    }

    BufferedImage source = readMask(input);
    int width = source.getWidth();
    int height = source.getHeight();
    var values = source.getRaster();
    var adapted = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    var remapped = adapted.getRaster();
    int[] sourceCounts = new int[TARGET_IDS.length];
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int value = values.getSample(x, y, 0);
        if (value < 0 || value >= TARGET_IDS.length) {
          throw new ToolException("ID tecidual LUTSeg fora da faixa 0–5; não use máscara binária ou colorida.");
        }
        sourceCounts[value]++;
        remapped.setSample(x, y, 0, TARGET_IDS[value]);
      }
    }

    Path temporary = Files.createTempFile(target.getParent(), ".lutseg-", ".png");
    try {
      if (!ImageIO.write(adapted, "png", temporary.toFile())) {
        throw new IOException("png_writer_unavailable");
      }
      // No REPLACE_EXISTING: protects originals and outputs written by another run.
      Files.move(temporary, target);
    } finally {
      Files.deleteIfExists(temporary);
    }

    var summary = new LinkedHashMap<String, Object>();
    summary.put("mapping", "lutseg-to-heal-tissue-v0");
    summary.put("research_only", true);
    summary.put("width", width);
    summary.put("height", height);
    summary.put("source_pixel_counts_by_id", sourceCounts);
    summary.put("ignored_pixels", sourceCounts[1] + sourceCounts[5]);
    return summary;
  }

  private static BufferedImage readMask(Path path) throws IOException {
    try (var input = new FileImageInputStream(path.toFile())) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) {
        throw invalidMask();
      }
      var reader = readers.next();
      try {
        if (!reader.getFormatName().equalsIgnoreCase("png")) {
          throw invalidMask();
        }
        reader.setInput(input, true, true);
        DatasetImages.validateSize(reader.getWidth(0), reader.getHeight(0));
        var intrinsicType = reader.getRawImageType(0);
        if (intrinsicType == null || intrinsicType.getSampleModel().getNumBands() != 1
            || intrinsicType.getColorModel().hasAlpha()) {
          throw invalidMask();
        }
        var colorModel = intrinsicType.getColorModel();
        int bits = intrinsicType.getSampleModel().getSampleSize(0);
        boolean paletteIndices = colorModel instanceof java.awt.image.IndexColorModel && (bits == 4 || bits == 8);
        boolean grayIndices = colorModel.getNumColorComponents() == 1 && bits == 8;
        if (!paletteIndices && !grayIndices) {
          throw invalidMask();
        }
        // Raster sample indices, never visual RGB colors or nearest-color matching.
        return reader.read(0);
      } finally {
        reader.dispose();
      }
    }
  }

  private static ToolException invalidMask() {
    return new ToolException("Use o PNG monocanal/indexado de Masks/ da LUTSeg, sem RGB, transparência ou máscara binária.");
  }
}
