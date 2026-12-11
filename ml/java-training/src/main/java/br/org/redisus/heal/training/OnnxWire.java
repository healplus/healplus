package br.org.redisus.heal.training;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Writes the wire types used by the fixed ONNX graph schema. */
final class OnnxWire {
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();

  void integer(int field, long value) {
    tag(field, 0);
    varint(value);
  }

  void decimal(int field, float value) {
    tag(field, 5);
    int bits = Float.floatToRawIntBits(value);
    for (int i = 0; i < Integer.BYTES; i++) {
      out.write(bits >>> (8 * i));
    }
  }

  void text(int field, String value) {
    bytes(field, value.getBytes(StandardCharsets.UTF_8));
  }

  void message(int field, Consumer<OnnxWire> contents) {
    var inner = new OnnxWire();
    contents.accept(inner);
    bytes(field, inner.array());
  }

  void bytes(int field, byte[] bytes) {
    tag(field, 2);
    varint(bytes.length);
    out.writeBytes(bytes);
  }

  byte[] array() {
    return out.toByteArray();
  }

  private void tag(int field, int type) {
    varint((field << 3) | type);
  }

  private void varint(long value) {
    while ((value & ~0x7fL) != 0) {
      out.write((int) value & 0x7f | 0x80);
      value >>>= 7;
    }
    out.write((int) value);
  }
}
