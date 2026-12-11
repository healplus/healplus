# Treino experimental da U-Net em Java

O módulo executa o modelo `small_unet_gn_v2` em CPU com Java 21, DJL e PyTorch 2.7.1 nativo.
Usa a mesma topologia, a perda média de entropia cruzada binária e Dice e o passo do AdamW do
treinador Python. O módulo fica fora dos serviços assistenciais.

```bash
mvn -B -ntp -f ml/java-training/pom.xml -Dai.djl.offline=true verify
java -Dai.djl.offline=true -jar ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar --accept-experimental-non-commercial-use entrada.json resultado.json
```

O Maven empacota as bibliotecas CPU para Windows x86‑64, Linux x86‑64, Linux ARM64 e macOS ARM64.
O comando recebe tensores pré-processados. Mantenha o JSON de entrada e os parâmetros gerados em
armazenamento autorizado, fora do Git. Use somente dados sintéticos ou dados autorizados para pesquisa.

| Campo | Formato |
| --- | --- |
| `base_channels` | Largura do primeiro bloco. Use 1, 2, 4, 8, 16, 24 ou 32. |
| `height`, `width` | Dimensões múltiplas de oito, entre 8 e 512. |
| `seed`, `epochs`, `learning_rate` | Semente, número de épocas e taxa constante de aprendizado. |
| `batches` | Lista ordenada de objetos com `samples`, `images` e `masks`. Use arrays achatados em NCHW. Imagens usam três canais em [0, 1]. Máscaras usam um canal com 0 ou 1. |
| `initial_parameters` | Mapa opcional de nome de parâmetro para array de valores. Use os nomes e a ordem interna dos tensores da arquitetura. |

O resultado contém a perda por época, os pesos finais e o estado experimental. Para reproduzir uma
comparação, forneça os mesmos pesos iniciais e a mesma ordem dos lotes às duas implementações.
O teste automatizado usa tensores sintéticos e valores de referência do treinador Python.

A preparação de imagens, as augmentations, a auditoria de splits, a calibração de limiar,
os checkpoints `.pt` com estado do otimizador, a exportação e a comparação com os resultados
históricos do CO2Wounds‑V2 ainda pertencem ao fluxo por manifesto. Os testes sintéticos verificam
a equivalência numérica do treino com tensores fixos. A equivalência sobre o dataset histórico
permanece pendente.
