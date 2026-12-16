# HEAL+ Wound Analysis API

O recurso canônico de análise é `POST /api/v1/wound-analyses`. Ele aceita uma
imagem com ou sem `patient_id`/`evaluation_id`, persiste o resultado e permite
consulta posterior por `analysis_id`.

## Endpoints

- `POST /api/v1/wound-analyses` cria uma análise e responde `201 Created`.
- `GET /api/v1/wound-analyses/{analysis_id}` consulta o recurso persistido.
- `GET /api/v1/wound-analyses/capabilities` descreve runtime, entradas, saídas,
  limitações e referências metodológicas.
- `POST /api/v1/analyze` é legado. Não tem análise própria: executa o mesmo
  pipeline, contrato e persistência de `POST /wound-analyses`, responde `200` e
  anuncia o sucessor com `Deprecation: true` e `Link: </api/v1/wound-analyses>; rel="successor-version"`.

O contrato OpenAPI completo está em [openapi.yaml](./openapi.yaml).

## Exemplo local

Com `CLINICAL_API_REQUIRE_AUTH=0` apenas no ambiente local:

```powershell
curl.exe -X POST http://127.0.0.1:5000/api/v1/wound-analyses `
  -H "Idempotency-Key: heal-local-00000001" `
  -F "image=@C:\caminho\ferida.png"
```

Em ambiente autenticado, adicione `Authorization: Bearer <supabase-jwt>`. Para
vincular o resultado, envie `patient_id` ou `evaluation_id` como campos multipart.
Quando `evaluation_id` é informado, a API deriva e valida o paciente associado.

## Idempotência e rastreabilidade

`Idempotency-Key` aceita de 8 a 128 caracteres seguros. Repetir a mesma chave com
o mesmo conteúdo retorna `200` e `X-Idempotent-Replay: true`. Reutilizá-la com
imagem, ROI ou contexto diferente retorna `409`. Toda resposta contém
`X-Request-ID`; erros usam `application/problem+json` conforme RFC 9457.

Cada resultado informa o modo de execução, componentes disponíveis, avisos,
hash SHA-256 da entrada, versão do contrato e versão do motor. O endpoint canônico
não usa um modelo generativo como substituto silencioso do analisador clínico.

## Uso clínico

O resultado é apoio à decisão e requer revisão de profissional habilitado. A API
expõe limitações de imagem, escala e inferência em cada recurso. Fotografia isolada
não confirma etiologia nem define conduta, e área em pixels não equivale a cm² sem
uma referência física calibrada.

## Delimitação automática (API 1.1.0)

A região automática é uma sugestão geométrica do detector, não um diagnóstico.
Sem candidatos, a API registra a tentativa com HTTP 201 e `is_valid_wound=false`,
sem mapa, imagem derivada, região automática ou percentuais de tecido. A resposta
orienta solicitar uma seleção manual confirmada ou uma nova fotografia. No worker,
a mesma condição rejeita a tarefa com `automatic_roi_unavailable`. Uma seleção
manual fornecida que fique vazia não autoriza trocar para o detector automático.
Se nenhuma classe de tecido tiver pixels atribuídos, o analisador retorna
`no_classified_tissue` e solicita revisão, sem indicar um tecido predominante.
Consumidores devem verificar `is_valid_wound` antes de exibir quaisquer indicadores
de risco, prazo ou área: campos de compatibilidade em uma rejeição não são avaliações.

## Contrato do resultado (`AnalysisResult`)

O esquema de referência é
[`wound-analysis-result.schema.json`](../../contracts/clinical/wound-analysis-result.schema.json) e o
exemplo sintético compartilhado é
[`wound-analysis-result.example.json`](../../contracts/clinical/examples/wound-analysis-result.example.json).
A API Java, o teste de esquema (`ClinicalContractSchemaTest`, em `heal-clinical-mapping`) e o app web
(`apps/heal_plus/web/src/lib/woundAnalysisContract.ts`) leem os mesmos arquivos: o teste Java compara a
estrutura de um resultado real com o exemplo, e o teste web valida o exemplo com o esquema Zod.

### Campos

| Grupo | Campos | Obrigatório | Observação |
|---|---|---|---|
| Identidade | `resource_type`, `api_version`, `contract_version`, `analysis_id`, `status`, `generated_at`, `model_version` | sim | `generated_at` em UTC, ISO 8601 |
| Contexto | `subject.patient_id`, `subject.evaluation_id` | sim (podem ser `null`) | derivados e validados no servidor |
| Execução | `execution.mode`, `degraded`, `component_status`, `fallback_reason_codes`, `warnings` | sim | ver "Incerteza e contingência" |
| Segurança | `safety.decision_support_only`, `clinician_review_required`, `limitations` | sim | os dois indicadores são sempre `true` |
| Imagem | `is_valid_wound`, `rejection_reason`, `wound_area_px`, `metadata.image_*` | sim | pixels após aplicar a orientação EXIF; o nome do arquivo não é devolvido |
| Tecidos | `tissues[]`, `inference.tissue_percentages` | sim | percentuais de 0 a 100 da área classificada; vazio quando a imagem é rejeitada |
| Inferência | `inference.etiology`, `confidence`, `wound_area_cm2`, `fallback_used`, `needs_expert_review` | sim | ver abaixo |
| Interpretação | `interpretation.risk_level`, `priority`, `follow_up_days`, `requires_expert_review`, `recommendations` | sim | `follow_up_days` em dias |
| Região | `roi`, `rois[]`, `metadata.roi_count` | não | até 10 regiões manuais confirmadas |
| Imagens derivadas | `visuals.detection`, `segmentation`, `combined`, `attention` | sim (podem ser `null`) | somente `data:image/jpeg` ou `data:image/png` |

### Incerteza e contingência

- `execution.mode = deterministic_fallback` significa que só heurísticas de cor e textura
  participaram. Esse modo **sempre** vem com `degraded = true`, ao menos um
  `fallback_reason_codes` e ao menos um aviso, e nunca é equivalente a um resultado
  `model_assisted`.
- `inference.confidence` é a probabilidade de um modelo aprendido. Com
  `confidence_status = unavailable_no_learned_model`, `0.0` é um valor reservado, não "0% de certeza".
- `inference.wound_area_cm2 = 0.0` com `wound_area_status = unavailable_no_scale` significa **não
  medida**: a fotografia não tem escala física. Nunca interprete como ferida de área zero.
- `inference.fallback_used = true` exige `needs_expert_review = true`.
- Nenhum campo é diagnóstico: `etiology = UNSPECIFIED_WOUND` indica que a API não infere etiologia.

### Versionamento

`contract_version` tem fonte única: `WoundAnalysisContract.CONTRACT_VERSION` (Java) e a `const` do
esquema precisam coincidir, e o teste de esquema falha se divergirem. `model_version` identifica o motor (`fallback-clinical-v1` = sem modelo
aprendido).

- **Compatível, mesma versão:** acrescentar campo opcional ou valor de campo aberto. Consumidores
  devem ignorar campos desconhecidos.
- **Incompatível, nova versão:** remover ou renomear campo, mudar unidade ou significado, tornar
  obrigatório um campo opcional ou restringir um enum. Crie um novo arquivo de esquema ao lado deste,
  novo exemplo e atualize os pontos acima.
