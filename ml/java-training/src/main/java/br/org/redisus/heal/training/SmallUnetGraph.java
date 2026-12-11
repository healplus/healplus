package br.org.redisus.heal.training;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class SmallUnetGraph {
  private final List<Node> nodes = new ArrayList<>();
  private final Map<String, TorchPickle.Tensor> parameters;

  private SmallUnetGraph(Map<String, TorchPickle.Tensor> parameters) {
    this.parameters = parameters;
    String enc1 = block("enc1", "image");
    String enc2 = block("enc2", add(Kind.POOL, enc1, null, null, 0));
    String enc3 = block("enc3", add(Kind.POOL, enc2, null, null, 0));
    String center = block("bottleneck", add(Kind.POOL, enc3, null, null, 0));
    String dec3 = decoder("up3", "dec3", center, enc3);
    String dec2 = decoder("up2", "dec2", dec3, enc2);
    String dec1 = decoder("up1", "dec1", dec2, enc1);
    nodes.add(new Node(Kind.CONV, "logits", dec1, null, "head.weight", "head.bias", 0));
  }

  static List<Node> create(Map<String, TorchPickle.Tensor> parameters) {
    return List.copyOf(new SmallUnetGraph(parameters).nodes);
  }

  private String decoder(String up, String block, String from, String skip) {
    String raised = add(Kind.UP, from, up + ".weight", up + ".bias", 0);
    String output = "n" + nodes.size();
    nodes.add(new Node(Kind.CONCAT, output, raised, skip, null, null, 0));
    return block(block, output);
  }

  private String block(String prefix, String input) {
    String layer = prefix + ".block.";
    int channels = Math.toIntExact(parameters.get(layer + "1.weight").shape()[0]);
    String value = add(Kind.CONV, input, layer + "0.weight", null, 1);
    value = add(Kind.NORM, value, layer + "1.weight", layer + "1.bias", Math.min(8, channels));
    value = add(Kind.SILU, value, null, null, 0);
    value = add(Kind.CONV, value, layer + "3.weight", null, 1);
    value = add(Kind.NORM, value, layer + "4.weight", layer + "4.bias", Math.min(8, channels));
    return add(Kind.SILU, value, null, null, 0);
  }

  private String add(Kind kind, String input, String weight, String bias, int option) {
    String output = "n" + nodes.size();
    nodes.add(new Node(kind, output, input, null, weight, bias, option));
    return output;
  }

  enum Kind { CONV, UP, NORM, POOL, CONCAT, SILU }

  record Node(Kind kind, String output, String input, String skip, String weight, String bias, int option) {}
}
