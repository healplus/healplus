# Estrutura do repositório

## Estrutura canônica

```text
healplus/
├── apps/
│   └── heal_plus/
│       └── web/                 # app React/Vite (Supabase direto + API clínica)
├── services/
│   └── interop/                 # Java: API clínica, worker de ML, FHIR, gateway, jobs
├── contracts/
│   ├── clinical/                # contratos clínicos canônicos (JSON Schema)
│   └── heal_plus/               # contratos de fronteira com o cluster
├── supabase/                    # migrações e testes pgTAP
├── scripts/
│   └── gates/                   # verificações do repositório (Node)
├── ml/java-training/            # segmentação, anotação e treino offline em Java
├── ml/scripts/, src/, tests/    # experimentos e referências Python
├── heal_plus_redisus/           # experimentos das sprints 1 e 2 (Python)
└── docs/
```

## Decisões

- `apps/heal_plus/web` é a única aplicação de interface do produto Heal+.
- Todo o runtime de servidor é Java, em `services/interop`. A antiga API Flask, o domínio em
  `packages/`, o banco SQLite local, o painel legado e os entrypoints Python da raiz foram removidos;
  o histórico do Git os preserva.
- O preparo de datasets fica em `heal-offline-tools`. O módulo `ml/java-training` reutiliza
  a leitura de imagens desse módulo e concentra treino, avaliação, inferência e exportação.
  [A anotação local e o treino guiado](../research/guided-semisupervised-wound-workflow.md)
  usam o mesmo JAR. Nenhum serviço clínico depende do editor ou do treinador.
- Python permanece nos experimentos independentes, como LRASPP com MobileNet, nos
  utilitários de pesquisa e nas referências dos testes. A implantação de um modelo
  continua separada do treino e exige a verificação do artefato pelo worker.
- O código de Dermasus, Rede Viva, Twin, Takere, Integration Service e RNDS Dispatcher não pertence a
  este repositório. A integração acontece por contratos versionados, nunca por imports diretos.

## Mapeamento da migração

| Caminho anterior | Caminho atual |
|---|---|
| `apps/heal_plus/api/` (Flask) | `services/interop/heal-clinical-api/` |
| `src/interoperability/fhir_r4/` | `services/interop/heal-clinical-mapping/` e `heal-fhir-core/` |
| `src/analysis_intake/`, `src/image_quality/` | `services/interop/heal-ml-worker/` e `heal-interop-gateway/` |
| analisador clínico Python | `services/interop/heal-wound-analyzer/` |
| `scripts/validate_*.py`, testes de contrato em Python | `scripts/gates/` (Node) e `ClinicalContractSchemaTest` (Java) |
| `web/redisus-frontend/` | `apps/heal_plus/web/` |
