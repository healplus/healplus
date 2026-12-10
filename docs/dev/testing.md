# Estratégia de testes

O objetivo da suíte é proteger o fluxo clínico principal:

`paciente -> lesão -> imagem -> IA -> avaliação -> evolução -> plano -> acompanhamento`

## Suítes

| Suíte | Onde | Comando |
|---|---|---|
| Verificações do repositório | `scripts/gates` (Node, sem dependências) | `node --test "scripts/gates/*.test.mjs"` |
| App web | `apps/heal_plus/web` | veja abaixo |
| Serviços Java | `services/interop` | `mvn -B verify` |
| Banco (RLS, pgTAP) | `supabase/tests` | `npx supabase test db` |
| Ferramentas de ML (Python, opcional) | `tests/` | `python -m pytest tests -q` |

As verificações do repositório cobrem os contratos externos de `contracts/heal_plus`, o contrato de
controle de acesso, o manifesto de prontidão do piloto e a evidência de usabilidade. A validação dos
contratos clínicos por JSON Schema 2020-12 roda no Java (`ClinicalContractSchemaTest`).

Frontend:

```powershell
Set-Location apps/heal_plus/web
npm run lint
npm test
npm run build
npx supabase test db --workdir ../../..
npx playwright install chromium
npm run test:e2e
```

## Cobertura

Código novo em API, segurança, FHIR e domínio clínico deve entrar com teste. Os módulos Java críticos
(segurança, contratos FHIR e validação de payloads) têm testes de contrato e de regressão.

## Dados de teste

Use fixtures sintéticas, imagens pequenas e bancos temporários. Dados clínicos reais, datasets completos e checkpoints não devem entrar em `tests/`.

O Playwright define as variáveis sintéticas em `playwright.config.ts` e usa respostas de Auth e banco do Supabase
simuladas. As jornadas cobrem:

- cancelamento do consentimento antes de contexto clínico;
- deep link com sessão ausente/expirada;
- identificador pertencente a outro usuário;
- timeout/erro do provedor sem ecoar segredo e com mensagem preservada.

Screenshots e traces são retidos somente em falha, por sete dias na CI, e
contêm exclusivamente identidades e conteúdo sintéticos definidos na suíte.

## Ambientes limpos

A CI instala cada parte separadamente: `CI Web` usa Node, `CI Java` usa Maven, `Repository gates` usa
apenas Node e `ML tooling` faz só verificação estática do Python (compilação e Ruff), sem PyTorch.
