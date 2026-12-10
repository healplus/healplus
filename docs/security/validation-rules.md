# Validation Rules

## `POST /api/v1/evaluations`

Campos aceitos:

- `patient_id`
- `case_id`
- `evaluation_date`
- `wound_type`
- `wound_location`
- `clinical_description`
- `push_score`
- `braden_score`
- `bwat_score`
- `pain_score`
- `wound_area_cm2`
- `depth_mm`
- `tissue_composition`
- `timers_payload`

Campos bloqueados:

- `id`
- `created_at`
- `updated_at`
- `professional`
- `professional_name` vindo do cliente
- `generated_by`
- `status`
- `metadata` arbitrário

## `POST /api/v1/evaluations/<evaluation_id>/images`

Form fields aceitos:

- `image`
- `imageRole`

Regras:

- extensões suportadas: `.jpg`, `.png`, `.webp`
- MIME declarado deve bater com o conteúdo
- imagem deve ser válida após `Pillow.verify()`
- tamanho máximo e megapixels são controlados por env
- qualquer campo extra retorna `400`

## `POST /api/v1/reports/generate`

Campos aceitos:

- `patient_id`
- `case_id`
- `report_type`

Campos bloqueados:

- `professional`
- `generated_by`
- `id`

## `POST /api/v1/ai-chat`

Campos aceitos:

- `message`
- `conversation_id`
- `context.patient_id`

Regras:

- `context.patient_id` só é processado após checagem de acesso
- o backend não injeta prontuário bruto no prompt por padrão
- `conversation_id` deve pertencer ao mesmo usuário, salvo admin

## `POST /api/v1/wound-analyses` (e `POST /api/v1/analyze`, legado)

Só `multipart/form-data`. Qualquer outro tipo retorna `400 missing_image`.

Campos aceitos: `image` (arquivo), `patient_id`, `evaluation_id`, `roi_payload`. Qualquer outro campo
de texto ou de arquivo retorna `400`.

Regras:

- `image`: JPEG, PNG ou WebP; o tipo declarado e a extensão precisam bater com os bytes; arquivo vazio,
  corrompido ou de outro formato retorna `415`; excesso de bytes ou de megapixels retorna `413` antes de
  decodificar. A orientação EXIF é aplicada e os metadados são descartados.
- `patient_id` e `evaluation_id`: UUID, até 80 caracteres. Paciente ou avaliação de outra pessoa retorna
  `404`; `patient_id` que não corresponde à avaliação retorna `409 clinical_context_conflict`. Com
  `evaluation_id`, o paciente é derivado da avaliação.
- `roi_payload`: JSON de até 1 MB, de 1 a 10 regiões, todas confirmadas e com as dimensões da imagem
  enviada (`422` caso contrário). O conteúdo recusado não é devolvido na mensagem.
- `Idempotency-Key`: 8 a 128 caracteres `[A-Za-z0-9._:-]`.
- O nome do arquivo enviado não é devolvido nem guardado; entradas recusadas não vão para logs.

## Entradas do app web (validadas antes de gravar no Supabase)

| Campo | Regra |
|---|---|
| `date` da avaliação | data de calendário `aaaa-mm-dd`, não futura (compara com o dia local) |
| `painLevel` | inteiro de 0 a 10; campo vazio, texto ou decimal é recusado e **nunca** vira 0 |
| `woundLocation`, `woundEtiology`, exsudato, bordas, pele perilesional | obrigatórios, sem inferir valor |
| `notes`, notas de TIMERS | até 2000 e 600 caracteres |
| `infectionSigns`, `comorbidities`, `medications` | até 30 itens de até 120 caracteres, sem item vazio |
| `birthDate` do paciente | data de calendário, não futura, a partir de 1900-01-01 |
| imagem | JPEG, PNG ou WebP; arquivo vazio é recusado; os primeiros bytes precisam confirmar o formato declarado; limite de tamanho por `VITE_MAX_IMAGE_UPLOAD_MB` |

As mensagens de erro dizem o que corrigir e não repetem o valor digitado. A cobertura está em
`clinical-input-validation.test.ts`.
