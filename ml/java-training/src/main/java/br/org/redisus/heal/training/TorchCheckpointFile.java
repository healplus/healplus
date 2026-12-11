package br.org.redisus.heal.training;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class TorchCheckpointFile {
  private static final int MAX_PICKLE = 2 * 1024 * 1024;
  private static final long MAX_ARCHIVE = 256L * 1024 * 1024;

  private TorchCheckpointFile() {}

  static Map<?, ?> read(Path path) throws IOException {
    if (!Files.isRegularFile(path) || Files.size(path) > MAX_ARCHIVE) {
      throw TorchPickle.invalid();
    }
    try (var archive = new ZipFile(path.toFile())) {
      if (archive.size() > 4096) {
        throw TorchPickle.invalid();
      }
      var names = new HashSet<String>();
      String prefix = null;
      long expanded = 0;
      for (var entry : archive.stream().toList()) {
        String name = entry.getName();
        if (!names.add(name) || entry.getSize() < 0 || entry.getSize() > MAX_ARCHIVE - expanded) {
          throw TorchPickle.invalid();
        }
        expanded += entry.getSize();
        if (name.matches("[^/]+/data\\.pkl")) {
          if (prefix != null) {
            throw TorchPickle.invalid();
          }
          prefix = name.substring(0, name.indexOf('/') + 1);
        }
      }
      if (prefix == null) {
        throw TorchPickle.invalid();
      }
      String base = prefix;
      byte[] version = entry(archive, base + "version", 8);
      if (!new String(version, StandardCharsets.US_ASCII).trim().matches("[123]")) {
        throw TorchPickle.invalid();
      }
      String byteOrder = archive.getEntry(base + "byteorder") == null ? "little"
          : new String(entry(archive, base + "byteorder", 8), StandardCharsets.US_ASCII);
      ByteOrder order = switch (byteOrder) {
        case "little" -> ByteOrder.LITTLE_ENDIAN;
        case "big" -> ByteOrder.BIG_ENDIAN;
        default -> throw TorchPickle.invalid();
      };
      var loaded = new HashMap<String, float[]>();
      return TorchPickle.read(entry(archive, base + "data.pkl", MAX_PICKLE), (key, count) -> {
        float[] known = loaded.get(key);
        if (known != null) {
          if (known.length != count) {
            throw TorchPickle.invalid();
          }
          return known;
        }
        byte[] bytes = entry(archive, base + "data/" + key, count * Float.BYTES);
        if (bytes.length != count * Float.BYTES) {
          throw TorchPickle.invalid();
        }
        float[] values = new float[count];
        ByteBuffer.wrap(bytes).order(order).asFloatBuffer().get(values);
        loaded.put(key, values);
        return values;
      });
    }
  }

  private static byte[] entry(ZipFile archive, String name, int max) throws IOException {
    var entry = archive.getEntry(name);
    if (entry == null || entry.isDirectory() || entry.getSize() < 0 || entry.getSize() > max) {
      throw TorchPickle.invalid();
    }
    try (var input = archive.getInputStream(entry)) {
      byte[] bytes = input.readNBytes((int) entry.getSize() + 1);
      var checksum = new CRC32();
      checksum.update(bytes);
      if (bytes.length != entry.getSize() || checksum.getValue() != entry.getCrc()) {
        throw TorchPickle.invalid();
      }
      return bytes;
    }
  }

  static void write(Path path, Map<String, Object> state) throws IOException {
    try (var archive = new ZipOutputStream(Files.newOutputStream(path))) {
      var bytes = new ByteArrayOutputStream();
      var pickle = new TorchPickleWriter(bytes, (id, values) -> {
        var storage = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        storage.asFloatBuffer().put(values);
        stored(archive, "checkpoint/data/" + id, storage.array());
      });
      pickle.write(state);
      stored(archive, "checkpoint/data.pkl", bytes.toByteArray());
      stored(archive, "checkpoint/byteorder", "little".getBytes(StandardCharsets.US_ASCII));
      stored(archive, "checkpoint/version", "3\n".getBytes(StandardCharsets.US_ASCII));
    }
  }

  private static void stored(ZipOutputStream archive, String name, byte[] bytes) throws IOException {
    var checksum = new CRC32();
    checksum.update(bytes);
    var entry = new ZipEntry(name);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(bytes.length);
    entry.setCrc(checksum.getValue());
    archive.putNextEntry(entry);
    archive.write(bytes);
    archive.closeEntry();
  }
}
