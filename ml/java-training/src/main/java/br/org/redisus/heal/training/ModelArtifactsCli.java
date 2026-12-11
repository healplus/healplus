package br.org.redisus.heal.training;

import ai.djl.MalformedModelException;
import ai.djl.engine.EngineException;
import ai.djl.translate.TranslateException;
import ai.onnxruntime.OrtException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.opencv.core.CvException;
import tools.jackson.core.JacksonException;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

final class ModelArtifactsCli {
  private static final String RESEARCH = "--allow-non-commercial-research";
  private static final String INFERENCE_HELP = """
      infer-image --image IMAGEM --model CHECKPOINT.pt [--roi-mask ROI] [--output-mask MASCARA.png]
                  [--output-metadata METADADOS.json] [--device auto|cpu] [--allow-non-commercial-research]""";
  private static final String EXPORT_HELP = """
      export-model --checkpoint CHECKPOINT.pt [--format onnx|torchscript] [--output MODELO]
                   [--model-card MODEL_CARD.md] [--allow-non-commercial-research]""";
  private static final Set<String> INFERENCE_ARGS =
      Set.of("--image", "--model", "--roi-mask", "--output-mask", "--output-metadata", "--device");
  private static final Set<String> EXPORT_ARGS = Set.of("--checkpoint", "--format", "--output", "--model-card");

  private ModelArtifactsCli() {}

  static void help() {
    System.out.println(INFERENCE_HELP);
    System.out.println(EXPORT_HELP);
  }

  static int run(String[] args) {
    boolean inference = args[0].equals("infer-image");
    if (args.length == 2 && args[1].equals("--help")) {
      System.out.println(inference ? INFERENCE_HELP : EXPORT_HELP);
      return 0;
    }
    try {
      var options = parse(args, inference ? INFERENCE_ARGS : EXPORT_ARGS);
      if (inference) {
        infer(options);
      } else {
        export(options);
      }
      return 0;
    } catch (TrainingFailure failure) {
      System.err.println(failure.getMessage());
    } catch (JacksonException | IOException | IllegalArgumentException failure) {
      System.err.println("Falha ao processar os arquivos. Confira o formato, as dimensões e as permissões.");
    } catch (EngineException | CvException | OrtException | MalformedModelException | TranslateException
        | LinkageError failure) {
      System.err.println("Falha no processamento nativo. Confira o ambiente e a compatibilidade do modelo.");
    }
    return 1;
  }

  private static void infer(Map<String, String> options) throws IOException {
    String device = options.getOrDefault("--device", "auto");
    if (!device.equals("auto") && !device.equals("cpu")) {
      throw new TrainingFailure("A inferência em Java usa CPU. Selecione --device auto ou --device cpu.");
    }
    Path image = required(options, "--image");
    Path model = required(options, "--model");
    Path roi = options.containsKey("--roi-mask") ? required(options, "--roi-mask") : null;
    Path mask = path(options.getOrDefault("--output-mask", "ml/outputs/inference_mask.png"));
    String filename = mask.getFileName().toString();
    int dot = filename.lastIndexOf('.');
    if (dot <= 0) {
      throw new TrainingFailure("Informe uma extensão de imagem para a máscara, por exemplo .png.");
    }
    Path metadata = options.containsKey("--output-metadata") ? required(options, "--output-metadata")
        : mask.resolveSibling(filename.substring(0, dot) + ".json");
    checkOutputs(mask, metadata, image, model, roi);
    var checkpoint = SegmentationModel.read(model, options.containsKey(RESEARCH));
    var result = ImageInference.predict(checkpoint, image, roi, filename.substring(dot).toLowerCase(Locale.ROOT));
    try (var stagedMask = new StagedFile(mask); var stagedMetadata = new StagedFile(metadata)) {
      Files.write(stagedMask.path, result.mask());
      TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValue(stagedMetadata.path.toFile(), result.metadata());
      stagedMask.publish();
      stagedMetadata.publish();
    }
    System.out.println("Inferência experimental concluída.");
  }

