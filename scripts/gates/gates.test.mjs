// Run with: node --test "scripts/gates/*.test.mjs"
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { test } from 'node:test';

import { PROJECT_ROOT, loadJsonObject, validateManifest } from './validate-pilot-gate.mjs';
import { validateEvidence } from './validate-usability-evidence.mjs';

const manifest = () => loadJsonObject(resolve(PROJECT_ROOT, 'docs/operations/release-evidence/pilot-readiness-2026-07-27.json'), 'manifest');
const evidence = () => loadJsonObject(resolve(PROJECT_ROOT, 'docs/product/usability/evidence/golden-path-pilot-rehearsal-2026-07-29.json'), 'evidence');
const some = (errors, text) => errors.some(error => error.includes(text));

test('pilot gate: the current NO-GO manifest is structurally valid', () => {
  assert.deepEqual(validateManifest(manifest()), []);
});

test('pilot gate: the current NO-GO manifest cannot authorize a release', () => {
  const errors = validateManifest(manifest(), { requireGo: true });
  assert.ok(errors.includes('release requires decision.outcome GO'));
  assert.ok(some(errors, 'release blocked by non-passing P0 gates'));
  assert.ok(some(errors, 'release requires approved roles'));
});

test('pilot gate: a GO decision cannot hide a blocked P0', () => {
  const candidate = manifest();
  candidate.decision.outcome = 'GO';
  assert.ok(some(validateManifest(candidate), 'release blocked by non-passing P0 gates'));
});

test('pilot gate: missing local evidence is rejected', () => {
  const candidate = manifest();
  candidate.gates[0].evidence = ['docs/does-not-exist.md'];
  assert.ok(some(validateManifest(candidate), 'evidence path does not exist'));
});

test('pilot gate: evidence outside the repository or over plain http is rejected', () => {
  const candidate = manifest();
  candidate.gates[0].evidence = ['../outside.md', 'http://example.test/report'];
  const errors = validateManifest(candidate);
  assert.ok(some(errors, 'evidence path escapes the repository'));
  assert.ok(some(errors, 'evidence URLs must use https://'));
});

test('pilot gate: candidate and release notes must match the expected values', () => {
  const errors = validateManifest(manifest(), {
    expectedCandidate: 'v9.9.9',
    expectedReleaseNotes: 'docs/operations/releases/v9.9.9.md',
  });
  assert.ok(errors.includes("candidate must match 'v9.9.9'"));
  assert.ok(errors.includes("release_notes must match 'docs/operations/releases/v9.9.9.md'"));
});

test('pilot gate: GO requires every limitation id in the release notes', () => {
  const root = mkdtempSync(join(tmpdir(), 'pilot-gate-'));
  const candidate = manifest();
  candidate.candidate = 'v9.9.9';
  candidate.release_notes = 'release-notes.md';
  candidate.decision.outcome = 'GO';
  for (const approval of candidate.decision.approvals) approval.status = 'approved';
  for (const gate of candidate.gates) {
    gate.status = 'pass';
    gate.evidence = ['https://github.com/healplus/healplus/actions'];
  }
  candidate.rollback.procedure = 'rollback.md';
  writeFileSync(join(root, 'rollback.md'), '# Rollback\n');
  const ids = candidate.limitations.map(item => item.id);
  writeFileSync(join(root, 'release-notes.md'), `# Limitações\n${ids.join('\n')}`);
  assert.deepEqual(validateManifest(candidate, { projectRoot: root, requireGo: true }), []);

  writeFileSync(join(root, 'release-notes.md'), '# Limitações\n#53\n');
  assert.ok(some(validateManifest(candidate, { projectRoot: root, requireGo: true }), 'release notes must reference every limitation id'));
});

test('usability: the current pilot rehearsal evidence is valid', () => {
  assert.deepEqual(validateEvidence(evidence()), []);
});

test('usability: a completed moderated study requires the minimum live sessions', () => {
  const candidate = evidence();
  candidate.status = 'moderated-sessions-complete';
  assert.ok(validateEvidence(candidate).includes('moderated-sessions-complete requires the minimum live session count'));
});

test('usability: real patient data is rejected', () => {
  const candidate = evidence();
  candidate.data_policy.real_patient_data = true;
  assert.ok(validateEvidence(candidate).includes('data_policy.real_patient_data must be false'));
});

test('usability: P0 and P1 findings require a tracked action', () => {
  const candidate = evidence();
  delete candidate.findings[0].action;
  assert.ok(validateEvidence(candidate).includes('findings[0].action is required for P0/P1'));
});

test('usability: findings keep usability and safety separate', () => {
  const candidate = evidence();
  for (const finding of candidate.findings) finding.category = 'safety';
  assert.ok(validateEvidence(candidate).includes('findings must separate usability and safety categories'));
});

test('usability: versioned evidence rejects identity fields', () => {
  const candidate = evidence();
  candidate.participant_target.email = 'person@example.invalid';
  assert.ok(some(validateEvidence(candidate), 'is prohibited in versioned usability evidence'));
});
