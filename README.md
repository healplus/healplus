# HEAL+ · REDISUS

Plataforma de apoio ao acompanhamento clínico de feridas: pacientes, avaliações, imagens, evolução,
plano de cuidado e interoperabilidade FHIR R4.

[![CI Web](https://github.com/healplus/healplus/actions/workflows/ci-web.yml/badge.svg)](https://github.com/healplus/healplus/actions/workflows/ci-web.yml)
[![CI Java](https://github.com/healplus/healplus/actions/workflows/ci-java.yml/badge.svg)](https://github.com/healplus/healplus/actions/workflows/ci-java.yml)
[![Licença Apache 2.0](https://img.shields.io/badge/Licen%C3%A7a-Apache%202.0-blue)](LICENSE)

O projeto está em desenvolvimento. Os recursos de IA são apoio à decisão: não substituem avaliação
profissional e não representam validação para uso assistencial em produção.

## Arquitetura

| Parte | Onde | Tecnologias |
| --- | --- | --- |
| Interface web | `apps/heal_plus/web` | React 19, TypeScript, Vite, Tailwind CSS |
| Dados e autenticação | `supabase/` | Supabase Auth, PostgreSQL com RLS, Storage |
| API clínica, worker de ML, FHIR | `services/interop` | Java 21, Spring Boot 4, HAPI FHIR, OpenCV |
| Contratos | `contracts/` | JSON Schema 2020-12 versionado |
| Ferramentas offline | `services/interop/heal-offline-tools` | Java 21, Maven |
| [Segmentação e anotação offline](ml/java-training/README.md) | `ml/java-training` | Java 21, OpenCV, DJL e PyTorch nativo em CPU |
| Outros experimentos e testes de referência | `src/`, `ml/scripts/`, `scripts/`, `tests/` | Python, fora dos serviços clínicos |

## Executar localmente

Requisitos: Node.js 22.22+, JDK 21, Docker e um projeto Supabase.

1. Crie `.env.local` **na raiz do repositório** com as variáveis de [`docs/dev/environment.md`](docs/dev/environment.md). Nenhum arquivo `.env` é versionado.
2. Prepare o banco e os buckets conforme o [guia Supabase](docs/operations/supabase.md).
3. Suba a API clínica (Java, em `127.0.0.1:5000`) e os demais serviços:

   ```bash
   docker compose --env-file services/interop/.env -f docker-compose.interop.yml up --build
   ```

4. Em outro terminal, inicie a interface:

   ```bash
   cd apps/heal_plus/web
   npm ci
   npm run dev
   ```

O healthcheck da API fica em `http://localhost:5000/api/v1/health`.

## Verificar alterações

```bash
node --test "scripts/gates/*.test.mjs"                          # contratos, acesso e evidências
cd apps/heal_plus/web && npm run lint && npm test && npm run build && npm run test:e2e
cd services/interop && mvn -B verify               # inclui a validação dos contratos clínicos
npx supabase test db                               # RLS e migrações
```

## Documentação

- [Configuração do ambiente](docs/dev/setup.md) e [variáveis](docs/dev/environment.md)
- [Serviços Java](services/interop/README.md) e [frontend](apps/heal_plus/web/README.md)
- [Estrutura do repositório](docs/architecture/repository-layout.md) e [arquitetura](docs/architecture/system-architecture.md)
- [Contrato clínico canônico](docs/data/clinical-contract.md) e [análise de feridas](docs/api/wound-analysis.md)
- [Segurança](SECURITY.md) e [privacidade](docs/compliance/LGPD.md)
- [Treino de modelos](ml/README.md)
- [Ferramentas Java para datasets, artefatos e esquema FHIR](services/interop/heal-offline-tools/README.md)

## Contribuir

Consulte as [diretrizes do projeto](AGENTS.md) e o [guia de contribuição](CONTRIBUTING.md). Use apenas
dados sintéticos em testes e exemplos; não inclua prontuários, imagens de pacientes ou credenciais no Git.

Licenciado sob a [Apache License 2.0](LICENSE).
