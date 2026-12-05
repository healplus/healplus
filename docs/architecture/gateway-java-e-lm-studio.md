# Gateway Java e revisão local com LM Studio

O gateway Java 21 implementa a admissão HTTP do contrato de recepção de imagens do Heal+. Ele verifica rotas, métodos, formato FHIR R4, limite de corpo, confirmação explícita de consentimento e formato da chave de idempotência. Os erros do gateway usam `OperationOutcome`. As respostas clínicas usam `Cache-Control: no-store`.

O gateway encaminha o Bearer do solicitante ao FastAPI. A aplicação valida a sessão e o consentimento e pode delegar a normalização FHIR ao serviço interno Java. O próprio FastAPI mantém a autorização de acesso conforme as regras existentes do Supabase, inclusive nas leituras de resultados e imagens. A fila, os JPEGs e a análise continuam nos componentes internos. O gateway mantém buffers limitados em memória durante a requisição e não persiste conteúdo clínico. [Ativação e contrato do mapeador Java](../api/fhir-image-intake.md#mapeamento-fhir-em-java).

## Recorte do diagrama

| Fronteira | Implementação e próximos contratos |
| --- | --- |
| C-06, recepção de imagens | `POST /api/v1/analyses` passa pelo gateway. Status, resultado, Bundle e JPEG original podem ser recuperados pelas rotas autorizadas desse contrato. A imagem é entregue como anexo privado do Bundle. |
| C-05, servidor FHIR R4 | A recepção valida a estrutura R4 e as regras locais. O mapeador Java usa o schema HL7 compartilhado e o HAPI FHIR R4. O servidor FHIR como fonte da verdade e a validação do Guia de Implementação institucional ainda precisam de um contrato de integração. |
| C-08 e C-09, eventos e auditoria | A recepção grava eventos da tarefa na mesma transação da fila SQLite. O barramento, a outbox de integração e a auditoria append-only exigem implementação e persistência próprias. |
| C-01 a C-04 e C-10, prontuários e SMART | O piloto usa a sessão existente do Heal+. A integração precisa dos contratos dos prontuários e do provedor SMART, com verificação de emissor, audiência, escopos e contexto de paciente. |
| C-11 e C-12, RNDS e PACS | Há um adaptador Python para a Rede Nacional de Dados em Saúde (RNDS) fora do caminho ativo do gateway. Ativação via integração do cluster e acesso ao PACS dependem dos perfis, certificados, autorizações e endpoints homologados. [Guia de Implementação da RNDS](https://fhir.saude.gov.br/pt-BR/index.html). |
| I-01 a I-06, plataforma interna | O worker atual processa a fila diretamente. A revisão clínica continua exigida. A gravação com status `preliminary` no servidor R4 e o `$export` pseudonimizado ainda precisam de implementação. |

Os contratos atuais de [recepção FHIR](../api/fhir-image-intake.md), [publicação FHIR](fhir-publication-boundary.md) e [isolamento no cluster](healplus-cluster-boundary.md) continuam sendo a referência do módulo. Veja também a [API REST de FHIR R4](https://hl7.org/fhir/R4/http.html) e os [escopos e contexto no SMART App Launch](https://hl7.org/fhir/smart-app-launch/STU2.2/scopes-and-launch-context.html).

## Executar o gateway

Com o JDK 21 no `PATH`, execute na raiz do repositório. O FastAPI deve estar ativo em `127.0.0.1:8000` com o backend configurado conforme o contrato de recepção. Para testes locais, execute Uvicorn com `--no-access-log`.

```text
javac --release 21 -encoding UTF-8 -d output/interop-gateway/classes apps/heal_plus/interop_gateway/src/org/redisus/interop/Gateway.java
jar --create --file output/interop-gateway/heal-gateway.jar --main-class org.redisus.interop.Gateway -C output/interop-gateway/classes .
java -jar output/interop-gateway/heal-gateway.jar
```

O gateway escuta em `127.0.0.1:8080` e expõe `GET /_health` para checar que o próprio processo está em execução. `HEAL_GATEWAY_PORT` altera a porta. `HEAL_INTAKE_ORIGIN` define uma origem fixa, HTTPS ou HTTP em `127.0.0.1`. Em uma implantação com acesso externo, o terminador TLS deve ser a entrada pública e encaminhar somente para o gateway, com FastAPI, banco e worker na rede interna. Mudanças de topologia e ativação institucional ficam condicionadas aos contratos da tabela.

Os clientes do piloto recebem os envelopes JSON de status e resultado existentes. O corpo de entrada e o Bundle recuperado em `/payload` seguem o contrato FHIR R4. A verificação criptográfica da sessão acontece no FastAPI. A proteção da entrada pública também depende dos limites do terminador TLS, pois o gateway pode receber o corpo antes dessa verificação.

O teste abaixo compila o Java, inicia um FastAPI isolado e verifica o caminho até o worker com JPEG e credenciais sintéticos. Se o JDK estiver fora do `PATH`, configure `HEAL_TEST_JDK` com seu diretório.

```text
python -m pytest tests/test_analysis_intake.py -k java_gateway
```

## Executar os modelos locais

| Modelo | Função |
| --- | --- |
| Nomic Embed Text v1.5 | Recupera trechos técnicos por similaridade para apoiar cada etapa. |
| Qwen3.5 9B | Analisa o repositório e mapeia evidências para a arquitetura-alvo. |
| GPT-OSS 20B | Revisa a proposta de migração e sugere verificações de contrato. |
| Command R7B | Pesquisa nos trechos selecionados e nas referências oficiais fornecidas. |
| Hunyuan MT 7B | Traduz o resumo de pesquisa para português. |

```text
lms server start --bind 127.0.0.1 --port 1234
python scripts/review_with_lm_studio.py --output output/lm-studio/revisao-interoperabilidade.json
```

No Windows, se `lms` estiver fora do `PATH`, use `& "$env:USERPROFILE/.lmstudio/bin/lms.exe" server start --bind 127.0.0.1 --port 1234` no PowerShell. Use `LM_API_TOKEN` se a autenticação estiver habilitada no LM Studio.

A rotina lê trechos de código e documentação da revisão Git registrada no relatório. As chamadas são locais, sem histórico de chat, ferramentas externas ou escrita automática de código. Os modelos são carregados em sequência e a rotina libera as instâncias que precisou carregar. O relatório contém modelos, fontes e respostas para revisão humana. Use `--resume` para retomar etapas incompletas da mesma revisão e `--resume --repeat NOME_DA_ETAPA` para refazer uma etapa concluída.

Se o GPT-OSS exceder a capacidade da máquina, execute novamente com `--resume --review-model qwen3.5-9b`. O relatório mantém o erro da tentativa anterior e identifica qual modelo produziu a revisão.

A revisão orientou testes de consentimento ausente e duplicado, chaves inválidas e reenvios. O contrato permite omitir `Idempotency-Key`. Quando a chave é informada, o gateway valida o formato e o FastAPI rejeita o reuso com conteúdo diferente. Os testes verificam o comportamento com e sem a chave. As observações dos modelos são hipóteses e devem ser conferidas contra o código e o contrato.

Referências de execução e capacidades dos modelos. [API local do LM Studio](https://lmstudio.ai/docs/developer/rest/quickstart) · [Hunyuan MT 7B](https://huggingface.co/tencent/Hunyuan-MT-7B).
