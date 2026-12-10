// External boundary contracts (contracts/heal_plus): closed, versioned and aligned with the Java mapper.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { test } from 'node:test';

import { PROJECT_ROOT } from './validate-pilot-gate.mjs';

const CONTRACTS = resolve(PROJECT_ROOT, 'contracts/heal_plus');
const WOUND_CASE_CONTRACT_VERSION = '2026-12-09';
const schema = name => JSON.parse(readFileSync(resolve(CONTRACTS, name), 'utf-8'));

test('external contracts are closed and versioned', () => {
  // Envelopes are "1.0"; wound case contracts follow ClinicalFhir.CONTRACT_VERSION.
  const expected = {
    'clinical-case-fhir-export.schema.json': WOUND_CASE_CONTRACT_VERSION,
    'clinical-case-fhir-publication.schema.json': WOUND_CASE_CONTRACT_VERSION,
    'fhir-message-envelope.schema.json': '1.0',
    'image-validation-result.schema.json': '1.0',
    'takere-image-reference.schema.json': '1.0',
  };
  const names = readdirSync(CONTRACTS).filter(name => name.endsWith('.schema.json')).sort();
  assert.deepEqual(names, Object.keys(expected).sort());
  for (const name of names) {
    const contract = schema(name);
    assert.equal(contract.$schema, 'https://json-schema.org/draft/2020-12/schema', name);
    assert.equal(contract.additionalProperties, false, name);
    assert.ok(contract.required.includes('contract_version'), name);
    assert.equal(contract.properties.contract_version.const, expected[name], name);
  }
});

test('the wound case contract version matches the Java mapper', () => {
  const source = readFileSync(
    resolve(PROJECT_ROOT, 'services/interop/heal-clinical-mapping/src/main/java/br/org/redisus/heal/clinical/ClinicalFhir.java'),
    'utf-8'
  );
  assert.ok(source.includes(`CONTRACT_VERSION = "${WOUND_CASE_CONTRACT_VERSION}"`));
});

test('publication requires explicit consent and confirmation', () => {
  const authorization = schema('clinical-case-fhir-publication.schema.json').properties.authorization;
  assert.ok(!('destination' in authorization.properties));
  assert.equal(authorization.properties.consent_scope.const, 'fhir_publication');
  assert.equal(authorization.properties.user_action_confirmed.const, true);
  assert.equal(authorization.properties.institution_approved.const, true);
});

test('the image reference contract accepts no secrets or payloads', () => {
  const properties = Object.keys(schema('takere-image-reference.schema.json').properties);
  for (const forbidden of ['authorization', 'token', 'signed_url', 'patient_id', 'image_bytes']) {
    assert.ok(!properties.includes(forbidden), forbidden);
  }
});
