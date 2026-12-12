# Validação do fluxo guiado em Java

Em 12 de dezembro de 2026, a comparação usou apenas imagens geométricas
sintéticas em CPU. A referência foi o código Python de `6bcbf37`.
O [guia de execução](guided-semisupervised-wound-workflow.md) descreve os comandos.

## Escopo da migração

| Entrada anterior em `ml/scripts` | Comando do JAR | Responsabilidade |
| --- | --- | --- |
| `run_guided_semisupervised_wound.py` | `annotate-guided` | Contornos, progresso, professor, revisão e aluno |
| `continue_guided_semisupervised_wound.py` | `continue-guided` | Nova rodada a partir do professor |
| `train_existing_guided_workspace.py` | `train-guided` | Treino a partir de aprovações existentes |
| `build_combined_guided_workspace.py` | `merge-guided-workspaces` | Deduplicação e importação de aprovações |
| `validate_guided_semisupervised_wound.py` | `validate-guided` | Separação por imagem, treino isolado e métricas |

O editor Swing fica separado da persistência em `GuidedWorkspace` e da
coordenação em `GuidedWorkflow`. O treino e a seleção de sugestões usam
`GuidedTraining` e `GuidedPseudoLabels`. A avaliação usa `GuidedValidation`
e `GuidedValidationMetrics`. A leitura dos pesos e a inferência reutilizam
`SegmentationModel`, `TrainingImages` e `ImageInference`. O módulo Java
utiliza PyTorch nativo via DJL e não chama um interpretador Python.

As bibliotecas Python de anotação, combinação, treino e validação ainda são
referências dos testes ou dependências de um experimento independente com
LRASPP. O classificador EfficientNet, os experimentos das sprints, as
ferramentas auxiliares e os testes Python permanecem fora deste fluxo.

## Comparação local

Foram gerados 12 PNGs RGB de 56 × 48 pixels. Para o índice `i` de 0 a 11, os
canais eram `4*x`, `4*y` e `(x*y+15*i) mod 255`. Os dez primeiros receberam
máscaras circulares com centro em (28, 22) e raio `i+4`. A rede usou entrada
32 × 32, quatro canais de base, lote de duas imagens, semente 42 e uma época
por etapa. O teste da janela abriu uma pasta independente, desenhou um
contorno, aprovou e reabriu a máscara.

- Um professor criado no Python com PyTorch 2.7.1 inicializou o treino Java.
  O PyTorch leu os quatro arquivos Java com `weights_only=True`, carregou
  todos os pesos em modo estrito e executou um passo de AdamW com o estado salvo.
- Os limiares padrão rejeitaram as duas sugestões sintéticas. Para cobrir também
  o caminho de aceitação, uma execução separada usou fundo 0,45, primeiro plano
  0,55 e proporção mínima de pixels confiáveis zero. Foram comparadas as saídas
  Java e Python do mesmo checkpoint nessa execução. Os 5.376 rótulos de pixel
  coincidiram e a fila apresentou as mesmas razões e confianças arredondadas.
  Esses parâmetros servem apenas para o teste.
- A validação separou oito imagens aprovadas para treino e duas para avaliação.
  As duas sem aprovação ficaram somente no conjunto disponível para pseudorrótulos.
  Os identificadores reservados não apareceram na pasta de treino. Com os
  mesmos pesos e a mesma divisão, as duas máscaras de avaliação também
  coincidiram nos 5.376 pixels.

| Métrica sintética | Java e Python | Diferença absoluta |
| --- | ---: | ---: |
| Dice macro | 0,1836733143 | 0 |
| IoU macro | 0,1077700080 | 0 |
| Dice micro | 0,1958742239 | 0 |
| IoU micro | 0,1085701599 | 0 |

Os testes Java cobrem também perda ponderada, gradientes, confiança,
rótulo ignorado, rejeição, retomada, autorização, falhas de escrita e
isolamento das imagens. Os 12 testes Python de referência passaram em
`test_guided_workspace_merge.py`, `test_guided_wound_annotation.py`,
`test_binary_wound_validation.py` e `test_semi_supervised_wound.py`.

Cada linguagem usa seu próprio gerador aleatório nas augmentações,
na ordem dos lotes, na separação das imagens e no bootstrap. A comparação
não estabelece identidade entre treinos independentes ou entre intervalos
de confiança. Não foram usados dados clínicos, pesos históricos ou GPU.
Os números acima não estimam a qualidade do modelo em pacientes.
