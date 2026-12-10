#!/usr/bin/env node
// Validates a versioned Heal+ pilot release evidence manifest. Node port of the former
// scripts/validate_pilot_gate.py; the error messages are kept so the evidence docs still match.
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, relative, resolve, isAbsolute } from 'node:path';
import { fileURLToPath } from 'node:url';

export const PROJECT_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CANDIDATE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/;
const COMMIT_PATTERN = /^[0-9a-f]{7,40}$/;
const ALLOWED_DECISIONS = new Set(['GO', 'NO-GO']);
const ALLOWED_RISKS = new Set(['P0', 'P1', 'P2']);
const ALLOWED_GATE_STATUSES = new Set(['pass', 'blocked', 'fail', 'not-applicable']);
const ALLOWED_APPROVAL_STATUSES = new Set(['approved', 'pending', 'rejected', 'not-applicable']);
const REQUIRED_APPROVAL_ROLES = ['clinical', 'privacy', 'release'];

const nonEmpty = value => typeof value === 'string' && value.trim().length > 0;
const isObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);

/** ISO-8601 with an explicit timezone, as Python's fromisoformat + tzinfo check required. */
export function validTimestamp(value) {
  if (!nonEmpty(value)) return false;
  if (!/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:?\d{2})$/.test(value)) return false;
  return !Number.isNaN(Date.parse(value.replace(' ', 'T')));
}

export function inside(root, candidate) {
  const rel = relative(resolve(root), candidate);
  return rel === '' || (!rel.startsWith('..') && !isAbsolute(rel));
}

function resolveReference(reference, projectRoot) {
  if (reference.startsWith('https://')) return [null, null];
  if (reference.includes('://')) return [null, 'evidence URLs must use https://'];
  const pathValue = reference.split('#', 1)[0];
  if (!pathValue) return [null, 'evidence path cannot be empty'];
  const candidate = resolve(projectRoot, pathValue);
  if (!inside(projectRoot, candidate)) return [null, 'evidence path escapes the repository'];
  if (!existsSync(candidate)) return [candidate, 'evidence path does not exist'];
  return [candidate, null];
}

function validateReferences(references, field, projectRoot, errors) {
  if (!Array.isArray(references) || references.length === 0) {
    errors.push(`${field} must contain at least one evidence reference`);
    return;
  }
  references.forEach((reference, index) => {
    if (!nonEmpty(reference)) {
      errors.push(`${field}[${index}] must be a non-empty string`);
      return;
    }
    const [, error] = resolveReference(reference, projectRoot);
    if (error) errors.push(`${field}[${index}] ${error}: ${reference}`);
  });
}

