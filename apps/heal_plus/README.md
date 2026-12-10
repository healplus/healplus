# Aplicação Heal+

Esta é a raiz canônica do produto Heal+ neste repositório.

```text
apps/heal_plus/
└── web/    # aplicação React/Vite
```

A API clínica usada pelo app (`/api/v1`) é o serviço Java `clinical-api`, em
`services/interop/`.

## Execução local

API clínica (Java, em `127.0.0.1:5000`):

```powershell
docker compose --env-file services/interop/.env -f docker-compose.interop.yml up --build clinical-api
```

Frontend:

```powershell
Set-Location apps/heal_plus/web
npm ci
npm run dev
```

## Fronteira com o cluster

- O Heal+ não se conecta diretamente à RNDS.
- A troca clínica futura deve usar FHIR R4 através do Integration Service e dos
  tópicos administrados pelo cluster.
- A integração de imagens com o Takere usa referências mínimas; credenciais,
  imagens e conteúdo clínico não entram em URLs, logs ou eventos.
- Os contratos lógicos estão em `contracts/heal_plus/`.
- Não há cliente real de RNDS, broker ou Takere habilitado por esta
  reorganização.

Consulte `docs/architecture/healplus-cluster-boundary.md` para o mapeamento do
diagrama e as limitações atuais.
