package br.org.redisus.heal.training;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reader for the data-only protocol 2 subset emitted by torch.save for this trainer. */
final class TorchPickle {
  private static final Object MARK = new Object();
  private final DataInputStream in;
  private final List<Object> stack = new ArrayList<>();
  private final Map<Integer, Object> memo = new HashMap<>();
  private final StorageReader storages;

  private TorchPickle(byte[] bytes, StorageReader storages) {
    in = new DataInputStream(new ByteArrayInputStream(bytes));
    this.storages = storages;
  }

  static Map<?, ?> read(byte[] bytes, StorageReader storages) throws IOException {
    return new TorchPickle(bytes, storages).read();
  }

  private Map<?, ?> read() throws IOException {
    if (in.readUnsignedByte() != 0x80 || in.readUnsignedByte() != 2) {
      throw invalid();
    }
    while (in.available() > 0) {
      switch (in.readUnsignedByte()) {
        case '.' -> {
          if (in.available() != 0 || stack.size() != 1 || !(pop() instanceof Map<?, ?> root)) {
            throw invalid();
          }
          return root;
        }
        case '(' -> push(MARK);
        case '}' -> push(new LinkedHashMap<>());
        case ']' -> push(new ArrayList<>());
        case ')' -> push(new Tuple(List.of()));
        case 't' -> push(new Tuple(marked()));
        case 0x85 -> push(new Tuple(take(1)));
        case 0x86 -> push(new Tuple(take(2)));
        case 0x87 -> push(new Tuple(take(3)));
        case 'N' -> push(null);
        case 0x88 -> push(true);
        case 0x89 -> push(false);
        case 'K' -> push(in.readUnsignedByte());
        case 'M' -> push(Short.toUnsignedInt(Short.reverseBytes(in.readShort())));
        case 'J' -> push(littleInt());
        case 0x8a -> push(longNumber());
        case 'G' -> push(in.readDouble());
        case 'X' -> push(string(littleInt()));
        case 'q' -> remember(in.readUnsignedByte());
        case 'r' -> remember(littleInt());
        case 'h' -> recall(in.readUnsignedByte());
        case 'j' -> recall(littleInt());
        case 's' -> put(take(2));
        case 'u' -> put(marked());
        case 'a' -> append(take(1));
        case 'e' -> append(marked());
        case 'c' -> push(global());
        case 'Q' -> push(storage(pop()));
        case 'R' -> reduce();
        case 'b' -> discardMetadata();
        default -> throw invalid();
      }
    }
    throw invalid();
  }

  private Symbol global() throws IOException {
    String symbol = line() + "." + line();
    return switch (symbol) {
      case "collections.OrderedDict" -> Symbol.ORDERED_MAP;
      case "torch.FloatStorage" -> Symbol.FLOAT_STORAGE;
      case "torch._utils._rebuild_tensor_v2" -> Symbol.TENSOR;
      default -> throw invalid();
    };
  }

  private void reduce() throws IOException {
    Object arguments = pop();
    Object builder = pop();
    if (!(arguments instanceof Tuple tuple)) {
      throw invalid();
    }
    if (builder == Symbol.ORDERED_MAP && tuple.items().isEmpty()) {
      push(new LinkedHashMap<>());
    } else if (builder == Symbol.TENSOR) {
      push(tensor(tuple.items()));
    } else {
      throw invalid();
    }
  }

  private void discardMetadata() throws IOException {
    Object state = pop();
    if (!(peek() instanceof Map<?, ?>) || !(state instanceof Map<?, ?> meta)
        || meta.size() != 1 || !(meta.get("_metadata") instanceof Map<?, ?>)) {
      throw invalid();
    }
  }

  private Storage storage(Object value) throws IOException {
    if (!(value instanceof Tuple tuple)) {
      throw invalid();
    }
    List<?> args = tuple.items();
    if (args.size() != 5 || !"storage".equals(args.get(0)) || args.get(1) != Symbol.FLOAT_STORAGE
        || !(args.get(2) instanceof String key) || !key.matches("[0-9]{1,5}")
        || !(args.get(3) instanceof String device) || !device.matches("cpu|cuda:[0-9]{1,3}")) {
      throw invalid();
    }
    int count = integer(args.get(4));
    if (count < 1 || count > 16_777_216) {
      throw invalid();
    }
    return new Storage(key, count);
  }

