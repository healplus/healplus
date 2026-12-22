# Plataforma de interoperabilidade Heal+ (Java / HAPI FHIR JPA)

Implementação da arquitetura-alvo descrita em [ADR 0001](../../docs/architecture/adr-0001-java-hapi-fhir-jpa.md).

```
Prontuários, apps SMART, RNDS ──FHIR R4──▶ heal-interop-gateway ──▶ HAPI FHIR JPA (fonte da verdade)
                                         (única porta externa)      │  outbox ─▶ heal-internal-jobs ─▶ Kafka
                                                                    │  Media ─▶ object storage (S3)
                         núcleo clínico, worker de ML ──────────────┘  $export ─▶ cópia pseudonimizada
```

## Módulos

| Módulo | Papel |
|---|---|
| `heal-fhir-core` | IG Heal+ (pacote NPM gerado no build), papéis de serviço, política de resultados preliminares, pseudonimização HMAC |
| `heal-clinical-mapping` | Mapeamento do caso clínico de feridas para FHIR R4 (contrato `2026-12-09`, perfis `redisus-*`), seleção de avaliação e plano de cuidado, validação estrutural do bundle |
| `heal-platform-support` | Object storage S3 com verificação SHA-256, trilha de auditoria encadeada por hash |
| `heal-fhir-server-extensions` | Interceptors carregados no HAPI: autorização por papel, política de status, outbox transacional |
| `heal-interop-gateway` | SMART App Launch, Consent, validação do IG, recepção de imagens, `$content`, consumidor de eventos, conector RNDS |
| `heal-internal-jobs` | Relay outbox → Kafka (pelo menos uma vez, com backoff), exportação pseudonimizada (I-06) e exportação/publicação do caso clínico (I-01) |
| `heal-wound-analyzer` | Porte Java (OpenCV) do analisador clínico de feridas: validação da imagem, correção de iluminação, delimitação da lesão e percentuais de tecido. Inclui `VerifiedModel`, que só carrega um modelo treinado cujo SHA-256 esteja fixado no registro |
| `heal-ml-worker` | Porte Java do worker de ML (I-02/I-03): reserva `Task` com `If-Match`, verifica SHA-256, avalia qualidade técnica e executa `heal-wound-analyzer`, gravando resultados preliminares. Ligado no compose (`HEAL_ML_WORKER_ENABLED=true`); rode um worker por servidor FHIR |
| `heal-clinical-api` | Porte Java da API clínica usada pelo app web (`/api/v1`): chat e análise generativa, histórico do chat, análise de feridas (`wound-analyses`, com `heal-wound-analyzer`), PDF de relatório (`pdflatex` isolado) e logout. Autenticação Supabase validada a cada requisição, dados lidos com o token de quem chama (RLS), auditoria na trilha encadeada |
| `fhir-server/application.yaml` | Configuração endurecida do HAPI JPA Server Starter |

## Build e testes

Requer Java 21 e Maven 3.9, ou somente Docker:

```powershell
docker run --rm -v "${PWD}:/src" -v heal-m2:/root/.m2 -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -w /src maven:3.9-eclipse-temurin-21 mvn -B verify
```

Os testes de integração usam Testcontainers (Postgres). Sem Docker, eles são ignorados (`disabledWithoutDocker`) e os demais testes continuam rodando.

Para testar o fluxo da [Takere simulada](deploy/takere-sim/README.md) com dados fictícios, execute
`node services/interop/deploy/takere-sim/run.mjs` na raiz do repositório. O ensaio verifica a
recepção no HAPI, a análise, os webhooks assinados, o isolamento entre organizações e a revogação de consentimento.

Para subir a plataforma completa, a partir da raiz do repositório:

```powershell
# crie services/interop/.env com as variáveis de docs/dev/environment.md
```

```powershell
docker compose --env-file services/interop/.env -f docker-compose.interop.yml up --build
```

Somente o gateway é publicado, e apenas em `127.0.0.1:8080`. Os demais serviços ficam na rede `internal`, sem saída para a internet.

### API clínica em Java

O serviço `clinical-api` sobe a API usada pelo app web, em `127.0.0.1:5000`, nos caminhos `/api/v1`. O proxy do Vite (`CLINICAL_API_URL`) aponta para ela.

```powershell
docker compose --env-file services/interop/.env -f docker-compose.interop.yml up --build clinical-api
```

Para rodar fora do Docker, com `pdflatex` instalado e um Postgres com o esquema de auditoria do gateway:

```powershell
$env:SUPABASE_URL = "https://seu-projeto.supabase.co"; $env:SUPABASE_PUBLISHABLE_KEY = "<chave publicável>"; $env:HEAL_AUDIT_DB_URL = "jdbc:postgresql://localhost:5432/heal_gateway"; $env:HEAL_AUDIT_DB_USER = "heal_gateway"; $env:HEAL_AUDIT_DB_PASSWORD = "<senha>"; java -jar heal-clinical-api/target/heal-clinical-api-0.1.0-SNAPSHOT.jar
```

