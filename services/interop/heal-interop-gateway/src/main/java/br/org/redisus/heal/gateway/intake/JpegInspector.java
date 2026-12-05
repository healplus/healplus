package br.org.redisus.heal.gateway.intake;

import br.org.redisus.heal.gateway.fhir.FhirProblem;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;

/** Reads JPEG dimensions from the frame header without decoding pixels into memory. */
final class JpegInspector {

  record Dimensions(int width, int height) {}

  private JpegInspector() {}

  static Dimensions inspect(byte[] content, int maxBytes, long maxPixels) {
    if (content.length > maxBytes) {
      throw new FhirProblem(413, IssueType.TOOLONG, "image_too_large", "Imagem acima do limite de tamanho aceito.");
    }
    if (content.length < 4 || (content[0] & 0xff) != 0xFF || (content[1] & 0xff) != 0xD8 || (content[2] & 0xff) != 0xFF) {
      throw new FhirProblem(415, IssueType.NOTSUPPORTED, "media_not_jpeg", "O conteúdo enviado não é um JPEG válido.");
    }
    Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("jpeg");
    if (!readers.hasNext()) {
      throw new IllegalStateException("No JPEG reader available");
    }
    ImageReader reader = readers.next();
    try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
      reader.setInput(in, true, true);
      int width = reader.getWidth(0);
      int height = reader.getHeight(0);
      if (width <= 0 || height <= 0 || (long) width * height > maxPixels) {
        throw FhirProblem.unprocessable("image_dimensions", "Dimensões da imagem fora do limite aceito.");
      }
      return new Dimensions(width, height);
    } catch (IOException | RuntimeException e) {
      if (e instanceof FhirProblem problem) {
        throw problem;
      }
      throw new FhirProblem(415, IssueType.NOTSUPPORTED, "media_not_jpeg", "O conteúdo enviado não é um JPEG válido.");
    } finally {
      reader.dispose();
    }
  }
}
