# Variáveis de ambiente

Nenhum arquivo `.env` é versionado, nem os de exemplo. Crie os seus localmente (`.env.local` na raiz para o app web e `services/interop/.env` para o compose) com as variáveis abaixo. Valores secretos nunca entram no Git, em URLs ou em logs.

## `.env.example` (antigo exemplo)

```dotenv
# -----------------------------------------------------------------------------
# Shared environment contract for local development
# -----------------------------------------------------------------------------

# Clinical API (Java, services/interop/heal-clinical-api). The Vite dev proxy forwards
# /api/clinical to CLINICAL_API_URL.
CLINICAL_API_ALLOWED_ORIGIN=
CLINICAL_API_URL=
REDISUS_RATE_LIMIT_WINDOW_SECONDS=
REDISUS_RATE_LIMIT_ANALYSIS=
REDISUS_RATE_LIMIT_REPORT=
REDISUS_RATE_LIMIT_CHAT=

# Backend Supabase (same project as the frontend; public key, never service_role)
SUPABASE_URL=
SUPABASE_PUBLISHABLE_KEY=

# Frontend public endpoints & Supabase Auth
VITE_SUPABASE_URL=
VITE_SUPABASE_ANON_KEY=
VITE_CLINICAL_API_URL=
VITE_HEAL_ANALYZER_LOCAL_MODE=
VITE_HEAL_ANALYZER_ENABLE_SERVER_INFERENCE=
VITE_HEAL_ANALYZER_ENABLE_VALIDATED_TISSUE_MODEL=
VITE_MAX_IMAGE_UPLOAD_MB=
# Demonstração pública: oculta agenda e assistente do menu (true somente em feiras e bancas).
VITE_PRESENTATION_MODE=

# Generative AI
GOOGLE_AI_API_KEY=
GEMINI_API_KEY=
GOOGLE_GENAI_API_KEY=
```

## `apps/heal_plus/web/.env.example` (antigo exemplo)

```dotenv
VITE_SUPABASE_URL=
VITE_SUPABASE_ANON_KEY=
VITE_CLINICAL_API_URL=
VITE_HEAL_ANALYZER_LOCAL_MODE=
VITE_HEAL_ANALYZER_ENABLE_SERVER_INFERENCE=
VITE_HEAL_ANALYZER_ENABLE_VALIDATED_TISSUE_MODEL=
VITE_MAX_IMAGE_UPLOAD_MB=
# Demonstração pública: oculta agenda e assistente do menu (true somente em feiras e bancas).
VITE_PRESENTATION_MODE=
```

## `services/interop/.env.example` (antigo exemplo)

```dotenv
# Copy to services/interop/.env and replace every value. Never commit the real file.
HEAL_POSTGRES_PASSWORD=
HEAL_FHIR_DB_PASSWORD=
HEAL_GATEWAY_DB_PASSWORD=
HEAL_STORAGE_ACCESS_KEY=
HEAL_STORAGE_SECRET_KEY=

# Raw service tokens (32+ random characters each), one per calling service.
HEAL_GATEWAY_SERVICE_TOKEN=
HEAL_ML_SERVICE_TOKEN=
HEAL_EXPORT_SERVICE_TOKEN=
HEAL_CLINICAL_CORE_SERVICE_TOKEN=
# role:sha256(token) pairs accepted by the FHIR server, e.g. gateway:<hex>,ml-platform:<hex>,...
# Generate with: printf %s "$TOKEN" | sha256sum
HEAL_FHIR_SERVICE_TOKENS=
# data-export:<sha256 of the token used to trigger exports>
HEAL_JOBS_TRIGGER_TOKENS=

# Base64 of 32+ random bytes; losing it breaks pseudonym continuity, leaking it allows re-identification.
HEAL_EXPORT_PSEUDONYM_KEY=

# Identity provider trusted by the gateway (SMART App Launch / first-party Heal+).
HEAL_SMART_ISSUER=
HEAL_SMART_AUTHORIZATION_ENDPOINT=
HEAL_SMART_TOKEN_ENDPOINT=
HEAL_GATEWAY_ISSUERS_0_ISSUER=
HEAL_GATEWAY_ISSUERS_0_AUDIENCE=
HEAL_GATEWAY_ISSUERS_0_KIND=

# Clinical API (service clinical-api). The publishable key only identifies the project; RLS
# protects the data. GEMINI_API_KEY is the institutional key for server-side chat and analysis:
# leave it empty to answer with the rule-based fallback only.
SUPABASE_URL=
SUPABASE_PUBLISHABLE_KEY=
CLINICAL_API_ALLOWED_ORIGIN=
GEMINI_API_KEY=
```
