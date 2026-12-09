# ADR 0001: interoperabilidade em Java com HAPI FHIR JPA

- **Status:** proposta, implementada em `services/interop`. Ainda falta validação com os parceiros.
- **Data:** 2026-12-05
- **Escopo:** gateway de interoperabilidade, servidor FHIR R4, barramento de eventos, auditoria e exportação (C-01 a C-12, I-01 a I-06).

## Contexto

A camada de interoperabilidade estava em FastAPI. Validação FHIR, idempotência, fila, publicação, auditoria e regras de acesso eram escritas e mantidas à mão em Python. A revisão técnica da equipe concluiu que esse caminho cria muito trabalho para criar processos e para verificá-los.

Ponto importante: FastAPI é apenas um framework HTTP e não é uma biblioteca FHIR. Toda semântica FHIR (persistência versionada, busca, validação por perfil, `$export`, transações, `If-Match`) precisava ser reimplementada.

O HAPI FHIR JPA Server, em Java, já traz essas capacidades prontas, testadas e mantidas pela comunidade:

- servidor R4 completo com persistência versionada em Postgres;
- busca, histórico, transações e ETags;
- carga de Implementation Guides em pacotes NPM;
- validação de perfis na escrita;
- Bulk Data `$export`;
- pontos de extensão (interceptors) para autorização e políticas.

## Decisão

1. **Fonte da verdade clínica:** HAPI FHIR JPA Server Starter 9.0.0 (`hapiproject/hapi:v9.0.0-1`) sobre Postgres, acessível apenas pela rede interna. As regras do Heal+ ficam em interceptors próprios (`heal-fhir-server-extensions`):
   - autorização por papel de serviço;
   - resultados de ML sempre preliminares;
   - outbox transacional.
2. **Gateway de interoperabilidade:** é a única porta externa, em Spring Boot 4 (`heal-interop-gateway`). Ele concentra:
   - SMART App Launch e Consent;
   - validação do IG antes de encaminhar;
   - minimização de busca e reescrita de URLs;
   - auditoria encadeada.

   O gateway não guarda cópia de dados clínicos.
3. **Domínio compartilhado e testável sem infraestrutura:** fica em `heal-fhir-core` (perfis, papéis, política de status, pseudonimização).
4. **Jobs internos:** ficam em `heal-internal-jobs`. Fazem o relay do outbox para o Kafka, a exportação pseudonimizada (I-06) e a exportação/publicação do caso clínico de feridas para o núcleo clínico (I-01).
6. **Mapeamento do caso clínico em Java.** O mapeamento do caso de ferida para FHIR R4 (antes `RedisusFHIRMapper`, `ClinicalCaseFHIRExportService` e `FHIRPublicationService` em Python) passa a ser `heal-clinical-mapping`. Os perfis `redisus-*` que os bundles declaram foram publicados no IG 0.2.0, e o mesmo validador HAPI do gateway verifica os bundles nos testes.
5. **Python continua onde é mais forte, nos modelos de imagem.** O worker de ML (`src/analysis_intake/fhir_store_worker.py`) lê `Task` do servidor FHIR com o token `ml-platform` e grava somente resultados preliminares. O porte Java do worker (`services/interop/heal-ml-worker`) já cobre a reserva da `Task`, a custódia das imagens, a heurística de qualidade, o analisador clínico (`heal-wound-analyzer`, paridade testada estágio a estágio) e o bundle de resultados. Ele fica desligado por padrão e substitui o worker Python quando ligado; os dois workers não devem rodar ao mesmo tempo. Modelos treinados, quando liberados, passam pela verificação de SHA-256 de `VerifiedModel`.

## Alternativa avaliada: FHIRStarter (Python)

FHIRStarter é um framework ASGI sobre FastAPI e os modelos Pydantic do `fhir.resources`. Ele gera as rotas FHIR a partir de handlers escritos pela equipe. Não é um servidor com persistência: armazenamento, busca, versionamento, `$export` e validação por perfil do IG continuariam sob responsabilidade do projeto.

Sobre R4, as versões recentes usam R5 por padrão e oferecem R4B por configuração. O R4 (4.0.1) aparece nas versões antigas da série 0.13.x, ou com o `fhir.resources` fixado em 6.4.0, conforme as páginas do PyPI. Antes de qualquer adoção, a combinação exata de versões precisa ser confirmada no README da versão escolhida.

Ele não foi escolhido porque não reduz o trabalho que motivou a mudança.

## Consequências

- **Positivas:**
  - menos código próprio para semântica FHIR;
  - validação do IG em dois pontos (gateway e servidor);
  - `$export`, transações e controle de concorrência já prontos;
  - Java/Spring é o ecossistema dominante em integrações com prontuários e com a RNDS.
- **Negativas:**
  - duas linguagens no repositório;
  - imagens Java maiores;
  - a equipe precisa conhecer as extensões do HAPI.
- **Migração:**
  - os endpoints FastAPI de recepção (`/api/v1/analyses`) passam a ser legado. O contrato de envio foi mantido em `POST /fhir/Task/$submit-image-analysis` no gateway;
  - a rota `GET /api/v1/lesions/<id>/fhir` delega ao serviço Java quando `HEAL_CLINICAL_CASES_URL` está configurada. Sem essa variável, o mapeador Python legado continua respondendo até ser removido.