export function validateManifest(
  manifest,
  { projectRoot = PROJECT_ROOT, requireGo = false, expectedCandidate = null, expectedReleaseNotes = null } = {}
) {
  const errors = [];
  if (manifest.schema_version !== 1) errors.push('schema_version must be 1');

  const candidate = manifest.candidate;
  if (!nonEmpty(candidate) || !CANDIDATE_PATTERN.test(candidate)) {
    errors.push('candidate must contain only letters, digits, dots, underscores, and hyphens');
  } else if (expectedCandidate && candidate !== expectedCandidate) {
    errors.push(`candidate must match '${expectedCandidate}'`);
  }

  if (!nonEmpty(manifest.commit_sha) || !COMMIT_PATTERN.test(manifest.commit_sha)) {
    errors.push('commit_sha must be a 7-40 character lowercase Git SHA');
  }
  if (!validTimestamp(manifest.generated_at)) errors.push('generated_at must be an ISO-8601 timestamp with timezone');

  let releaseNotesPath = null;
  const releaseNotes = manifest.release_notes;
  if (!nonEmpty(releaseNotes)) {
    errors.push('release_notes must be a repository-relative path');
  } else {
    const [path, referenceError] = resolveReference(releaseNotes, projectRoot);
    releaseNotesPath = path;
    if (referenceError || path === null) errors.push(`release_notes ${referenceError || 'must be a local repository path'}`);
    if (expectedReleaseNotes && releaseNotes !== expectedReleaseNotes) {
      errors.push(`release_notes must match '${expectedReleaseNotes}'`);
    }
  }

  let decision = manifest.decision;
  if (!isObject(decision)) {
    errors.push('decision must be an object');
    decision = {};
  }
  const outcome = decision.outcome;
  if (!ALLOWED_DECISIONS.has(outcome)) errors.push('decision.outcome must be GO or NO-GO');
  if (!nonEmpty(decision.rationale)) errors.push('decision.rationale must be recorded');
  if (!validTimestamp(decision.decided_at)) errors.push('decision.decided_at must be an ISO-8601 timestamp with timezone');

  let approvals = decision.approvals;
  const approvalByRole = new Map();
  if (!Array.isArray(approvals)) {
    errors.push('decision.approvals must be a list');
    approvals = [];
  }
  approvals.forEach((approval, index) => {
    if (!isObject(approval)) {
      errors.push(`decision.approvals[${index}] must be an object`);
      return;
    }
    const { role, status } = approval;
    if (!nonEmpty(role)) {
      errors.push(`decision.approvals[${index}].role is required`);
      return;
    }
    if (approvalByRole.has(role)) errors.push(`decision.approvals contains duplicate role: ${role}`);
    approvalByRole.set(role, approval);
    if (!ALLOWED_APPROVAL_STATUSES.has(status)) errors.push(`decision.approvals[${index}].status is invalid`);
    validateReferences(approval.evidence, `decision.approvals[${index}].evidence`, projectRoot, errors);
  });
  const missingRoles = REQUIRED_APPROVAL_ROLES.filter(role => !approvalByRole.has(role)).sort();
  if (missingRoles.length) errors.push(`decision.approvals missing required roles: ${missingRoles.join(', ')}`);

  let limitations = manifest.limitations;
  const limitationIds = [];
  if (!Array.isArray(limitations) || limitations.length === 0) {
    errors.push('limitations must contain at least one documented limitation');
    limitations = [];
  }
  limitations.forEach((limitation, index) => {
    if (!isObject(limitation)) {
      errors.push(`limitations[${index}] must be an object`);
      return;
    }
    if (!nonEmpty(limitation.id)) errors.push(`limitations[${index}].id is required`);
    else limitationIds.push(limitation.id);
    if (!nonEmpty(limitation.description)) errors.push(`limitations[${index}].description is required`);
  });
  if (limitationIds.length !== new Set(limitationIds).size) errors.push('limitation ids must be unique');

  let rollback = manifest.rollback;
  if (!isObject(rollback)) {
    errors.push('rollback must be an object');
    rollback = {};
  }
  if (!nonEmpty(rollback.target)) errors.push('rollback.target is required');
  if (!nonEmpty(rollback.procedure)) {
    errors.push('rollback.procedure is required');
  } else {
    const [, procedureError] = resolveReference(rollback.procedure, projectRoot);
    if (procedureError) errors.push(`rollback.procedure ${procedureError}: ${rollback.procedure}`);
  }

  let gates = manifest.gates;
  const gateIds = [];
  const p0NonPassing = [];
  if (!Array.isArray(gates) || gates.length === 0) {
    errors.push('gates must contain at least one gate');
    gates = [];
  }
  gates.forEach((gate, index) => {
    if (!isObject(gate)) {
      errors.push(`gates[${index}] must be an object`);
      return;
    }
    let gateId = gate.id;
    if (!nonEmpty(gateId)) {
      errors.push(`gates[${index}].id is required`);
      gateId = `index-${index}`;
    } else {
      gateIds.push(gateId);
    }
    if (!nonEmpty(gate.title)) errors.push(`gates[${index}].title is required`);
    if (!ALLOWED_RISKS.has(gate.risk)) errors.push(`gates[${index}].risk is invalid`);
    if (!ALLOWED_GATE_STATUSES.has(gate.status)) errors.push(`gates[${index}].status is invalid`);
    if (gate.risk === 'P0' && gate.status !== 'pass') p0NonPassing.push(gateId);
    validateReferences(gate.evidence, `gates[${index}].evidence`, projectRoot, errors);
  });
  if (gateIds.length !== new Set(gateIds).size) errors.push('gate ids must be unique');

  if (requireGo || outcome === 'GO') {
    if (outcome !== 'GO') errors.push('release requires decision.outcome GO');
    if (p0NonPassing.length) errors.push(`release blocked by non-passing P0 gates: ${p0NonPassing.join(', ')}`);
    const pending = REQUIRED_APPROVAL_ROLES.filter(role => approvalByRole.get(role)?.status !== 'approved').sort();
    if (pending.length) errors.push(`release requires approved roles: ${pending.join(', ')}`);
    if (releaseNotesPath && existsSync(releaseNotesPath) && statSync(releaseNotesPath).isFile()) {
      const notes = readFileSync(releaseNotesPath, 'utf-8').toLowerCase();
      const missing = limitationIds.filter(id => !notes.includes(id.toLowerCase()));
      if (missing.length) errors.push(`release notes must reference every limitation id: ${missing.join(', ')}`);
    }
  }
  return errors;
}

export function loadJsonObject(path, what) {
  const payload = JSON.parse(readFileSync(path, 'utf-8'));
  if (!isObject(payload)) throw new Error(`${what} root must be an object`);
  return payload;
}

function main(argv) {
  const options = { requireGo: false, expectedCandidate: null, expectedReleaseNotes: null };
  let manifestArg = null;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--require-go') options.requireGo = true;
    else if (arg === '--expected-candidate') options.expectedCandidate = argv[++i];
    else if (arg === '--expected-release-notes') options.expectedReleaseNotes = argv[++i];
    else if (!manifestArg) manifestArg = arg;
    else {
      console.log(`ERROR: unexpected argument: ${arg}`);
      return 2;
    }
  }
  if (!manifestArg) {
    console.log('usage: validate-pilot-gate.mjs MANIFEST [--require-go] [--expected-candidate ID] [--expected-release-notes PATH]');
    return 2;
  }
  const manifestPath = resolve(manifestArg);
  if (!inside(PROJECT_ROOT, manifestPath)) {
    console.log('ERROR: manifest path must stay inside the repository');
    return 1;
  }
  let manifest;
  try {
    manifest = loadJsonObject(manifestPath, 'manifest');
  } catch (error) {
    console.log(`ERROR: cannot read pilot gate manifest: ${error.message}`);
    return 1;
  }
  const errors = validateManifest(manifest, options);
  if (errors.length) {
    for (const error of errors) console.log(`ERROR: ${error}`);
    return 1;
  }
  const p0 = manifest.gates.filter(gate => gate.risk === 'P0');
  const passed = p0.filter(gate => gate.status === 'pass').length;
  console.log(`Pilot gate manifest valid: candidate=${manifest.candidate} decision=${manifest.decision.outcome} p0=${passed}/${p0.length}`);
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = main(process.argv.slice(2));
}
