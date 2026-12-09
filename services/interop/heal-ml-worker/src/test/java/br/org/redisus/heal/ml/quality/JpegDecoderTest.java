package br.org.redisus.heal.ml.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** Untrusted-input limits of the decoder, checked before pixels are allocated. */
class JpegDecoderTest {

  @Test
  void refusesNonJpegContentTypes() {
    assertReason(() -> JpegDecoder.decode(new byte[] {(byte) 0x89, 'P', 'N', 'G'}, "image/png"), "image_unsupported_type");
  }

  @Test
  void refusesBytesThatAreNotAJpeg() {
    assertReason(() -> JpegDecoder.decode("not an image".getBytes(), "image/jpeg"), "image_type_mismatch");
  }

  @Test
  void refusesHugeDimensionsFromTheHeaderAlone() {
    // SOF0 declaring 5000 × 5000 (25 MP) with no scan data: rejected before decoding.
    byte[] header = {
        (byte) 0xFF, (byte) 0xD8,
        (byte) 0xFF, (byte) 0xC0, 0x00, 0x11, 0x08, 0x13, (byte) 0x88, 0x13, (byte) 0x88, 0x03,
        0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
        (byte) 0xFF, (byte) 0xD9};
    assertReason(() -> JpegDecoder.decode(header, "image/jpeg"), "image_too_many_pixels");
  }

  @Test
  void refusesCmykLayouts() {
    byte[] header = {
        (byte) 0xFF, (byte) 0xD8,
        (byte) 0xFF, (byte) 0xC0, 0x00, 0x14, 0x08, 0x01, 0x00, 0x01, 0x00, 0x04,
        0x01, 0x11, 0x00, 0x02, 0x11, 0x00, 0x03, 0x11, 0x00, 0x04, 0x11, 0x00,
        (byte) 0xFF, (byte) 0xD9};
    assertReason(() -> JpegDecoder.decode(header, "image/jpeg"), "image_unsupported_color");
  }

  @Test
  void refusesMultiPictureFiles() {
    byte[] header = {
        (byte) 0xFF, (byte) 0xD8,
        (byte) 0xFF, (byte) 0xE2, 0x00, 0x08, 'M', 'P', 'F', 0x00, 0x00, 0x00,
        (byte) 0xFF, (byte) 0xD9};
    assertReason(() -> JpegDecoder.decode(header, "image/jpeg"), "image_type_mismatch");
  }

  @Test
  void appliesExifOrientationLikePillow() throws IOException {
    byte[] jpeg;
    try (InputStream in = getClass().getResourceAsStream("/quality-parity/exif_rotated.jpg")) {
      jpeg = in.readAllBytes();
    }
    JpegDecoder.DecodedImage image = JpegDecoder.decode(jpeg, "image/jpeg");
    try {
      // Stored 800 × 600 with orientation 6: displayed portrait.
      assertThat(image.width()).isEqualTo(600);
      assertThat(image.height()).isEqualTo(800);
    } finally {
      image.bgr().release();
    }
  }

  private static void assertReason(Runnable call, String reason) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(JpegDecoder.UnreadableImageException.class, e -> assertThat(e.reason()).isEqualTo(reason));
  }
}
