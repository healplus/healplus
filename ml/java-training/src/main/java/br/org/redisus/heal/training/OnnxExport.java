package br.org.redisus.heal.training;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class OnnxExport {
  private static final int FLOAT = 1;
  private static final int INT64 = 7;
  private final List<Consumer<OnnxWire>> nodes = new ArrayList<>();
  private final List<Consumer<OnnxWire>> initializers = new ArrayList<>();
  private final Map<String, TorchPickle.Tensor> parameters;

  private OnnxExport(Map<String, TorchPickle.Tensor> parameters) {
    this.parameters = parameters;
  }

  static byte[] write(SegmentationModel model, List<SmallUnetGraph.Node> graph) {
    var export = new OnnxExport(model.parameters());
    graph.forEach(export::node);
    return export.model(model.imageSize());
  }

  private byte[] model(int imageSize) {
    var model = new OnnxWire();
    model.integer(1, 8);
    model.text(2, "Heal+");
    model.message(7, graph -> {
      for (var node : nodes) {
        graph.message(1, node);
      }
      graph.text(2, "small_unet_gn_v2");
      for (var tensor : initializers) {
        graph.message(5, tensor);
      }
      graph.message(11, input -> valueInfo(input, "image", 3, imageSize));
      graph.message(12, output -> valueInfo(output, "logits", 1, imageSize));
    });
    model.message(8, opset -> opset.integer(2, 17));
    return model.array();
  }

  private static void valueInfo(OnnxWire value, String name, int channels, int size) {
    value.text(1, name);
    value.message(2, type -> type.message(1, tensor -> {
      tensor.integer(1, FLOAT);
      tensor.message(2, shape -> {
        shape.message(1, batch -> batch.text(2, "batch"));
        for (int dimension : new int[] {channels, size, size}) {
          shape.message(1, dim -> dim.integer(1, dimension));
        }
      });
    }));
  }

  private void node(SmallUnetGraph.Node node) {
    String input = node.input();
    String output = node.output();
    switch (node.kind()) {
      case CONV -> convolution(node, false);
      case UP -> convolution(node, true);
      case NORM -> groupNorm(node);
      case POOL -> operation("MaxPool", output, List.of(input), List.of(integers("kernel_shape", 2, 2),
          integers("strides", 2, 2)));
      case CONCAT -> operation("Concat", output, List.of(input, node.skip()), List.of(integer("axis", 1)));
      case SILU -> {
        String sigmoid = output + "_sigmoid";
        operation("Sigmoid", sigmoid, List.of(input), List.of());
        operation("Mul", output, List.of(input, sigmoid), List.of());
      }
    }
  }

  private void convolution(SmallUnetGraph.Node node, boolean transpose) {
    var inputs = new ArrayList<>(List.of(node.input(), parameter(node.weight())));
    if (node.bias() != null) {
      inputs.add(parameter(node.bias()));
    }
    List<Consumer<OnnxWire>> attributes = transpose ? List.of(integers("strides", 2, 2))
        : List.of(integers("pads", node.option(), node.option(), node.option(), node.option()));
    operation(transpose ? "ConvTranspose" : "Conv", node.output(), inputs, attributes);
  }

  private void groupNorm(SmallUnetGraph.Node node) {
    // Opset 17 has no GroupNormalization. Normalize each flattened group, then apply the channel affine.
    String prefix = node.output();
    int groups = node.option();
    long channels = parameters.get(node.weight()).shape()[0];
    String originalShape = prefix + "_original_shape";
    String grouped = prefix + "_grouped";
    String normalized = prefix + "_normalized";
    String restored = prefix + "_restored";
    String scaled = prefix + "_scaled";
    String groupShape = integersTensor(prefix + "_group_shape", new long[] {0, groups, -1});
    float[] gamma = new float[groups];
    java.util.Arrays.fill(gamma, 1);
    String ones = floats(prefix + "_ones", new long[] {groups}, gamma);
    String zeros = floats(prefix + "_zeros", new long[] {groups}, new float[groups]);
    String scale = floats(node.weight(), new long[] {1, channels, 1, 1}, parameters.get(node.weight()).values());
    String shift = floats(node.bias(), new long[] {1, channels, 1, 1}, parameters.get(node.bias()).values());

    operation("Shape", originalShape, List.of(node.input()), List.of());
    operation("Reshape", grouped, List.of(node.input(), groupShape), List.of());
    operation("InstanceNormalization", normalized, List.of(grouped, ones, zeros), List.of(decimal("epsilon", 1e-5f)));
    operation("Reshape", restored, List.of(normalized, originalShape), List.of());
    operation("Mul", scaled, List.of(restored, scale), List.of());
    operation("Add", prefix, List.of(scaled, shift), List.of());
  }

  private String parameter(String name) {
    var tensor = parameters.get(name);
    return floats(name, tensor.shape(), tensor.values());
  }

  private String floats(String name, long[] dims, float[] values) {
    var bytes = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    bytes.asFloatBuffer().put(values);
    return initializer(name, dims, FLOAT, bytes.array());
  }

  private String integersTensor(String name, long[] values) {
    var bytes = ByteBuffer.allocate(values.length * Long.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    bytes.asLongBuffer().put(values);
    return initializer(name, new long[] {values.length}, INT64, bytes.array());
  }

  private String initializer(String name, long[] dims, int type, byte[] bytes) {
    initializers.add(tensor -> {
      for (long dim : dims) {
        tensor.integer(1, dim);
      }
      tensor.integer(2, type);
      tensor.text(8, name);
      tensor.bytes(9, bytes);
    });
    return name;
  }

  private void operation(String type, String output, List<String> inputs, List<Consumer<OnnxWire>> attributes) {
    nodes.add(node -> {
      for (String input : inputs) {
        node.text(1, input);
      }
      node.text(2, output);
      node.text(4, type);
      for (var attribute : attributes) {
        node.message(5, attribute);
      }
    });
  }

  private static Consumer<OnnxWire> integer(String name, long value) {
    return attribute -> {
      attribute.text(1, name);
      attribute.integer(3, value);
      attribute.integer(20, 2);
    };
  }

  private static Consumer<OnnxWire> integers(String name, long... values) {
    return attribute -> {
      attribute.text(1, name);
      for (long value : values) {
        attribute.integer(8, value);
      }
      attribute.integer(20, 7);
    };
  }

  private static Consumer<OnnxWire> decimal(String name, float value) {
    return attribute -> {
      attribute.text(1, name);
      attribute.decimal(2, value);
      attribute.integer(20, 1);
    };
  }
}
