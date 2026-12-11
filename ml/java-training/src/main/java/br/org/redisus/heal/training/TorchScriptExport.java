package br.org.redisus.heal.training;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipOutputStream;

/** Serializes the fixed graph using the PyTorch 2.7 TorchScript archive layout. */
final class TorchScriptExport {
  private TorchScriptExport() {}

  static void write(Path path, SegmentationModel model, List<SmallUnetGraph.Node> graph) throws IOException {
    var attributes = new LinkedHashMap<String, Object>();
    var names = new LinkedHashMap<String, String>();
    model.parameters().keySet().stream().sorted().forEach(name -> {
      String attribute = "p" + names.size();
      attributes.put(attribute, model.parameters().get(name));
      names.put(name, "self." + attribute);
    });
    String code = source(attributes, names, graph);
    try (var archive = new ZipOutputStream(Files.newOutputStream(path))) {
      var bytes = new ByteArrayOutputStream();
      var pickle = new TorchPickleWriter(bytes, (id, values) -> {
        var storage = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        storage.asFloatBuffer().put(values);
        TorchCheckpointFile.stored(archive, "module/data/" + id, storage.array());
      });
      pickle.writeScriptModule(attributes);
      TorchCheckpointFile.stored(archive, "module/data.pkl", bytes.toByteArray());
      TorchCheckpointFile.stored(archive, "module/code/__torch__.py", code.getBytes(StandardCharsets.UTF_8));
      TorchCheckpointFile.stored(archive, "module/constants.pkl", new byte[] {(byte) 0x80, 2, ')', '.'});
      TorchCheckpointFile.stored(archive, "module/version", "3\n".getBytes(StandardCharsets.US_ASCII));
      TorchCheckpointFile.stored(archive, "module/byteorder", "little".getBytes(StandardCharsets.US_ASCII));
    }
  }

  private static String source(Map<String, Object> attributes, Map<String, String> names,
      List<SmallUnetGraph.Node> graph) {
    var result = new StringBuilder("class SmallUNet(Module):\n  __parameters__ = []\n  __buffers__ = [");
    for (String attribute : attributes.keySet()) {
      result.append('"').append(attribute).append("\", ");
    }
    result.append("]\n");
    for (String attribute : attributes.keySet()) {
      result.append("  ").append(attribute).append(" : Tensor\n");
    }
    result.append("  def forward(self: __torch__.SmallUNet,\n    image: Tensor) -> Tensor:\n");
    for (var node : graph) {
      String input = node.input();
      String weight = names.get(node.weight());
      String bias = names.getOrDefault(node.bias(), "None");
      String expression = switch (node.kind()) {
        case CONV -> "torch.conv2d(%s, %s, %s, [1, 1], [%d, %d], [1, 1], 1)"
            .formatted(input, weight, bias, node.option(), node.option());
        case UP -> "torch.conv_transpose2d(%s, %s, %s, [2, 2], [0, 0], [0, 0], 1, [1, 1])"
            .formatted(input, weight, bias);
        case NORM -> "torch.group_norm(%s, %d, %s, %s, 1.0e-05, True)"
            .formatted(input, node.option(), weight, bias);
        case POOL -> "torch.max_pool2d(%s, [2, 2], [2, 2], [0, 0], [1, 1], False)".formatted(input);
        case CONCAT -> "torch.cat([%s, %s], 1)".formatted(input, node.skip());
        case SILU -> "torch.silu(%s)".formatted(input);
      };
      result.append("    ").append(node.output()).append(" = ").append(expression).append("\n");
    }
    return result.append("    return logits\n").toString();
  }
}