  private static void export(Map<String, String> options)
      throws IOException, OrtException, MalformedModelException, TranslateException {
    Path checkpoint = required(options, "--checkpoint");
    String format = options.getOrDefault("--format", "onnx");
    if (!format.equals("onnx") && !format.equals("torchscript")) {
      throw new TrainingFailure("Selecione --format onnx ou --format torchscript.");
    }
    String extension = format.equals("onnx") ? ".onnx" : ".ts";
    Path output = path(options.getOrDefault("--output", "ml/models/wound_segmentation" + extension));
    Path modelCard = path(options.getOrDefault("--model-card", "ml/model_cards/wound_segmentation.md"));
    if (!Files.isRegularFile(modelCard) || !Files.isReadable(modelCard)) {
      throw new TrainingFailure("Informe um model card legível para exportar o modelo.");
    }
    Path metadata = output.resolveSibling(output.getFileName() + ".json");
    checkOutputs(output, metadata, checkpoint, modelCard);
    var model = SegmentationModel.read(checkpoint, options.containsKey(RESEARCH));
    try (var stagedModel = new StagedFile(output); var stagedMetadata = new StagedFile(metadata)) {
      var result = ModelExport.write(model, format, stagedModel.path, checkpoint, output, modelCard);
      TrainingCli.JSON.writerWithDefaultPrettyPrinter().writeValue(stagedMetadata.path.toFile(), result);
      stagedModel.publish();
      stagedMetadata.publish();
      System.out.println("Exportação " + format + " verificada. Erro absoluto máximo: "
          + result.verificationMaxAbsError());
    }
  }

  private static Map<String, String> parse(String[] args, Set<String> names) {
    var result = new LinkedHashMap<String, String>();
    for (int i = 1; i < args.length; i++) {
      String name = args[i];
      if (result.containsKey(name) || (!RESEARCH.equals(name) && !names.contains(name))) {
        throw invalidOptions();
      }
      if (RESEARCH.equals(name)) {
        result.put(name, "");
      } else {
        if (i + 1 == args.length || args[i + 1].isBlank() || args[i + 1].startsWith("--")) {
          throw invalidOptions();
        }
        result.put(name, args[++i]);
      }
    }
    return result;
  }

  private static TrainingFailure invalidOptions() {
    return new TrainingFailure("Argumentos inválidos. Consulte --help para visualizar as opções.");
  }

  private static Path required(Map<String, String> options, String name) {
    if (!options.containsKey(name)) {
      throw new TrainingFailure("Informe " + name + ".");
    }
    return path(options.get(name));
  }

  private static Path path(String value) {
    Path path = Path.of(value).toAbsolutePath().normalize();
    if (path.getFileName() == null) {
      throw invalidOptions();
    }
    return path;
  }

  private static void checkOutputs(Path output, Path metadata, Path... inputs) throws IOException {
    if (sameFile(output, metadata) || Files.isDirectory(output) || Files.isDirectory(metadata)) {
      throw new TrainingFailure("Informe caminhos de arquivo distintos para os resultados.");
    }
    for (Path input : inputs) {
      if (input != null && (sameFile(output, input) || sameFile(metadata, input))) {
        throw new TrainingFailure("Um resultado usaria o mesmo caminho de um arquivo de entrada.");
      }
    }
  }

  private static boolean sameFile(Path first, Path second) throws IOException {
    return first.equals(second) || (Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second));
  }

  private static final class StagedFile implements AutoCloseable {
    private final Path path;
    private final Path destination;

    StagedFile(Path destination) throws IOException {
      this.destination = destination;
      Files.createDirectories(destination.getParent());
      path = Files.createTempFile(destination.getParent(), ".heal-model-", ".part");
    }

    void publish() throws IOException {
      Files.move(path, destination, ATOMIC_MOVE, REPLACE_EXISTING);
    }

    @Override
    public void close() throws IOException {
      Files.deleteIfExists(path);
    }
  }
}
