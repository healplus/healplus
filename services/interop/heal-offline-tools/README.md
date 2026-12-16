# Ferramentas offline do Heal+

Compile com JDK 21 e Maven a partir da raiz do repositório.

```bash
mvn -B -ntp -f services/interop/pom.xml -pl heal-offline-tools -am package
java -jar services/interop/heal-offline-tools/target/heal-offline-tools-0.1.0-SNAPSHOT.jar --help
```

Use o mesmo JAR com os comandos abaixo. Os caminhos relativos são interpretados a partir da pasta de execução.

| Comando | Argumentos | Resultado |
| --- | --- | --- |
| `fetch-artifact` | `--uri URI --output ARQUIVO --sha256 HASH` e `--max-bytes N` opcional | Arquivo verificado e promovido atomicamente. O limite padrão é 2 GiB. |
| `audit-classification` | `--root DIR --output JSON --near-duplicate-distance 3`, todos opcionais | Relatório JSON com duplicatas, conflitos e pendências. `--fail-on-cross-label-conflict` retorna 2 se rótulos divergirem para uma imagem idêntica. |
| `verify-yolo-dataset` | `--root DIR`, com `--classes 1` e `--include-test` opcionais | Verifica pares e caixas de detecção em `train`/`val` e, se solicitado, `test`. Imprime contagens em JSON e retorna 2 com impedimentos. |
| `validate-masks` | `--manifest JSONL --min-positive-ratio 0.0005 --max-positive-ratio 0.80`, todos opcionais | JSON na saída padrão. Cada linha do manifesto contém `image`, `mask` e, opcionalmente, um `id` pseudonimizado. Retorna 1 quando encontra falhas. |
| `evaluate-segmentation` | `--ground-truth DIR --predictions DIR` e `--output JSON` opcional | Métricas micro/macro e os 20 piores exemplos. Compara máscaras binárias com o mesmo caminho relativo e conta predições ausentes. |
| `audit-segmentation-dataset` | `--dataset-root DIR`, com `--image-dir images`, `--mask-dir masks`, `--manifest ARQUIVO`, `--taxonomy JSON`, `--output-dir DIR` e `--fail-on-blockers` opcionais | Auditoria de qualidade, pareamento, distribuição de classes, duplicatas e vazamento entre splits. Gera JSON, CSV, Markdown e um gráfico agregado. Retorna 2 com a opção de bloqueio quando encontra impedimentos. |
| `review-segmentation-masks` | `--dataset-root DIR --allow-local-clinical-previews`, com `--manifest ARQUIVO`, `--taxonomy JSON`, `--contact-sheet PNG`, `--review-csv CSV`, `--max-samples 20` e `--alpha 0.45` opcionais | Janela com imagem, máscara colorida e sobreposição. Salva decisões por ID pseudônimo. Use `--contact-sheet` para gerar um mosaico sem abrir a janela. |
| `vendor-fhir-schema` | `--archive ZIP` e `--output JSON`, ambos opcionais | Regenera `heal_plus_redisus/config/fhir-export.schema.json` com as 95 definições usadas na exportação de pesquisa. Sem `--archive`, baixa o ZIP oficial da HL7 e verifica o SHA-256 do esquema antes de gravá-lo. |
| `evaluate-annotation-agreement` | `--dataset-root DIR --manifest ARQUIVO`, com `--taxonomy JSON`, `--output-dir DIR` e `--fail-on-invalid-pairs` opcionais | Matriz de confusão, Dice, IoU e Kappa de Cohen em JSON, CSV e Markdown. Com a opção de bloqueio, retorna 2 quando o relatório contém impedimentos. |
| `create-multiclass-folds` | `--dataset-root DIR --manifest ARQUIVO`, com `--taxonomy JSON`, `--folds 5`, `--seed 42` e `--output-dir DIR` opcionais | Divisão por paciente em JSON e CSV. O CSV conserva as colunas `sample_id,fold` consumidas pelo treino. |
| `setup-dataset-structure` | `--root DIR` e `--no-test` opcionais | Cria a estrutura YOLO e U-Net em `dataset/` por padrão e preserva arquivos de configuração já existentes. |
| `prepare-dataset` | `--images DIR --masks DIR --dataset-name NOME --license TEXTO`, com `--split unsplit` e `--output JSONL` opcionais | Cria um manifesto binário local a partir de pares com o mesmo nome-base e bloqueia nomes-base ambíguos. Informe um conjunto já autorizado e desidentificado. |
| `convert-lutseg-mask` | `--input PNG --output PNG --accept-research-only` | Converte uma máscara tecidual indexada da LUTSeg para a taxonomia experimental Heal+. |
| `prepare-co2wounds-v2` | `--accept-non-commercial-research-license`, com `--root data/external/co2wounds-v2`, `--output-dir ml/datasets`, `--val-ratio 0.20` e `--seed 42` opcionais | Prepara os manifestos locais de treino, validação e teste sem rótulos. Aceita o split oficial e anotações COCO em polígonos. |
| `preprocess-experiment` | `--input DIR`, com `--output DIR`, `--skip-ai` e `--max-images N` opcionais | Gera dez variantes OpenCV, grade comparativa e CSV local. Quando habilitada, a análise usa o analisador Java e identifica sua versão no CSV. |

