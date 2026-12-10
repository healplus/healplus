# Configuração do ambiente

O runtime do Heal+ tem duas partes: o app web (`apps/heal_plus/web`, React/Vite com Supabase) e os
serviços Java em `services/interop` (API clínica, worker de ML, servidor FHIR, gateway e tarefas
internas). Python ficou restrito às ferramentas offline de treino de modelos.

## Pré-requisitos

- Node.js 22.22+ e npm 10+;
- JDK 21 e Maven 3.9;
- Docker 24+ para a stack local;
- Python 3.11 somente se for treinar modelos.

## App web

```powershell
# crie .env.local na raiz (variáveis em docs/dev/environment.md); o Vite lê o ambiente da raiz
Set-Location apps/heal_plus/web
npm ci
npm run dev
```

O proxy do Vite envia `/api/clinical` para `CLINICAL_API_URL` (padrão `http://127.0.0.1:5000/api/v1`).

## Serviços Java

```powershell
# crie services/interop/.env (variáveis em docs/dev/environment.md)
docker compose --env-file services/interop/.env -f docker-compose.interop.yml up --build
```

Para desenvolver um módulo sem Docker:

```powershell
Set-Location services/interop
mvn -B verify
```

Detalhes de cada serviço, variáveis e limites estão em [`services/interop/README.md`](../../services/interop/README.md).

## Ferramentas de treino de ML (opcional)

```powershell
python -m venv .venv-ml
.\.venv-ml\Scripts\Activate.ps1
python -m pip install --upgrade pip
python -m pip install -r requirements-ml.txt pytest ruff
python scripts/train_pressure_injury_classifier.py --help
```

Essas ferramentas geram o modelo ONNX que o worker Java verifica por SHA-256 antes de carregar. Elas
não fazem parte do runtime. Veja [`ml/README.md`](../../ml/README.md).

## Atalhos com `make`

```powershell
make gates        # contratos, controle de acesso e evidências (Node)
make java-test
make web-install
make web-lint
make web-test
make web-build
make ml-install   # opcional
make ml-test      # opcional
```

## Configuração e dados locais

As variáveis estão em [environment.md](environment.md); nenhum arquivo `.env` é versionado, nem os de exemplo, e os seus ficam
só na sua máquina. Nunca versione service accounts, tokens ou conteúdo clínico.

Datasets, checkpoints, runs e imagens temporárias devem ficar ignorados no disco local ou em storage
externo. Os testes usam somente fixtures sintéticas.