Rotas portadas: `POST /ai-chat`, `GET`/`DELETE /ai-chat/history[/{id}]`, `POST /ai-analysis`, `POST /generate-pdf`, `POST /auth/logout` e `GET /health`. A paridade com o Flask é verificada por `ApiParityTest`, que reproduz as respostas gravadas da antiga API Python (o gerador saiu com o Python; os arquivos gravados continuam como referência). 

`POST /wound-analyses`, `GET /wound-analyses/{id}` e `GET /wound-analyses/capabilities` passaram a ser servidos em Java, com o mesmo contrato do Python para o motor heurístico (não há modelo aprendido nesta implantação: todo resultado é `deterministic_fallback` e exige revisão clínica). Os resultados ficam na tabela `wound_analysis_results` do Supabase (migração `20261209120000`), lidos e gravados com o token de quem chama, então a RLS decide quem vê cada análise. A imagem é validada por tipo, tamanho, pixels e orientação EXIF, e fica só em memória: nada é gravado em disco. O nome do arquivo enviado não é devolvido nem guardado. No máximo `HEAL_WOUND_ANALYSIS_MAX_CONCURRENT` análises rodam ao mesmo tempo; as demais recebem 503.

Diferenças deliberadas em relação ao Python: o resultado não inclui `push`, `bwat`, `body_part`, `lighting` nem `zones`; o detector não guarda histórico entre chamadas (o Python vazava estado entre pacientes); a posse vem da RLS do Supabase, não dos papéis do Python; no máximo 10 ROIs por requisição.

Diferenças intencionais em relação ao Flask:

- Sem configuração do Supabase, toda rota `/api` responde 503. Não existe modo de desenvolvimento sem autenticação.
- `conversation_id` e `patient_id` só aceitam `[A-Za-z0-9._:-]`, porque esses valores chegam a filtros do PostgREST.
- O acesso ao paciente no chat é conferido no Supabase (`patients`, não arquivado, sob RLS), e não mais na cópia SQLite legada.
- `X-Request-ID` só é ecoado quando tem formato seguro. Fora disso, é gerado um UUID.

Para executar os modelos experimentais com o frontend, consulte o [guia de staging do Heal Analyzer](deploy/analyzer-staging/README.md).

### Analisador de feridas em Java

`heal-wound-analyzer` reproduz o `ClinicalWoundAnalyzer` que o worker Python usa hoje (sem ROI manual). É uma heurística determinística de cor e textura, não um modelo treinado. O resultado é apoio à decisão para profissionais de saúde e não substitui a avaliação clínica.

`AnalyzerParityTest` compara cada estágio (iluminação, detecções, máscara da lesão, zonas, tom de pele, percentuais e mapa de segmentação) com saídas gravadas do antigo analisador Python (o gerador saiu com o Python; as saídas gravadas continuam como referência), em 18 imagens sintéticas, duas delas em JPEG decodificadas com PIL no Python e com OpenCV no Java. Todas coincidem pixel a pixel. Os testes aceitam pequenas margens para absorver diferenças de build do OpenCV.

Diferenças intencionais em relação ao Python:

- O detector não guarda histórico. No Python, a partir da segunda imagem, detecções são descartadas ou reforçadas conforme a sobreposição com imagens anteriores, de modo que o resultado de um paciente pode depender da imagem analisada antes. O Java equivale sempre à primeira chamada.
- Uma imagem que o analisador não reconhece como ferida encerra a `Task` como `rejected` (`not_a_wound_image` ou `empty_wound_area`). O Python conclui a `Task` com lista de tecidos vazia, o que pode ser lido como "nenhum tecido encontrado".
- Percentuais são arredondados como o `round(x, 2)` do Python (valor binário exato, meia para par).

Nenhum modelo treinado foi liberado (`ml/registry/models.yaml`). Quando houver, o carregamento passa por `VerifiedModel`, que recusa digests não fixados (como `TBD`), arquivos ausentes, grandes demais ou com SHA-256 divergente. O runtime de inferência só será adicionado junto com o primeiro modelo liberado.

## Papéis internos e segredos

O servidor FHIR aceita apenas quatro tokens de serviço e guarda somente o SHA-256 de cada um (`HEAL_FHIR_SERVICE_TOKENS=papel:sha256,...`):

| Papel | Pode |
|---|---|
| `gateway` | Ler e gravar em nome de clientes externos. Não pode excluir, aplicar PATCH nem gravar resultados de ML |
| `clinical-core` | Tudo que o gateway pode, mais PATCH. É o único papel que finaliza resultados de ML, e só com tag de revisão e profissional identificado |
| `ml-platform` | Ler e gravar `Task`, `Media`, `Observation`, `DiagnosticReport` e `Provenance`, sempre como preliminar. Nunca lê `Patient` |
| `data-export` | Somente `$export`, consulta de status e leitura de `Binary` |

Os endpoints de caso clínico do `heal-internal-jobs` ficam desligados por padrão (`HEAL_CLINICAL_CASES_ENABLED=false`). Para ligá-los:

- registre o hash do token do núcleo clínico em `HEAL_JOBS_TRIGGER_TOKENS` (`clinical-core:sha256`);
- informe o token bruto `clinical-core` do servidor FHIR em `HEAL_CLINICAL_CORE_SERVICE_TOKEN`, usado somente na publicação;

A publicação exige autorização explícita (consentimento com escopo `fhir_publication`, confirmação do profissional e aprovação institucional) e registra cada tentativa na trilha de auditoria. Ela não repassa o `OperationOutcome` do servidor, porque ele pode citar dados clínicos.

Nenhum segredo fica no repositório. A chave de pseudonimização (`HEAL_EXPORT_PSEUDONYM_KEY`) deve ficar em um cofre de segredos:

- se vazar, permite reidentificar os dados exportados;
- se for perdida, os pseudônimos deixam de ser estáveis entre exportações.

## Situação por item do diagrama

| Item | Situação | Onde |
|---|---|---|
| C-05 Gateway e servidor FHIR | Implementado e testado (unitário, integração com Postgres, smoke no HAPI 9 real) | `heal-interop-gateway`, `fhir-server`, `heal-fhir-server-extensions` |
| C-06 Fotos e máscaras em object storage | Implementado. `Media` guarda apenas URN, tamanho e hashes; os bytes são verificados por SHA-256 na leitura | `heal-platform-support`, `intake`, `media`, worker de ML |
| C-08 Eventos de negócio | Outbox transacional, relay, deduplicação e notificações assinadas de tarefas para a Takere simulada | `TransactionalOutboxInterceptor`, `OutboxRelay`, `ClinicalEventConsumer`, `TakereDelivery` |
| C-09 Auditoria append-only | Postgres com triggers que bloqueiam UPDATE/DELETE/TRUNCATE e cadeia SHA-256 verificável | `AuditTrail`, `V1__audit_trail.sql` |
| C-01/C-02 Prontuários (AGHU, e-SUS APS) | A porta FHIR R4 está pronta (SMART `system/*`, Consent, IG). **Falta** homologação com cada parceiro e o mapeamento dos perfis que eles realmente usam | gateway |
| C-03/C-04 Apps SMART | `.well-known/smart-configuration`, escopos v1/v2, contexto de paciente e de usuário. **Falta** o servidor de autorização institucional (emissor, registro de clientes e tela de consentimento) | `security`, `smart` |
| C-10 Consent | Avaliação de `Consent` R4 com negação prevalecendo; ausência de consentimento resulta em negação | `consent` |
| C-11 RNDS | Conector Java (mTLS, token, envio de documento, reconciliação) desativado por padrão. **Falta** o credenciamento do estabelecimento, o certificado ICP-Brasil e os perfis nacionais homologados | `rnds` |
| C-12 PACS (DICOM) | **Não implementado.** Depende de um contrato DICOMweb/DICOM com o PACS da instituição | — |
| I-01 Núcleo clínico | Papel `clinical-core` e regra de revisão no servidor. Exportação e publicação do caso em `POST /internal/clinical-cases/fhir-export` e `/fhir-publication` (contratos em `contracts/heal_plus`). A interface de revisão do profissional continua no produto Heal+ | `ResultStatusPolicy`, `heal-clinical-mapping`, `ClinicalCaseController` |
| I-02/I-03 Plataforma de ML | Worker lê `Task`, verifica integridade, avalia qualidade e grava máscara, laudo e observação preliminares com `Provenance`. Paridade com o antigo worker Python testada por arquivos gravados | `heal-ml-worker` |
| I-04/I-05 Tarefas e fluxo clínico | `Task` perfilado no IG, idempotência e máquina de estados (ready → in-progress → completed/failed/rejected) | IG, intake, worker |
| I-06 Plataforma de dados | `$export` com pseudonimização HMAC, NDJSON e manifesto em bucket próprio. **Falta** a governança LGPD do destino (base legal, retenção, acesso) | `heal-internal-jobs` |

## Limitações conhecidas

- O SeaweedFS do compose serve apenas para desenvolvimento. Em produção, use um storage S3 gerenciado, com criptografia e versionamento.
- As execuções de exportação são registradas só em memória no processo de jobs; o histórico durável fica na trilha de auditoria.
- O limite de requisições da API clínica fica em memória, por réplica. Com várias réplicas, aplique também cotas no proxy de borda.
- A imagem `clinical-api` agora também carrega o OpenCV nativo (extraído em `/tmp` na primeira análise). Ela não foi construída nem testada em contêiner, e o teste de RLS de `wound_analysis_results` (`supabase/tests/database`) só roda no CI com o emulador do Supabase.
- A imagem `clinical-api` instala TeX Live pelos pacotes da distribuição. Os pacotes do modelo de relatório do app web foram compilados só com MiKTeX local, e a imagem ainda não foi construída.
- O worker processa uma `Task` por vez. Para escalar, rode mais réplicas: a concorrência é segura por `If-Match`.
