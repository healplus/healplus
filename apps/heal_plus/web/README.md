# Heal+ Web

Versão web do Heal+ reconstruída em React + TypeScript + Vite + Supabase. O app usa Supabase Auth (e-mail/senha + Google OAuth) e Supabase Database/Storage como fonte de dados. Não há banco mockado como origem principal.

## Stack

- React, TypeScript, Vite e React Router
- Tailwind CSS e Lucide React
- React Hook Form + Zod
- Supabase JS SDK: Auth (e-mail/senha, Google OAuth), Postgres Database e Storage
- Vitest + React Testing Library
- Playwright opcional para E2E

## Funcionalidades

- Landing Page moderna com fundo de partículas interativo (`<DotField />` do React Bits)
- Header inteligente flutuante e retrátil (estilo Aurelis) com transição suave ao rolar a página
- Suporte a temas dinâmicos (Modo Claro e Modo Escuro) no Hero, Header e em toda a aplicação
- Cadastro, login, recuperação de senha, logout remoto e rotas protegidas
- OAuth com Google (redirect/PKCE via `/auth/callback`)
- Perfil em `users` (Supabase Postgres)
- Dashboard com pacientes ativos, avaliações, agenda e arquivados
- CRUD de pacientes e avaliações no Supabase
- Upload de imagens para Supabase Storage
- Editor de ROI web com polígono e caneta fina, coordenadas normalizadas
- Relatório imprimível ou salvável como PDF pelo navegador
- Comparativo de duas avaliações reais
- Assistente de análise clínica (HEAL Analyzer) com token de autorização Supabase

## Configuração Supabase

1. Crie um projeto no Supabase.
2. Ative Authentication com E-mail/Senha e Google Provider.
   - Adicione `${ORIGIN}/auth/callback` nas Redirect URLs de Auth.
3. Crie `.env.local` na raiz do repositório com as variáveis de [`docs/dev/environment.md`](../../../docs/dev/environment.md) (o Vite lê esse diretório).
4. Preencha as variáveis `VITE_SUPABASE_URL` e `VITE_SUPABASE_ANON_KEY`.

5. Prepare as migrações e buckets pelo [guia Supabase](../../../docs/operations/supabase.md).

Nunca coloque chaves privadas no código. Use somente a chave pública no frontend. As imagens clínicas usam buckets privados e URLs assinadas temporárias.

## Variáveis

```bash
VITE_SUPABASE_URL=
VITE_SUPABASE_ANON_KEY=
VITE_CLINICAL_API_URL=/api/clinical
VITE_HEAL_ANALYZER_LOCAL_MODE=false
VITE_HEAL_ANALYZER_ENABLE_SERVER_INFERENCE=true
VITE_HEAL_ANALYZER_ENABLE_VALIDATED_TISSUE_MODEL=false
VITE_MAX_IMAGE_UPLOAD_MB=10
```

## Rodar localmente

```bash
npm install
npm run dev
```

O servidor de desenvolvimento escuta somente em `127.0.0.1`. Para testar em outro
aparelho da rede, rode `npm run dev -- --host 0.0.0.0` só com a API exigindo
autenticação: o `heal_web_launcher.py` desliga a autenticação e por isso nunca
deve ser exposto à rede.

Abra `http://127.0.0.1:5173`.

## Testes

```bash
npm run doctor -- --ci
npm run docs:check
npm run test
npm run test:coverage
npm run docs:data:check
```

Os testes cobrem:
- Validações de login, cadastro, recuperação de senha e callback
- Provider de sessão Supabase e isolamento de estado
- Módulos e componentes principais

## Segurança

- Cada usuário acessa somente seus dados vinculados ao `uid` do Supabase.
- O frontend envia o token de sessão Supabase aos endpoints clínicos, e o backend valida esse token com o Supabase Auth do mesmo ambiente. Teste a integração com o projeto Supabase de cada ambiente antes de produção.
- Não há chave de IA do projeto no frontend. O chat e as análises generativas de relatórios, comparação e Heal Analyzer usam a conta de IA da própria pessoa (BYOK), guardada só no `sessionStorage` e isolada por usuário. Cada envio externo exige autorização explícita. Veja [segurança e privacidade](docs/security-and-privacy.md#análises-generativas).
- Fotografias clínicas são reencodadas, recebem nome aleatório, ficam no bucket privado `wound-images` e são lidas por URL assinada temporária.
- Upload limitado a JPEG, PNG ou WebP e a 10 MB no cliente e no bucket.
- Segredos não ficam no repositório.

Consulte [a documentação operacional](docs/README.md), incluindo ambientes,
RLS/Storage, backup e dicionário de dados.
