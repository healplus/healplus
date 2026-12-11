# Treino, inferência e exportação da U-Net em Java

O módulo executa o modelo `small_unet_gn_v2` em CPU com Java 21, DJL e PyTorch 2.7.1 nativo.
Usa a mesma topologia, a perda média de entropia cruzada binária e Dice e o passo do AdamW do
treinador Python. O módulo fica fora dos serviços assistenciais.

```bash
mvn -B -ntp -f ml/java-training/pom.xml -Dai.djl.offline=true verify
```

O Maven empacota as bibliotecas CPU para Windows x86‑64, Linux x86‑64, Linux ARM64 e macOS ARM64.
Mantenha os dados de entrada e os checkpoints em armazenamento autorizado, fora do Git.
Use dados sintéticos ou autorizados para pesquisa.

## Treinar por manifestos

Execute a partir da raiz e informe os dois arquivos JSONL. Cada linha contém `image` e `mask`.
Ambos os caminhos podem ser absolutos ou relativos à pasta de execução. Quando presente,
`image_sha256` precisa corresponder ao conteúdo da imagem.

```bash
java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar train-manifest --accept-experimental-non-commercial-use --train-manifest ml/datasets/co2wounds_v2_train.jsonl --val-manifest ml/datasets/co2wounds_v2_val.jsonl --output-dir ml/outputs/co2wounds_v2_unet --image-size 128 --epochs 8 --scheduler cosine --strict-audit
```

O comando audita as máscaras e bloqueia imagens idênticas em treino e validação. Use `--dry-run`
para gerar apenas `training_plan.json`. Durante o treino, o comando centraliza as imagens com
preenchimento, aplica aumentos ao conjunto de treino, avalia limiares de 0,20 a 0,90 e grava
`history.json` e `final_metrics.json`. O melhor Dice macro determina `best_small_unet.pt`.
Todas as épocas concluídas atualizam `last_small_unet.pt`.

## Retomar um checkpoint `.pt`

Mantenha `last_small_unet.pt` na pasta de saída e repita o comando com `--resume` e um total de
épocas maior que o registrado. Use os mesmos manifestos, tamanho de imagem, canais, tamanho de lote
e semente. O checkpoint fornece a taxa de aprendizado, o AdamW e, quando presente, o período do
scheduler cosseno. Nos checkpoints criados pelo Java, a retomada confere os hashes dos dados e as
opções de ordenação e aumento registradas na primeira execução.

O carregador aceita os arquivos ZIP de estado do `torch.save` no protocolo 2 do treinador Small U-Net.
Lê apenas estruturas de dados e tensores `float32` contíguos de uma lista permitida. Os checkpoints
salvos pelo treinador Java são aceitos por `torch.load(..., weights_only=True)`. Arquivos de modelo
inteiro, TorchScript e checkpoints de outras arquiteturas ficam fora do contrato de retomada.

Os testes sintéticos verificaram a retomada Python → Java → Python com aumento e embaralhamento
desativados e restauraram os momentos, o contador de passos e a taxa do AdamW. Com a versão Java,
a retomada reproduz o treino contínuo mesmo com aumento ativo. A sequência de aumentos e a ordem
dos lotes do Python e do Java são próprias de cada implementação. A comparação com o treino histórico
do CO2Wounds-V2 depende dos dados e pesos de referência autorizados.

## Inferir uma imagem e exportar um checkpoint

Execute a partir da raiz do repositório. Use `--allow-non-commercial-research` com um checkpoint
restrito à pesquisa não comercial, após revisar os termos de uso.

```bash
java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar infer-image --image caminho/imagem.png --model caminho/best_small_unet.pt --output-mask ml/outputs/inference_mask.png --allow-non-commercial-research
java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar export-model --checkpoint caminho/best_small_unet.pt --format onnx --output ml/models/wound_segmentation.onnx --allow-non-commercial-research
java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar export-model --checkpoint caminho/best_small_unet.pt --format torchscript --output ml/models/wound_segmentation.ts --allow-non-commercial-research
```

A inferência mantém as dimensões da imagem original e aceita uma região de interesse com `--roi-mask`.
Use checkpoints com os canais e as dimensões de entrada aceitos pelo treinador Java.
Use PNG para preservar os pixels binários. O JSON da máscara inclui limiar, cobertura, confiança,
entropia, motivo de abstenção e versão do modelo. O JSON e a saída do terminal omitem caminhos de
imagens e máscaras. Use `--output-metadata` para selecionar outro destino e `--device cpu` ou
`--device auto` para a execução em CPU.

A exportação exige um model card legível. O padrão é `ml/model_cards/wound_segmentation.md`. Use
`--model-card` para indicar outro arquivo. Os modelos exportados recebem um tensor RGB `float32` NCHW
com preenchimento e normalização em [0, 1], e devolvem logits no tamanho de entrada do checkpoint.
O ONNX usa opset 17, lote dinâmico, entrada `image` e saída `logits`. O Java só publica o artefato
depois de comparar os logits com os do checkpoint em CPU com lotes sintéticos de uma e duas imagens.
Cada exportação grava o erro absoluto máximo e a proveniência em um JSON ao lado do artefato.
O fluxo é experimental e assistivo.

## Avaliar um modelo por manifesto

Use o mesmo manifesto JSONL do treino para avaliar um checkpoint em CPU.

    java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar evaluate-model --manifest ml/datasets/co2wounds_v2_val.jsonl --model ml/outputs/co2wounds_v2_unet/best_small_unet.pt --output ml/outputs/segmentation_model_metrics.json --allow-non-commercial-research

O comando reaplica o letterbox e a normalização do treinador, calcula métricas por pixel e grava
os agregados micro e macro. O relatório inclui Dice, IoU, precisão, recall, F1, taxa de falsos
positivos, taxa de falsos negativos, average precision e erro esperado de calibração. Caminhos de
imagens e máscaras não são incluídos no relatório. Os resultados são experimentais e exigem revisão
profissional.

## Treinar sobre tensores fixos

O comando de experimentos também aceita lotes já pré-processados.

```bash
java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar --accept-experimental-non-commercial-use entrada.json resultado.json
```

| Campo | Formato |
| --- | --- |
| `base_channels` | Largura do primeiro bloco. Use 1, 2, 4, 8, 16, 24 ou 32. |
| `height`, `width` | Dimensões múltiplas de oito, entre 8 e 512. |
| `seed`, `epochs`, `learning_rate` | Semente, número de épocas e taxa constante de aprendizado. |
| `batches` | Lista ordenada de objetos com `samples`, `images` e `masks`. Use arrays achatados em NCHW. Imagens usam três canais em [0, 1]. Máscaras usam um canal com 0 ou 1. |
| `initial_parameters` | Mapa opcional de nome de parâmetro para array de valores. Use os nomes e a ordem interna dos tensores da arquitetura. |

O resultado contém a perda por época, os pesos finais e o estado experimental. Para comparar
implementações, forneça os mesmos pesos iniciais e a mesma ordem dos lotes.
