# Treino experimental da U-Net em Java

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
Lê apenas estruturas de dados e tensores `float32` contíguos de uma lista permitida. A exportação
gera arquivos aceitos por `torch.load(..., weights_only=True)`. Os formatos de modelo inteiro,
TorchScript e checkpoints de outras arquiteturas ficam fora desse contrato.

Os testes sintéticos verificaram a retomada Python → Java → Python com aumento e embaralhamento
desativados e restauraram os momentos, o contador de passos e a taxa do AdamW. Com a versão Java,
a retomada reproduz o treino contínuo mesmo com aumento ativo. A sequência de aumentos e a ordem
dos lotes do Python e do Java são próprias de cada implementação. A comparação com o treino histórico
do CO2Wounds-V2 depende dos dados e pesos de referência autorizados.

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
