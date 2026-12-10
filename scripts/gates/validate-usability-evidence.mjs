#!/usr/bin/env node
// Validates versioned evidence for a Heal+ moderated usability study. Node port of the former
// scripts/validate_usability_evidence.py, with the same messages.
import { existsSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { PROJECT_ROOT, inside, loadJsonObject, validTimestamp } from './validate-pilot-gate.mjs';

const STUDY_ID_PATTERN = /^[a-z0-9][a-z0-9-]{2,127}$/;
const ALLOWED_STATUSES = new Set(['pilot-rehearsal-complete', 'moderated-sessions-complete']);
const ALLOWED_CATEGORIES = ['safety', 'usability'];
const ALLOWED_SEVERITIES = new Set(['P0', 'P1', 'P2', 'P3']);
const REQUIRED_TASK_METRICS = ['completion', 'time_seconds', 'errors', 'assistance'];
const REQUIRED_ACCESSIBILITY_CHECKS = ['keyboard', 'screen_reader', 'plain_language', 'reduced_motion'];
const PROHIBITED_IDENTITY_KEYS = new Set([
  'name', 'email', 'phone', 'license_number', 'registration_number', 'patient_id', 'recording_url', 'transcript',
]);

const nonEmpty = value => typeof value === 'string' && value.trim().length > 0;
const isObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const isInt = value => Number.isInteger(value);

function resolveReference(reference, projectRoot) {
  if (!nonEmpty(reference)) return 'must be a non-empty repository-relative path';
  if (reference.includes('://')) return 'must be a local repository path';
  const candidate = resolve(projectRoot, reference);
  if (!inside(projectRoot, candidate)) return 'escapes the repository';
  if (!existsSync(candidate) || !statSync(candidate).isFile()) return 'does not exist';
  return null;
}

function prohibitedKeys(value, path = '$') {
  const errors = [];
  if (isObject(value)) {
    for (const [key, nested] of Object.entries(value)) {
      if (PROHIBITED_IDENTITY_KEYS.has(key.toLowerCase())) {
        errors.push(`${path}.${key} is prohibited in versioned usability evidence`);
      }
      errors.push(...prohibitedKeys(nested, `${path}.${key}`));
    }
  } else if (Array.isArray(value)) {
    value.forEach((nested, index) => errors.push(...prohibitedKeys(nested, `${path}[${index}]`)));
  }
  return errors;
}

const objectOr = (value, field, errors) => {
  if (isObject(value)) return value;
  errors.push(`${field} must be an object`);
  return {};
};

export function validateEvidence(evidence, { projectRoot = PROJECT_ROOT } = {}) {
  const errors = prohibitedKeys(evidence);
  if (evidence.schema_version !== 1) errors.push('schema_version must be 1');
  if (!nonEmpty(evidence.study_id) || !STUDY_ID_PATTERN.test(evidence.study_id)) {
    errors.push('study_id must use lowercase letters, digits, and hyphens');
  }
  const status = evidence.status;
  if (!ALLOWED_STATUSES.has(status)) errors.push('status must be pilot-rehearsal-complete or moderated-sessions-complete');
  if (!validTimestamp(evidence.executed_at)) errors.push('executed_at must be an ISO-8601 timestamp with timezone');

  const references = objectOr(evidence.references, 'references', errors);
  for (const field of ['protocol', 'synthetic_case', 'report', 'backlog']) {
    const error = resolveReference(references[field], projectRoot);
    if (error) errors.push(`references.${field} ${error}`);
  }

  const dataPolicy = objectOr(evidence.data_policy, 'data_policy', errors);
  if (dataPolicy.classification !== 'synthetic-only') errors.push('data_policy.classification must be synthetic-only');
  for (const field of ['real_patient_data', 'stores_participant_identity', 'recording_enabled']) {
    if (dataPolicy[field] !== false) errors.push(`data_policy.${field} must be false`);
  }

  const target = objectOr(evidence.participant_target, 'participant_target', errors);
  const { minimum, maximum, live_sessions_completed: liveSessions, profiles } = target;
  if (!isInt(minimum) || minimum < 1) errors.push('participant_target.minimum must be a positive integer');
  if (!isInt(maximum) || !isInt(minimum) || maximum < minimum) {
    errors.push('participant_target.maximum must be an integer not lower than minimum');
  }
  if (!isInt(liveSessions) || liveSessions < 0) {
    errors.push('participant_target.live_sessions_completed must be a non-negative integer');
  }
  if (!Array.isArray(profiles) || profiles.length < 2 || !profiles.every(nonEmpty)) {
    errors.push('participant_target.profiles must contain at least two profiles');
  }
  if (status === 'moderated-sessions-complete' && isInt(minimum) && isInt(liveSessions) && liveSessions < minimum) {
    errors.push('moderated-sessions-complete requires the minimum live session count');
  }

  const consent = objectOr(evidence.consent, 'consent', errors);
  for (const field of ['template_in_protocol', 'withdrawal_supported', 'external_provider_consent_is_separate']) {
    if (consent[field] !== true) errors.push(`consent.${field} must be true`);
  }
  if (consent.stores_identity !== false) errors.push('consent.stores_identity must be false');

  let tasks = evidence.tasks;
  const taskIds = [];
  if (!Array.isArray(tasks) || tasks.length < 6) {
    errors.push('tasks must contain the six golden-path tasks');
    tasks = [];
  }
  tasks.forEach((task, index) => {
    if (!isObject(task)) {
      errors.push(`tasks[${index}] must be an object`);
      return;
    }
    if (!nonEmpty(task.id)) errors.push(`tasks[${index}].id is required`);
    else taskIds.push(task.id);
    for (const field of ['title', 'success_criteria', 'safety_stop']) {
      if (!nonEmpty(task[field])) errors.push(`tasks[${index}].${field} is required`);
    }
    if (!Array.isArray(task.metrics) || !REQUIRED_TASK_METRICS.every(metric => task.metrics.includes(metric))) {
      errors.push(`tasks[${index}].metrics is missing required metrics`);
    }
  });
  if (taskIds.length !== new Set(taskIds).size) errors.push('task ids must be unique');

  const accessibility = objectOr(evidence.accessibility_review, 'accessibility_review', errors);
  if (accessibility.status !== 'completed') errors.push('accessibility_review.status must be completed');
  const accessibilityError = resolveReference(accessibility.evidence, projectRoot);
  if (accessibilityError) errors.push(`accessibility_review.evidence ${accessibilityError}`);
  if (!Array.isArray(accessibility.checks) || !REQUIRED_ACCESSIBILITY_CHECKS.every(check => accessibility.checks.includes(check))) {
    errors.push('accessibility_review.checks is incomplete');
  }

  let findings = evidence.findings;
  const findingIds = [];
  const categories = new Set();
  if (!Array.isArray(findings) || findings.length === 0) {
    errors.push('findings must contain at least one finding');
    findings = [];
  }
  findings.forEach((finding, index) => {
    if (!isObject(finding)) {
      errors.push(`findings[${index}] must be an object`);
      return;
    }
    if (!nonEmpty(finding.id)) errors.push(`findings[${index}].id is required`);
    else findingIds.push(finding.id);
    if (!ALLOWED_CATEGORIES.includes(finding.category)) errors.push(`findings[${index}].category must be usability or safety`);
    else categories.add(finding.category);
    if (!ALLOWED_SEVERITIES.has(finding.severity)) errors.push(`findings[${index}].severity is invalid`);
    for (const field of ['title', 'evidence']) {
      if (!nonEmpty(finding[field])) errors.push(`findings[${index}].${field} is required`);
    }
    if (finding.severity === 'P0' || finding.severity === 'P1') {
      const action = finding.action;
      if (!isObject(action)) {
        errors.push(`findings[${index}].action is required for P0/P1`);
        return;
      }
      if (!nonEmpty(action.issue) || !action.issue.startsWith('https://github.com/healplus/healplus/issues/')) {
        errors.push(`findings[${index}].action.issue must reference a Heal+ issue`);
      }
      if (!nonEmpty(action.owner_role)) errors.push(`findings[${index}].action.owner_role is required`);
      if (!['open', 'in-progress', 'closed'].includes(action.status)) errors.push(`findings[${index}].action.status is invalid`);
    }
  });
  if (findingIds.length !== new Set(findingIds).size) errors.push('finding ids must be unique');
  if (categories.size !== ALLOWED_CATEGORIES.length) errors.push('findings must separate usability and safety categories');

  const limitations = evidence.limitations;
  if (!Array.isArray(limitations) || limitations.length === 0 || !limitations.every(nonEmpty)) {
    errors.push('limitations must contain explicit non-empty statements');
  }
  return errors;
}

function main(argv) {
  if (argv.length !== 1) {
    console.log('usage: validate-usability-evidence.mjs EVIDENCE');
    return 2;
  }
  const evidencePath = resolve(argv[0]);
  if (!inside(PROJECT_ROOT, evidencePath)) {
    console.log('ERROR: evidence path must stay inside the repository');
    return 1;
  }
  let evidence;
  try {
    evidence = loadJsonObject(evidencePath, 'evidence');
  } catch (error) {
    console.log(`ERROR: cannot read usability evidence: ${error.message}`);
    return 1;
  }
  const errors = validateEvidence(evidence);
  if (errors.length) {
    for (const error of errors) console.log(`ERROR: ${error}`);
    return 1;
  }
  console.log(
    `Usability evidence valid: study=${evidence.study_id} status=${evidence.status} ` +
      `live_sessions=${evidence.participant_target.live_sessions_completed} findings=${evidence.findings.length}`
  );
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = main(process.argv.slice(2));
}
