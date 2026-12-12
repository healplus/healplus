package br.org.redisus.heal.training;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

public final class TrainingCli {
  static final JsonMapper JSON =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

  private TrainingCli() {}

  public static void main(String[] args) {
    System.exit(run(args));
  }

  static int run(String[] args) {
    if (args.length > 0 && GuidedWorkflow.supports(args[0])) return GuidedWorkflow.run(args);
    if (args.length > 0 && (args[0].equals("infer-image") || args[0].equals("export-model"))) {
      return ModelArtifactsCli.run(args);
    }
    if (args.length > 0 && args[0].equals("evaluate-model")) {
      return ModelEvaluationCli.run(args);
    }
    if (args.length > 0 && args[0].equals("train-manifest")) {
      return runManifest(args);
    }
    if (args.length > 0 && args[0].equals("train-multiclass")) {
      return runMulticlass(args);
    }
    if (args.length > 0 && args[0].equals("preview-multiclass-augmentations")) {
      return MulticlassPreviewCli.run(args);
    }
    if (args.length == 1 && args[0].equals("--help")) {
      System.out.println(
          "Uso: java -jar heal-java-training.jar --accept-experimental-non-commercial-use"
              + " ENTRADA.json SAIDA.json");
      System.out.println(ManifestOptions.HELP);
      System.out.println(MulticlassOptions.HELP);
      System.out.println(GuidedOptions.HELP);
      ModelArtifactsCli.help();
      System.out.println(
          "evaluate-model --manifest JSONL --model CHECKPOINT.pt [--output METRICAS.json]"
              + " [--batch-size N] [--allow-non-commercial-research]");
      return 0;
    }
    if (args.length != 3 || !args[0].equals("--accept-experimental-non-commercial-use")) {
      System.err.println(
          "Informe os arquivos de entrada e saída e aceite o uso experimental não comercial."
              + " Consulte --help.");
      return 2;
    }
    try {
      Path input = Path.of(args[1]);
      Path output = Path.of(args[2]).toAbsolutePath().normalize();
      if (Files.exists(output, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        System.err.println("Já existe uma saída nesse caminho. Escolha um novo arquivo.");
        return 2;
      }
      if (!Files.isRegularFile(input) || Files.size(input) > 256L * 1024 * 1024) {
        System.err.println("Informe um JSON local de até 256 MiB.");
        return 2;
      }
      var experiment = JSON.readValue(input.toFile(), TrainingExperiment.Input.class);
      var result = TrainingExperiment.run(experiment);
      write(output, result);
      System.out.println("Treino experimental concluído. Épocas: " + result.epochs().size());
      return 0;
    } catch (JacksonException | IOException failure) {
      System.err.println(
          "Falha ao ler o experimento ou salvar o resultado. Confira o JSON e as permissões.");
      return 1;
    } catch (IllegalArgumentException failure) {
      System.err.println(
          "Entrada de treino inválida. Confira os canais, as dimensões, as máscaras e os"
              + " parâmetros.");
      return 1;
    } catch (ai.djl.engine.EngineException failure) {
      System.err.println(
          "Falha no PyTorch nativo. Confira a arquitetura e o ambiente de execução.");
      return 1;
    }
  }

  private static int runMulticlass(String[] args) {
    if (args.length == 2 && args[1].equals("--help")) {
      System.out.println(MulticlassOptions.HELP);
      return 0;
    }
    try {
      var metadata = MulticlassTrainer.run(MulticlassOptions.parse(args));
      System.out.println(
          JSON.writerWithDefaultPrettyPrinter()
              .writeValueAsString(
                  Map.of(
                      "status",
                      metadata.get("status"),
                      "epochs_completed",
                      metadata.getOrDefault("epochs_completed", 0),
                      "best_validation_macro_dice_without_background",
                      metadata.getOrDefault("best_validation_macro_dice_without_background", -1),
                      "test_set_used",
                      false)));
      return 0;
    } catch (TrainingFailure failure) {
      System.err.println(failure.getMessage());
    } catch (JacksonException | IOException | IllegalArgumentException failure) {
      System.err.println(
          "Falha ao processar treino multiclasses. Confira os manifestos, taxonomia, checkpoint e"
              + " permissões.");
    } catch (ai.djl.engine.EngineException failure) {
      System.err.println(
          "Falha no PyTorch nativo. Confira a arquitetura e o ambiente de execução.");
    }
    return 1;
  }

  private static int runManifest(String[] args) {
    if (args.length == 2 && args[1].equals("--help")) {
      System.out.println(ManifestOptions.HELP);
      return 0;
    }
    try {
      ManifestTrainer.run(ManifestOptions.parse(args));
      return 0;
    } catch (TrainingFailure failure) {
      System.err.println(failure.getMessage());
    } catch (JacksonException | IOException | IllegalArgumentException failure) {
      System.err.println(
          "Falha ao processar o treino. Confira o manifesto, o checkpoint .pt e as permissões.");
    } catch (ai.djl.engine.EngineException failure) {
      System.err.println(
          "Falha no PyTorch nativo. Confira a arquitetura e o ambiente de execução.");
    }
    return 1;
  }

  private static void write(Path destination, TrainingExperiment.Result report) throws IOException {
    Files.createDirectories(destination.getParent());
    Path temporary = Files.createTempFile(destination.getParent(), ".heal-training-", ".part");
    try {
      JSON.writeValue(temporary.toFile(), report);
      Files.move(temporary, destination);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
