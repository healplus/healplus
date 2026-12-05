#!/bin/sh
# Runs after postgres-init.sql (alphabetical order in /docker-entrypoint-initdb.d).
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" \
  -v fhir_password="$HEAL_FHIR_DB_PASSWORD" -v gateway_password="$HEAL_GATEWAY_DB_PASSWORD" <<'SQL'
ALTER ROLE heal_fhir PASSWORD :'fhir_password';
ALTER ROLE heal_gateway PASSWORD :'gateway_password';
SQL
