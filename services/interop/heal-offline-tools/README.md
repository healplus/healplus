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
| `validate-masks` | `--manifest JSONL --min-positive-ratio 0.0005 --max-positive-ratio 0.80`, todos opcionais | JSON na saída padrão. Cada linha do manifesto contém `image`, `mask` e, opcionalmente, um `id` pseudonimizado. Retorna 1 quando encontra falhas. |
| `evaluate-segmentation` | `--ground-truth DIR --predictions DIR` e `--output JSON` opcional | Métricas micro/macro e os 20 piores exemplos. Compara máscaras binárias com o mesmo caminho relativo e conta predições ausentes. |
| `vendor-fhir-schema` | `--archive ZIP` e `--output JSON`, ambos opcionais | Regenera `heal_plus_redisus/config/fhir-export.schema.json` com as 95 definições usadas na exportação de pesquisa. Sem `--archive`, baixa o ZIP oficial da HL7 e verifica o SHA-256 do esquema antes de gravá-lo. |

`audit-classification` e `evaluate-segmentation` exibem apenas contagens ou métricas agregadas no terminal.
Os relatórios completos usam caminhos relativos com separador `/` e devem ficar em armazenamento local
autorizado. Use somente dados sintéticos ou autorizados e desidentificados.

A leitura de imagens aceita JPEG, PNG, BMP e TIFF, com WebP estático na auditoria de classificação.
Cada imagem pode ter até 40 megapixels e 16.384 pixels por lado. O dHash usa luminância e Lanczos.
Na avaliação, a máscara indexada é redimensionada pelo vizinho mais próximo, e a máscara contínua por
interpolação bicúbica em escala de cinza. Decodificadores e arredondamentos podem produzir diferenças
nas bordas ao comparar resultados com execuções históricas de Pillow.
