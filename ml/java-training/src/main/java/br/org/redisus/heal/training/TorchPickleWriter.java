package br.org.redisus.heal.training;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class TorchPickleWriter {
  private final DataOutputStream out;
  private final StorageWriter storageWriter;
  private int storageIndex;

  TorchPickleWriter(OutputStream out, StorageWriter storageWriter) {
    this.out = new DataOutputStream(out);
    this.storageWriter = storageWriter;
  }

  void write(Map<String, Object> state) throws IOException {
    out.write(0x80);
    out.write(2);
    value(state);
    out.write('.');
  }

  void writeScriptModule(Map<String, Object> attributes) throws IOException {
    out.write(0x80);
    out.write(2);
    global("__torch__", "SmallUNet");
    out.write(')');
    out.write(0x81);
    value(attributes);
    out.write('b');
    out.write('.');
  }

  private void value(Object data) throws IOException {
    switch (data) {
      case null -> out.write('N');
      case Boolean flag -> out.write(flag ? 0x88 : 0x89);
      case Integer integer -> integer(integer);
      case Long integer -> {
        if (integer < Integer.MIN_VALUE || integer > Integer.MAX_VALUE) {
          out.write(0x8a);
          out.write(Long.BYTES);
          out.writeLong(Long.reverseBytes(integer));
        } else {
          integer(integer.intValue());
        }
      }
      case Number number -> {
        out.write('G');
        out.writeDouble(number.doubleValue());
      }
      case String text -> string(text);
      case Map<?, ?> map -> {
        out.write('}');
        if (!map.isEmpty()) {
          out.write('(');
          for (var entry : map.entrySet()) {
            value(entry.getKey());
            value(entry.getValue());
          }
          out.write('u');
        }
      }
      case List<?> list -> {
        out.write(']');
        if (!list.isEmpty()) {
          out.write('(');
          for (Object item : list) {
            value(item);
          }
          out.write('e');
        }
      }
      case TorchPickle.Tuple tuple -> tuple(tuple.items());
      case TorchPickle.Tensor tensor -> tensor(tensor);
      default -> throw TorchPickle.invalid();
    }
  }

  private void integer(int value) throws IOException {
    if (value >= 0 && value < 256) {
      out.write('K');
      out.write(value);
    } else {
      out.write('J');
      out.writeInt(Integer.reverseBytes(value));
    }
  }

  private void string(String text) throws IOException {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    out.write('X');
    out.writeInt(Integer.reverseBytes(bytes.length));
    out.write(bytes);
  }

  private void tuple(List<?> values) throws IOException {
    out.write('(');
    for (Object item : values) {
      value(item);
    }
    out.write('t');
  }

  private void tensor(TorchPickle.Tensor tensor) throws IOException {
    int id = storageIndex++;
    storageWriter.write(id, tensor.values());
    global("torch._utils", "_rebuild_tensor_v2");
    out.write('(');
    out.write('(');
    string("storage");
    global("torch", "FloatStorage");
    string(Integer.toString(id));
    string("cpu");
    integer(tensor.values().length);
    out.write('t');
    out.write('Q');
    integer(0);
    var shape = new ArrayList<Integer>();
    var strides = new ArrayList<Integer>();
    int stride = 1;
    for (int i = tensor.shape().length - 1; i >= 0; i--) {
      int dimension = Math.toIntExact(tensor.shape()[i]);
      shape.addFirst(dimension);
      strides.addFirst(stride);
      stride = Math.multiplyExact(stride, dimension);
    }
    tuple(shape);
    tuple(strides);
    out.write(0x89);
    global("collections", "OrderedDict");
    out.write(')');
    out.write('R');
    out.write('t');
    out.write('R');
  }

  private void global(String namespace, String name) throws IOException {
    out.write('c');
    out.writeBytes(namespace + "\n" + name + "\n");
  }

  @FunctionalInterface
  interface StorageWriter {
    void write(int id, float[] values) throws IOException;
  }
}