  private Tensor tensor(List<?> args) throws IOException {
    if (args.size() != 6 || !(args.get(0) instanceof Storage storage) || integer(args.get(1)) != 0
        || !(args.get(2) instanceof Tuple dimensions) || !(args.get(3) instanceof Tuple strides)
        || !(args.get(4) instanceof Boolean) || !(args.get(5) instanceof Map<?, ?> hooks) || !hooks.isEmpty()) {
      throw invalid();
    }
    int rank = dimensions.items().size();
    if (rank > 4 || rank != strides.items().size()) {
      throw invalid();
    }
    long[] shape = new long[rank];
    long elements = 1;
    for (int i = rank - 1; i >= 0; i--) {
      int dimension = integer(dimensions.items().get(i));
      if (dimension < 1 || strides.items().get(i) == null || integer(strides.items().get(i)) != elements
          || elements > storage.count() / dimension) {
        throw invalid();
      }
      shape[i] = dimension;
      elements *= dimension;
    }
    if (elements != storage.count()) {
      throw invalid();
    }
    return new Tensor(shape, storages.read(storage.key(), storage.count()));
  }

  private static int integer(Object value) throws IOException {
    if (!(value instanceof Integer number)) {
      throw invalid();
    }
    return number;
  }

  private int littleInt() throws IOException {
    return Integer.reverseBytes(in.readInt());
  }

  private long longNumber() throws IOException {
    int size = in.readUnsignedByte();
    if (size < 1 || size > Long.BYTES) {
      throw invalid();
    }
    long value = 0;
    int last = 0;
    for (int i = 0; i < size; i++) {
      last = in.readUnsignedByte();
      value |= (long) last << (8 * i);
    }
    return size < Long.BYTES && (last & 128) != 0 ? value | (-1L << (8 * size)) : value;
  }

  private String line() throws IOException {
    var text = new StringBuilder();
    for (int i = 0; i < 96; i++) {
      int next = in.readUnsignedByte();
      if (next == '\n') {
        return text.toString();
      }
      text.append((char) next);
    }
    throw invalid();
  }

  private String string(int length) throws IOException {
    if (length < 0 || length > 65_536 || length > in.available()) {
      throw invalid();
    }
    return new String(in.readNBytes(length), StandardCharsets.UTF_8);
  }

  private void push(Object value) throws IOException {
    if (stack.size() >= 20_000) {
      throw invalid();
    }
    stack.add(value);
  }

  private Object peek() throws IOException {
    if (stack.isEmpty()) {
      throw invalid();
    }
    return stack.getLast();
  }

  private Object pop() throws IOException {
    peek();
    return stack.removeLast();
  }

  private List<Object> take(int count) throws IOException {
    if (stack.size() < count) {
      throw invalid();
    }
    var tail = stack.subList(stack.size() - count, stack.size());
    var values = new ArrayList<>(tail);
    tail.clear();
    return values;
  }

  private List<Object> marked() throws IOException {
    int marker = stack.lastIndexOf(MARK);
    if (marker < 0) {
      throw invalid();
    }
    List<Object> result = take(stack.size() - marker - 1);
    pop();
    return result;
  }

  private void remember(int index) throws IOException {
    if (index < 0 || index >= 20_000 || memo.containsKey(index)) {
      throw invalid();
    }
    memo.put(index, peek());
  }

  private void recall(int index) throws IOException {
    if (!memo.containsKey(index)) {
      throw invalid();
    }
    push(memo.get(index));
  }

  @SuppressWarnings("unchecked")
  private void put(List<Object> entries) throws IOException {
    if (!(peek() instanceof Map<?, ?> map) || entries.size() % 2 != 0) {
      throw invalid();
    }
    for (int i = 0; i < entries.size(); i += 2) {
      Object key = entries.get(i);
      if (!(key instanceof String || key instanceof Integer) || map.containsKey(key)) {
        throw invalid();
      }
      ((Map<Object, Object>) map).put(key, entries.get(i + 1));
    }
  }

  @SuppressWarnings("unchecked")
  private void append(List<Object> items) throws IOException {
    if (!(peek() instanceof List<?> list)) {
      throw invalid();
    }
    ((List<Object>) list).addAll(items);
  }

  static IOException invalid() {
    return new IOException("Checkpoint .pt inválido ou fora do formato de estado suportado.");
  }

  enum Symbol { ORDERED_MAP, FLOAT_STORAGE, TENSOR }
  record Tuple(List<?> items) {}
  record Tensor(long[] shape, float[] values) {}
  private record Storage(String key, int count) {}

  @FunctionalInterface
  interface StorageReader {
    float[] read(String key, int count) throws IOException;
  }
}
