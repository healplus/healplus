# Takere simulada com HAPI FHIR R4

Este ensaio usa o gateway Heal+, HAPI JPA, PostgreSQL, Kafka, o relay de eventos, o worker Java e o armazenamento de objetos do projeto. O simulador local representa o emissor de tokens SMART e dois clientes institucionais com webhooks distintos. Os identificadores, os consentimentos e as imagens são fictícios.

## Executar

Na raiz do repositório, com Node.js 24 ou superior e Docker com Compose que suporte `!override` e `!reset`, execute

```sh
node services/interop/deploy/takere-sim/run.mjs
```

O comando compila os módulos com Maven e Java 21 em contêiner. A primeira execução pode baixar imagens e dependências. Cada execução gera credenciais temporárias e um projeto Compose isolado, sem publicar portas. Ao terminar, o executor remove os contêineres e os volumes do ensaio. O cache de dependências Maven permanece disponível. O teste dispensa `.env` e acesso à Takere ou ao SUS.

- `--skip-build` reutiliza os JARs locais após o build dos módulos necessários. O fluxo `CI Java interop` usa essa opção depois de `mvn verify`.
- `--inspect-failure` mantém o projeto por cinco minutos em caso de erro. Evite imprimir variáveis de ambiente, tokens ou conteúdo FHIR.
- Uma execução bem-sucedida imprime `PASS` para cada etapa e termina com código zero. A última verificação consulta a fila de entregas no PostgreSQL.

## O que o ensaio confere

| Cenário | Resultado esperado |
|---|---|
| Registro e repetição da assinatura | O mesmo cliente recebe o mesmo identificador. Outro cliente não pode consultar a assinatura nem cadastrar o destino alheio. |
| Ausência de consentimento ou da confirmação do envio | O gateway responde `403`. Um lote vazio recebe `422`. |
| Um JPEG aceito | A `Task` chega a `completed`. O cliente lê o relatório e a observação preliminares, o JPEG original e a máscara PNG. |
| Repetição do envio | A mesma chave e o mesmo conteúdo reutilizam a tarefa. Alterar o conteúdo retorna `409`. Outro solicitante tem seu próprio espaço de chaves. |
| Primeiro webhook responde `503` | A nova tentativa mantém o identificador de entrega e valida a assinatura. |
| Dois clientes com consentimento para o mesmo paciente | A leitura direta, a busca e o acesso aos arquivos respeitam a organização da análise. |
| Cancelamento | A consulta da tarefa continua disponível, e a fila registra a supressão do aviso. |
| Uma imagem desfocada no lote | A tarefa fica `rejected`, sem relatório, com o motivo `image_quality_rejected`. |
| Imagem de outra organização vinculada internamente para o teste | O worker marca `failed` com `image_scope_mismatch`, sem resultados. |
| Revogação no primeiro envio de outro aviso que recebe `503` | A assinatura continua ativa. A tentativa seguinte é suprimida e as leituras e o reenvio são bloqueados. |

O cenário positivo usa uma cópia da [imagem sintética do projeto](../../../../examples/synthetic_wound.jpg) com textura determinística e nova codificação JPEG. O caso desfocado vem da suíte de qualidade do worker. Apenas no ambiente descartável, a gravação da máscara usa o SeaweedFS local sem criptografia no servidor, pois esse serviço de teste não dispõe de um gerenciador de chaves.

## Contrato proposto para a simulação

O gateway oferece um subconjunto de [Subscription R4](https://hl7.org/fhir/R4/subscription.html) sobre a fila de eventos do projeto. A assinatura fica no banco do gateway. As tarefas e os resultados clínicos ficam no HAPI. O contrato externo, o provedor de identidade e os destinos reais ainda precisam de homologação com a Takere.

O operador habilita `heal.gateway.events.enabled` e configura `heal.takere.partners[i]` com `issuer`, `client-id`, `requester`, `owner`, `endpoint` e `secret`. Os clientes podem compartilhar o emissor. Cada um precisa de organização solicitante distinta e chave exclusiva de pelo menos 32 caracteres. O destino deve usar HTTPS sem credenciais, consulta ou fragmento. Apenas com `heal.takere.simulation=true` é permitido HTTP para `simulator` ou `127.0.0.1`. Sem parceiros configurados, o gateway não anuncia assinaturas nem envia avisos.

O JWT de sistema deve ter o emissor esperado e o mesmo identificador em `sub` e `client_id`. O ensaio usa os escopos `system/Subscription.crd system/Media.cr system/Task.crs system/DiagnosticReport.r system/Observation.r`. O gateway atribui solicitante e executor pela identidade autenticada.

Exemplo de `POST /fhir/Subscription` com `Content-Type: application/fhir+json` no ambiente isolado

```json
{
  "resourceType": "Subscription",
  "status": "requested",
  "reason": "Avisos de processamento de imagens",
  "criteria": "Task?requester=Organization/takere-001&owner=Organization/healplus-001",
  "channel": { "type": "rest-hook", "endpoint": "http://simulator:3000/hooks/a" }
}
```

O registro retorna `201` e uma assinatura `active`, ou `200` para a repetição. Use `GET /fhir/Subscription/{id}` para consultar e `DELETE /fhir/Subscription/{id}` para cancelar. Um novo registro após cancelamento recebe outro identificador e exclui eventos anteriores à ativação. O gateway rejeita campos adicionais, inclusive `channel.header` e `channel.payload`.

O cliente segue o [contrato de recepção de imagens](../../../../docs/api/fhir-image-intake.md) em `POST /fhir/Task/$submit-image-analysis`. Cada envio requer confirmação explícita e consentimento ativo para coleta e acesso. O `202` confirma o recebimento. Para os avisos, o gateway confere novamente a versão e a organização da tarefa, a assinatura ativa e as permissões de acesso e divulgação a cada tentativa.

### Receber um aviso

O webhook recebe um `POST` sem corpo. Os cabeçalhos são `X-Heal-Timestamp` (segundos Unix), `X-Heal-Delivery` (UUID estável do evento), `X-Heal-Task` (id lógico), `X-Heal-Status` (`completed`, `rejected` ou `failed`) e `X-Heal-Signature`. Nenhuma imagem, identificação de paciente, justificativa ou conclusão clínica acompanha o aviso.

O receptor calcula HMAC-SHA256 em UTF-8 com a chave do parceiro e os quatro primeiros valores na ordem acima, separados por LF, sem LF final. O simulador compara o resultado hexadecimal minúsculo em tempo constante, aceita uma diferença de até 60 segundos e deduplica pelo UUID. Dados clínicos devem ser buscados com autenticação própria, a partir de `GET /fhir/Task/{id}`.

A fila persistente reconhece HTTP 2xx e tenta novamente em falhas de transporte, 408, 429 e 5xx. São até cinco tentativas com intervalos de 2, 4, 8 e 16 segundos. Redirecionamentos não são seguidos. A consulta autenticada continua disponível se o receptor estiver fora do ar.

O ensaio verifica interoperabilidade e isolamento. Os resultados automáticos permanecem preliminares e exigem revisão profissional. A precisão clínica do modelo está fora deste teste.
