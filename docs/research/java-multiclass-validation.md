# Migração do treino multiclasse e das augmentações para Java

Validação sintética em 11 de dezembro de 2026. Os comandos
`train-multiclass` e `preview-multiclass-augmentations` substituem os scripts
`ml/scripts/train_multiclass_unet.py` e `ml/scripts/preview_multiclass_augmentations.py`.
O helper `src/training/multiclass_baseline.py` continua disponível aos experimentos
Python que ainda o importam. Esta etapa reduz de 157 para 155 os arquivos Python
versionados.

## Contratos verificados

| Verificação | Evidência sintética |
| --- | --- |
| U-Net multiclasse | Mesmos quatro estágios, GroupNorm, ReLU, upsampling bilinear e nomes dos parâmetros. Comparação de todos os logits e de gradientes selecionados contra PyTorch 2.7.1 CPU. Tolerâncias absolutas de 1e-4 e 2e-4, respectivamente. |
| Perdas | Valores e todos os gradientes dos logits para `cross_entropy_dice`, `focal_dice` e `focal_tversky`, incluindo pesos de classe e pixels 255. Tolerância absoluta de 2e-6. Lote inteiramente ignorado devolve zero. |
| AdamW | Um passo com os mesmos parâmetros, gradientes, taxa e weight decay do PyTorch. Valores selecionados de cada tensor comparados com tolerância de 2e-6. |
| Retomada | Treino Java de três épocas, interrupção após a primeira e retomada com o mesmo horizonte do scheduler. Todos os pesos e momentos do AdamW são idênticos aos da execução contínua, com augmentações ativas. |
| Augmentações | Mesmos sorteios controlados para flips, rotação, contraste, brilho e saturação. OpenCV 4.9.0 nas duas linguagens, máscaras exatas e diferença RGB máxima permitida de um nível. Letterbox testado com redução e ampliação. |
| Governança e folds | Bloqueios de taxonomia provisória, cobertura incompleta ou repetida, paciente ou lesão em folds diferentes e duplicatas entre folds. |
| Preview | Consentimento exigido, 20 variações, cor do rótulo ignorado, rejeição de rótulos desconhecidos e preservação de imagens, máscaras, manifesto e taxonomia quando uma saída coincide com uma entrada. |

As fixtures numéricas versionadas em `ml/java-training/src/test/resources` foram
obtidas da implementação Python preservada. A comparação de augmentações foi
fixada no OpenCV 4.9.0 para coincidir com a dependência Java. Uma comparação inicial
com outra versão do OpenCV apresentou diferenças RGB maiores e não foi usada como
critério de equivalência.

## Execuções locais

```bash
mvn -B -ntp -f services/interop/pom.xml -pl heal-offline-tools -am verify
mvn -B -ntp -f services/interop/pom.xml -pl heal-offline-tools -am -DskipTests install
mvn -B -ntp -f ml/java-training/pom.xml -Dai.djl.offline=true clean verify
python -m pytest tests/test_multiclass_baseline.py -q
python -m ruff check src ml scripts tests retrain.py
python -m compileall -q src ml scripts tests retrain.py
```

Foram aprovados 32 testes do módulo de treino, 31 do módulo offline, 46 do
analisador e cinco da referência Python. Ruff e compilação Python passaram.
O JAR empacotado também executou duas épocas com três imagens sintéticas RGB,
quatro classes, pixels ignorados e geração de uma grade de 20 variações.
O checkpoint resultante foi aceito por `torch.load(weights_only=True)`, carregado
estritamente no modelo Python original e usado em mais um backward e passo AdamW
com os momentos restaurados, mantendo parâmetros finitos.
Os datasets, checkpoints e previews de execução ficaram em armazenamento
temporário local, fora do repositório.

## Limites

O comando multiclasse executa em CPU e float32. CUDA e precisão mista continuam
fora desta etapa. A semente Java produz uma sequência própria de augmentações e
embaralhamento, diferente da NumPy. A equivalência numérica usa entradas e pesos
fixos; não implica igualdade de trajetórias aleatórias entre linguagens.

A retomada Java verifica hashes dos dados e da taxonomia, agrupamentos, opções,
estado do modelo, AdamW e scheduler. Ela exige checkpoints produzidos por este
treinador e o total de épocas original. Checkpoints multiclasse antigos do Python
não contêm todos esses metadados de identidade. O comando de treino binário mantém
seu contrato anterior de retomada.

A taxonomia oficial permanece provisória. Apenas as cópias sintéticas temporárias
usadas nos testes declaram aprovação para exercitar os bloqueios e o treino.
Não houve validação com dados clínicos, pesos históricos ou resultados do
CO2Wounds-V2, nem evidência de desempenho clínico.