O verificador YOLO lê apenas os `.txt` pareados e a listagem de arquivos sob a raiz autorizada.
Não decodifica as imagens nem inclui nomes, caminhos ou coordenadas na saída. Para explicitar
amostras negativas, use um `.txt` vazio; pares ausentes e nomes-base ambíguos são impedimentos.
Valida os cinco campos de detecção, IDs de classe e caixas normalizadas. Não verifica conteúdo
visual, duplicatas por conteúdo ou separação por paciente. Use somente dados autorizados.

Os comandos de anotação e divisão aceitam manifestos CSV, JSONL e JSON. Seu padrão de taxonomia é
`ml/configs/tissue_taxonomy_v0.json`. Os relatórios publicam IDs de amostra derivados por hash e totais.
A divisão exige identificadores de paciente e lesão em cada amostra e bloqueia lesões vinculadas a pacientes diferentes.
Máscaras devem usar índices ou canais iguais com valores entre 0 e 255. O índice de exclusão vem da taxonomia.

A auditoria e a revisão aceitam o pareamento por subpasta e nome-base, com os sufixos
`_mask`, `-mask`, `_label` e `-label` nas máscaras. Manifestos aceitam caminhos absolutos ou
relativos ao `--dataset-root`. Os relatórios da auditoria usam os mesmos campos JSON da versão
Python e ficam em `ml/outputs/segmentation_audit` por padrão. Nomes personalizados de split
recebem um identificador derivado por hash.

A revisão abre uma janela Swing com botões acessíveis e atalhos. Use setas ou `N` e `P` para
navegar, `A` para aprovar, `R` para solicitar revisão, `I` para invalidar e `Q` ou `Esc`
para fechar. Cada decisão atualiza atomicamente o `--review-csv`, cujo padrão é
`ml/outputs/mask_review/review_status.csv`. A revisão retoma a primeira amostra pendente da
seleção e permite corrigir decisões existentes. O mosaico PNG inclui imagem, máscara e overlay.
Mantenha-o em armazenamento local autorizado. Os previews são reduzidos para visualização,
e o consentimento explícito é exigido tanto para a janela quanto para o mosaico.

O nome-base e os caminhos locais integram o manifesto binário produzido por `prepare-dataset`. Use nomes
pseudonimizados, mantenha o manifesto em armazenamento autorizado e informe explicitamente os termos de uso.

O `prepare-co2wounds-v2` mantém imagens idênticas em um único split pela união das regiões anotadas nas
máscaras. Grupos repetidos em treino e validação ficam na validação. O cartão local registra a
sobreposição exata com o teste sem rótulos. Use `--val-ratio` e `--seed` para controlar a divisão
quando a entrada usar o layout COCO.

`audit-classification` e `evaluate-segmentation` exibem apenas contagens ou métricas agregadas no terminal.
Os relatórios completos usam caminhos relativos com separador `/` e devem ficar em armazenamento local
autorizado. Use somente dados sintéticos ou autorizados e desidentificados.

A leitura de imagens aceita JPEG, PNG, BMP e TIFF, com WebP estático na auditoria de classificação.
Cada imagem pode ter até 40 megapixels e 16.384 pixels por lado. O dHash usa luminância e Lanczos.
Na avaliação, a máscara indexada é redimensionada pelo vizinho mais próximo, e a máscara contínua por
interpolação bicúbica em escala de cinza. Decodificadores e arredondamentos podem produzir diferenças
nas bordas ao comparar resultados com execuções históricas de Pillow.

## Converter uma máscara tecidual da LUTSeg para pesquisa

Use **somente** os PNGs indexados de `Masks/` da
[LUTSeg (CC BY 4.0)](https://huggingface.co/datasets/ksanchez84/LUTSeg/blob/main/README.md),
não `Masks_RGB/` ou `Wound_Masks/`. Preserve a atribuição ao dataset e aos seus autores.
O utilitário não baixa arquivos, não processa fotos e não sobrescreve máscaras.

```bash
java -jar services/interop/heal-offline-tools/target/heal-offline-tools-0.1.0-SNAPSHOT.jar convert-lutseg-mask --input MASCARA_LUTSEG.png --output NOVA_MASCARA.png --accept-research-only
```

| ID LUTSeg | Rótulo original | ID experimental Heal+ |
| --- | --- | --- |
| 0 | Fundo | 0 (fundo) |
| 1 | Tecido epitelial | 255 (ignorar; classe adiada) |
| 2 | Esfacelo | 2 (esfacelo/fibrina) |
| 3 | Granulação | 1 (granulação) |
| 4 | Tecido necrótico | 3 (necrose/escara) |
| 5 | Outros tecidos | 255 (ignorar; sem correspondência definida) |

O mapeamento conserva as dimensões e rejeita valores desconhecidos. As aproximações entre
categorias são escolhas de pesquisa, não equivalências clínicas validadas: os rótulos de
origem não permitem inferir fibrina ou escara como categorias individuais. O comando
imprime apenas contagens agregadas; não altera a taxonomia, não aprova a base e não libera
o treino multiclasse. Antes de avaliar, preserve as partições por paciente da LUTSeg.
Não use CO2Wounds ou CO2Wounds-V2 como teste externo sem confirmar ausência de sobreposição.
