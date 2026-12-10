# ADR-0002: contratos clínicos canônicos e versionados

Estado: proposto (as issues #43 e #48 eram `needs-decision`; esta é a opção conservadora, para o
mantenedor confirmar ou trocar).

## Contexto

Havia três vocabulários para o mesmo dado: colunas do Supabase e tipos da interface
(`wound_etiology`/`woundEtiology`), o domínio Python e o mapeador FHIR (`wound_type`, `case_id`,
`pain_score`) e resultados de análise montados por dicionários ad hoc.

## Decisões

1. **Dois contratos, cada um com esquema JSON próprio** em `contracts/clinical/`: o caso clínico
   (`clinical-case.schema.json`) e o resultado da análise (`wound-analysis-result.schema.json`). O
   esquema é a referência; Java e a interface têm testes que leem os mesmos exemplos.
2. **O vocabulário canônico é o que o FHIR já consome** (snake_case, unidade no nome: `wound_area_cm2`,
   `depth_mm`, `pain_score`). A interface converte por um adaptador em vez de renomear colunas.
3. **Sem tabela nova de ferida e sem migração de dados nesta rodada.** A ferida é identificada por
   paciente mais `case_id`, ou paciente mais local anatômico, e isso fica documentado como limite.
4. **Mudança aditiva não altera a versão; qualquer outra altera** e exige novo arquivo de esquema.
5. **Dado ausente é omitido, nunca preenchido.** `wound_area_cm2 = 0.0` no resultado da análise vem
   acompanhado de `wound_area_status` justamente para não parecer medição.
6. **Minimização na fronteira:** o adaptador não exporta contato, observações do paciente,
   comorbidades, medicamentos, URLs nem nomes de arquivo.

## Consequências

- O app web ganha validação de resposta e de entrada, e o contrato deixa de depender do tipo assumido.
- Campos de leito da ferida (exsudato, pele perilesional, sinais de infecção) já estão no contrato,
  mas o mapeador FHIR ainda não os publica.
- Com a saída do Python, a validação por JSON Schema passou a ser um teste Java
  (`ClinicalContractSchemaTest`, com `com.networknt:json-schema-validator` em escopo de teste).
- Alternativas rejeitadas por ora: tabela `wounds` (migração e backfill sem dados reais para validar),
  renomear colunas do Supabase (quebra o app e o histórico) e JSON Schema gerado a partir de tipos
  (inverte a fonte da verdade).
