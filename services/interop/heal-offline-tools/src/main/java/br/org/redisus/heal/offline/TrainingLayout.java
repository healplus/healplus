package br.org.redisus.heal.offline;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

final class TrainingLayout {
  private TrainingLayout() {}

  static void create(Path root, boolean includeTest) throws IOException {
    Path yolo = root.resolve("yolo_wounds");
    Path unet = root.resolve("tissue_segmentation");
    List<String> splits = includeTest ? List.of("train", "val", "test") : List.of("train", "val");
    for (String split : splits) {
      Files.createDirectories(yolo.resolve(split).resolve("images"));
      Files.createDirectories(yolo.resolve(split).resolve("labels"));
      Files.createDirectories(unet.resolve(split).resolve("images"));
      Files.createDirectories(unet.resolve(split).resolve("masks"));
    }
    String yoloPath = OfflineTools.JSON.writeValueAsString(DatasetImages.portable(yolo.toAbsolutePath().normalize()));
    String test = includeTest ? "test: test/images\n" : "";
    createIfAbsent(yolo.resolve("data.yaml"), """
        # REDISUS - YOLOv8 Wound Detection Dataset
        # Cada linha de labels usa classe, centro x/y, largura e altura normalizados.
        path: %s
        train: train/images
        val: val/images
        %snc: 1
        names:
          0: wound
        """.formatted(yoloPath, test));
    createIfAbsent(unet.resolve("README_DATASET.md"), """
        # Dataset de Segmentação de Tecidos (U-Net)

        Em cada divisão, coloque as imagens RGB em `images/` e as máscaras em `masks/`.
        Use o mesmo nome-base para a imagem e para a máscara PNG, com um canal.

        | Valor | Classe histórica |
        | --- | --- |
        | 0 | Fundo |
        | 1 | Granulação |
        | 2 | Esfacelo |
        | 3 | Necrose |
        | 4 | Pele perilesional |

        A tabela acompanha o script legado `scripts/train_unet_tissue.py`. Para a taxonomia
        multiclasse experimental, consulte `ml/configs/tissue_taxonomy_v0.json`.

        Use 256×256 ou 512×512 conforme a configuração de treino. O pré-processamento
        existente fica em `scripts/preprocess_dataset.py`.
        """);
  }

  private static void createIfAbsent(Path path, String content) throws IOException {
    try {
      Files.writeString(path, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    } catch (FileAlreadyExistsException present) {
      if (!Files.isRegularFile(path)) {
        throw present;
      }
    }
  }
}
