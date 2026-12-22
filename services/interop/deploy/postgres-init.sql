-- Development bootstrap: one Postgres, two isolated databases. The FHIR store holds clinical data
-- and the outbox. The gateway database holds audit, inbox and webhook delivery metadata.
-- Passwords are set by the compose entrypoint from environment variables, never stored here.
CREATE ROLE heal_fhir LOGIN;
CREATE ROLE heal_gateway LOGIN;
CREATE DATABASE heal_fhir OWNER heal_fhir;
CREATE DATABASE heal_gateway OWNER heal_gateway;
REVOKE ALL ON DATABASE heal_fhir FROM PUBLIC;
REVOKE ALL ON DATABASE heal_gateway FROM PUBLIC;
