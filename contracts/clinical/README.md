# Contratos clínicos canônicos

Esquemas JSON versionados do núcleo clínico, compartilhados entre a API Java, o app web e o mapeamento
FHIR. Diferem de `contracts/heal_plus/`, que guarda mensagens de **fronteira externa** (fechadas, com
`additionalProperties: false`): estes esquemas descrevem o vocabulário interno e toleram campos
aditivos que os consumidores ignoram.

- `clinical-case.schema.json`: paciente, avaliação, plano e resultado (ver `docs/data/clinical-contract.md`).
- `wound-analysis-result.schema.json`: resultado da análise por imagem (ver `docs/api/wound-analysis.md`).
- `examples/`: exemplos sintéticos lidos pelos testes de Java (`ClinicalContractSchemaTest`, que valida o JSON Schema) e do app web.

Regra de versão: mudança aditiva mantém `contract_version`; qualquer outra exige novo arquivo de esquema.
Use somente dados sintéticos nos exemplos.
