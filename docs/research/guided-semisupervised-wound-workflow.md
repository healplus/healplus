# Anotação local e treino semissupervisionado em Java

O fluxo binário separa ferida e fundo para pesquisa. Exige autorização para o uso
local das imagens. Imagens normalizadas, máscaras, prévias e pesos continuam
sensíveis mesmo sem EXIF. Guarde a pasta de trabalho fora do Git, com acesso
restrito. A execução é local, em CPU, sem um processo Python.

## Iniciar e retomar

[Compile o JAR com Java 21](../../ml/java-training/README.md). Na raiz do projeto,
execute no PowerShell o comando abaixo. Use uma pasta de trabalho separada da
origem. Para escolher a origem em uma janela, omita `-Images` no primeiro uso.

```powershell
.\scripts\run_wound_annotation.ps1 -Images "C:\dados\imagens" -Workspace "C:\dados\revisao" -TargetHuman 100 -ConfirmAuthorizedData
```

O argumento `-AnnotationOnly` encerra a sessão antes do treino. O argumento
`-ConfirmAuthorizedData` registra a decisão de quem executa o comando de usar
dados autorizados nesta sessão. A equipe deve verificar a autorização previamente.

Os comandos abaixo usam caminhos ilustrativos relativos à raiz. Defina `jar`
no terminal Bash ou use `$jar = 'ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar'`
no PowerShell e passe `'-Dai.djl.offline=true'` entre aspas.

```bash
jar=ml/java-training/target/heal-java-training-0.1.0-SNAPSHOT.jar
java -Dai.djl.offline=true -jar "$jar" annotate-guided --images IMAGENS --workspace REVISAO --target-human 100 --confirm-authorized-data
java -Dai.djl.offline=true -jar "$jar" continue-guided --workspace REVISAO --review-count 20 --confirm-authorized-data
java -Dai.djl.offline=true -jar "$jar" merge-guided-workspaces --image-group grupo_a=IMAGENS --image-group grupo_b=OUTRAS --reviewed-workspace REVISAO --output COMBINADO --confirm-authorized-data
java -Dai.djl.offline=true -jar "$jar" train-guided --workspace COMBINADO --epochs 15 --confirm-authorized-data
java -Dai.djl.offline=true -jar "$jar" validate-guided --source-workspace COMBINADO --output VALIDACAO --validation-fraction 0.2 --confirm-authorized-data
```

| Comando | Quando usar |
| --- | --- |
| `annotate-guided` | Abrir ou retomar a anotação. Após atingir a meta, treinar o professor e revisar sugestões. Use `--annotation-only` para parar antes do treino. |
| `continue-guided` | Usar `checkpoints/teacher_last.pt` para gerar sugestões e iniciar uma nova etapa do aluno. Use `--review-count 0` quando a revisão já estiver pronta. |
| `merge-guided-workspaces` | Reunir imagens por SHA-256, importar aprovações e recusar máscaras conflitantes. Use rótulos de origem sem dados pessoais e uma saída vazia. |
| `train-guided` | Treinar sem interface sobre aprovações existentes. Para iniciar pelos pesos de outra etapa, informe `--initial-checkpoint ARQUIVO.pt`. |
| `validate-guided` | Reservar imagens aprovadas por origem e cobertura, treinar do zero e avaliar em uma pasta separada e vazia. |

Reabra um progresso anterior com `--workspace`. Em bases Python com normalização
parcial, informe também `--images` com a pasta original completa. Preserve uma
cópia de segurança antes de iniciar outra rodada. A retomada guiada reutiliza
anotações e pesos e inicia um novo otimizador. Cada etapa atualiza seu próprio
checkpoint. Use parâmetros compatíveis com os pesos, em especial
`--base-channels` e `--image-size`. Consulte `--help` em cada comando.

## Revisar a máscara

Na primeira coluna, arraste o ponteiro para fechar um contorno. Pelo teclado,
mova o cursor com as setas, use Shift para passos maiores, Espaço para marcar os
vértices e Enter para fechar. Confira a máscara e a sobreposição ao lado.

| Tecla | Ação |
| --- | --- |
| Insert ou E | Adicionar ou apagar uma região |
| Ctrl+Z ou Delete | Desfazer ou limpar |
| A | Aprovar e avançar |
| N ou Alt+Direita | Salvar como pendente e avançar |
| Alt+Esquerda | Voltar à amostra anterior |
| Esc ou Q | Sair sem aprovar a edição em curso |

Aprovações exigem cobertura de 0,05% a 95% da imagem. O fechamento antes da
meta mantém o progresso já salvo e interrompe a etapa. Uma sugestão aprovada
recebe a proveniência `human_reviewed_pseudo`.

## Treino e limites

O professor usa somente máscaras humanas aprovadas. Com os padrões do comando,
o modelo marca valores até 0,10 como fundo e a partir de 0,90 como ferida.
O valor 255 nas máscaras automáticas representa incerteza e fica fora da BCE
e da Dice. Uma máscara automática precisa de pelo menos 70% de pixels confiáveis
e de cobertura admissível. As sugestões geradas apenas para revisão continuam
fora do treino até aprovação. O aluno pondera máscaras humanas com 1,0 e
pseudorrótulos elegíveis com 0,30. Ambos usam AdamW, clipping e taxa cossenoidal.

O progresso fica em `annotation_progress.json`. O diretório contém
`normalized_images/`, `human_masks/`, `pseudo_masks/` e `checkpoints/`.
Confira `augmentation_preview_20.png`, `pseudo_label_review_queue.csv`,
`pseudo_label_summary.json` e `semi_supervised_pipeline_report.json` após o treino.

A validação grava `holdout_split.json` e `validation_report.json`. As imagens
reservadas ficam fora do treino e da geração de pseudorrótulos. A separação
por imagem pode incluir a mesma pessoa ou lesão nos dois grupos. Para avaliar
generalização, use identificadores pseudonimizados e grupos independentes.
Resultados sintéticos e perda de treino não estabelecem desempenho clínico.

Veja a [comparação com a implementação Python](java-guided-validation.md)
para os resultados sintéticos e os limites da equivalência verificada.
