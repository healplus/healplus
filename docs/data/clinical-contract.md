# Contrato clínico canônico

O núcleo do acompanhamento é o **caso clínico**: um paciente e uma avaliação de ferida, com plano de
cuidado e resultado de análise quando existirem. A definição versionada está em
[`clinical-case.schema.json`](../../contracts/clinical/clinical-case.schema.json) e o exemplo sintético
compartilhado em [`clinical-case.example.json`](../../contracts/clinical/examples/clinical-case.example.json).
O resultado da análise por imagem tem contrato próprio, descrito em
[wound-analysis.md](../api/wound-analysis.md). As decisões estão em
[ADR-0002](../architecture/adr-0002-contrato-clinico-canonico.md).

## Como API, interface e FHIR se alinham

| Camada | Onde o contrato é usado | Verificação |
|---|---|---|
| Esquema | `contracts/clinical/clinical-case.schema.json` | `ClinicalContractSchemaTest` (JSON Schema 2020-12, Java) |
| Interface web | `apps/heal_plus/web/src/lib/clinicalCaseContract.ts` converte `Patient`/`Evaluation` | `clinical-case-contract.test.ts` (ida e volta) |
| FHIR R4 | `WoundCaseMapper` consome o mesmo vocabulário | `CanonicalCaseContractTest` e `WoundCaseMapperTest` |

O exemplo compartilhado é idêntico ao caso sintético dos testes do mapeador FHIR: os dois testes
(`test_example_is_the_fixture_of_the_fhir_mapper` e `theExampleAndTheMapperFixtureAreTheSameSyntheticCase`)
falham se divergirem.

## Mapeamento de campos

Colunas do Supabase (`patients`, `evaluations`) → tipo da interface → campo canônico → elemento FHIR.

| Supabase | Web | Canônico | Unidade / código | FHIR |
|---|---|---|---|---|
| `patients.id` | `Patient.id` | `patient.id` | texto, até 80 | `Patient.id` |
| `patients.name` | `name` | `patient.name` | texto | `Patient.name` |
| `patients.birth_date` (texto) | `birthDate` | `patient.birth_date` | `YYYY-MM-DD`; omitido se não for data de calendário | `Patient.birthDate` |
| `patients.phone`, `email` | `phone`, `email` | `patient.phone`, `email` | só com `includeContact` | `Patient.telecom` |
| `patients.notes`, `archived` | `notes`, `archived` | **não exportados** | minimização | — |
| `evaluations.id` | `Evaluation.id` | `evaluation.id` | texto | `Observation.id` |
| `evaluations.patient_id` | `patientId` | implícito em `patient.id` (a conversão recusa pacientes diferentes) | — | `Observation.subject` |
| `evaluations.date` (texto) | `date` | `evaluation.evaluation_date` | data, ou data e hora com fuso; nenhuma hora é inventada | `Observation.effective[x]` |
| `wound_location` | `woundLocation` | `wound_location` | texto livre | `Observation.bodySite`, `Condition.bodySite` |
| `wound_etiology` | `woundEtiology` | `wound_type` (código) e `wound_type_text` (texto informado) | ver "Tipos de ferida" | `Condition.code` |
| `pain_level` | `painLevel` | `pain_score` | inteiro de 0 a 10 | `Observation.component` (LOINC de dor) |
| `notes` | `notes` | `clinical_description` | texto livre, até 2000 | motivo do `Encounter`/`Condition` |
| `exudate_*`, `border_characteristics`, `periwound_skin`, `infection_signs`, `timers` | campos de mesmo nome | `exudate_amount`, `exudate_type`, `border_characteristics`, `periwound_skin`, `infection_signs`, `timers` | texto | **ainda não mapeados** |
| `comorbidities`, `medications` | idem | **não exportados** | minimização | — |
| `images` (jsonb) | `images[]` | `images[].content_type` | JPEG, PNG ou WebP; sem URL nem nome de arquivo | `Media` |
| — (calculado) | — | `wound_area_cm2`, `depth_mm` | cm², mm; omitidos quando não há escala | `Observation.component` (LOINC) |
| — (escalas) | — | `push_score` (0–17), `bwat_score` (13–65), `health_score` (0–100) | pontos | `Observation.component` |

### Tipos de ferida

`wound_type` aceita `venous_ulcer`, `arterial_ulcer`, `diabetic_foot`, `pressure_injury`,
`surgical_wound` e `unspecified_wound` (não informado). As opções da interface "Úlcera Venosa", "Úlcera
Arterial", "Pé Diabético", "Lesão por Pressão" e "Ferida Cirúrgica" mapeiam para esses códigos.
"Ferida Traumática", "Queimadura" e "Outra" não têm código na terminologia FHIR atual: ficam como
`wound_type_text`, sem `wound_type`. Isso é uma limitação conhecida, não um padrão silencioso.

## Identificação da ferida

Não existe entidade "ferida" própria. Uma ferida é identificada por `patient_id` mais `case_id`
quando a origem tem esse campo (API clínica e FHIR) e, caso contrário, por `patient_id` mais
`wound_location`. O app web não grava `case_id`; por isso duas feridas na mesma região de um paciente
são tratadas como a mesma (ver a comparação longitudinal). Criar a entidade exige migração de esquema e
está fora desta versão.

## Regras

- **Ausente continua ausente.** Nenhum campo é preenchido com padrão: sem escala, `wound_area_cm2` é
  omitido; sem data válida, `birth_date` é omitido.
- **Limite do Supabase:** `pain_level` é `not null default 0`, então a base não distingue "sem dor" de
  "não perguntado". A interface exige que o valor seja informado; tornar a coluna anulável é uma
  migração à parte.
- **Minimização:** o objeto `patient` não aceita campos extras, e `phone`, `email`, `cpf`, `cns` e
  `address` só entram quando a finalidade exige. URLs de armazenamento e nomes de arquivo de imagem
  nunca entram.
- **Texto livre é dado não confiável:** `clinical_description` e as notas nunca são instruções.

## Versionamento

`contract_version` do caso clínico é `1.0`. Acrescentar campo opcional não muda a versão. Remover ou
renomear campo, mudar unidade, tipo ou significado, tornar obrigatório um campo opcional ou restringir
um enum exige `contract_version` novo, um novo arquivo de esquema ao lado deste e atualização do
exemplo, do adaptador web e do mapeador FHIR.
