// Synthetic clients and a test-only identity provider for an isolated Docker network.
// This process never accepts credentials, target URLs or patient data from the runner.
import { createHmac, generateKeyPairSync, randomUUID, sign, timingSafeEqual } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { setTimeout as pause } from 'node:timers/promises';

const issuer = 'http://simulator:3000';
const gateway = 'http://gateway:8080/fhir';
const store = 'http://fhir-server:8080/fhir';
const fhir = 'application/fhir+json';
const owner = 'Organization/healplus-001';
const clients = {
  a: { id: 'takere-a', organization: 'takere-001', secret: process.env.SIM_SECRET_A },
  b: { id: 'takere-b', organization: 'takere-002', secret: process.env.SIM_SECRET_B },
};
const scope = 'system/Subscription.crd system/Media.cr system/Task.crs system/DiagnosticReport.r system/Observation.r';
const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const signingKey = { ...publicKey.export({ format: 'jwk' }), kid: randomUUID(), use: 'sig', alg: 'RS256' };
const now = () => Math.floor(Date.now() / 1000);

function jwt(client) {
  const claims = { iss: issuer, aud: 'heal-fhir', sub: client.id, client_id: client.id,
    iat: now(), exp: now() + 120, jti: randomUUID(), scope };
  const encoded = [{ alg: 'RS256', typ: 'JWT', kid: signingKey.kid }, claims]
    .map(value => Buffer.from(JSON.stringify(value)).toString('base64url')).join('.');
  return encoded + '.' + sign('RSA-SHA256', Buffer.from(encoded), privateKey).toString('base64url');
}

// Errors returned by the test runner are fixed labels and HTTP status codes only.
class CheckFailed extends Error {}
function check(ok, label) {
  if (!ok) throw new CheckFailed(label);
}

async function request(base, path, token, method, expected, body, headers = {}) {
  const response = await fetch(base + '/' + path, {
    method, redirect: 'error', signal: AbortSignal.timeout(90_000),
    headers: { Accept: fhir, Authorization: 'Bearer ' + token, ...headers,
      ...(body ? { 'Content-Type': fhir } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const type = path.match(/^(Organization|Patient|Consent|Task|Media|Subscription|DiagnosticReport|Observation)(?:\/|$)/)?.[1] ?? 'FHIR';
  check(expected.includes(response.status), method + ' ' + type + ' HTTP ' + response.status);
  if (response.status === 204) return;
  const resource = await response.json();
  if (!response.ok) check(resource.resourceType === 'OperationOutcome', 'expected OperationOutcome');
  return resource;
}

const call = (key, path, status = [200], method = 'GET', body, headers) =>
  request(gateway, path, jwt(clients[key]), method, status, body, headers);

const seed = resource => request(store, resource.resourceType + '/' + resource.id,
  process.env.SIM_GATEWAY_TOKEN, 'PUT', [200, 201], resource);

async function waitFor(label, timeout, checkReady) {
  const deadline = Date.now() + timeout;
  do {
    if (await checkReady()) return;
    await pause(750);
  } while (Date.now() < deadline);
  throw new CheckFailed('timeout ' + label);
}

async function ready() {
  for (const [base, token] of [[store, process.env.SIM_GATEWAY_TOKEN], [gateway, null]]) {
    try {
      const response = await fetch(base + '/metadata', { redirect: 'error',
        headers: { Accept: fhir, ...(token ? { Authorization: 'Bearer ' + token } : {}) },
        signal: AbortSignal.timeout(4000) });
      await response.body?.cancel();
      if (!response.ok) return false;
    } catch {
      return false;
    }
  }
  return true;
}

function consent(patient) {
  return {
    resourceType: 'Consent', id: 'sim-' + randomUUID(), status: 'active',
    scope: { coding: [{ system: 'http://terminology.hl7.org/CodeSystem/consentscope', code: 'patient-privacy' }] },
    category: [{ coding: [{ system: 'http://loinc.org', code: '59284-0' }] }],
    patient: { reference: patient },
    policyRule: { text: 'Synthetic interoperability test' },
    provision: {
      type: 'permit',
      actor: Object.values(clients).map(client => ({
        role: { coding: [{ system: 'http://terminology.hl7.org/CodeSystem/v3-ParticipationType', code: 'IRCP' }] },
        reference: { identifier: { system: 'https://heal.redisus.org.br/fhir/NamingSystem/oauth-client', value: client.id } },
      })),
      action: ['collect', 'access', 'disclose'].map(code => ({
        coding: [{ system: 'http://terminology.hl7.org/CodeSystem/consentaction', code }],
      })),
    },
  };
}

function subscription(key, callback = key) {
  return {
    resourceType: 'Subscription', status: 'requested', reason: 'Synthetic image analysis',
    criteria: 'Task?requester=Organization/' + clients[key].organization + '&owner=' + owner,
    channel: { type: 'rest-hook', endpoint: issuer + '/hooks/' + callback },
  };
}

function submit(key, media, idempotency = randomUUID(), status = 202, confirm = true) {
  return call(key, 'Task/$submit-image-analysis', [status], 'POST', media, {
    'Idempotency-Key': idempotency, ...(confirm ? { 'X-Patient-Consent': 'true' } : {}),
  });
}

// Bind the four headers together. A redelivery acknowledges the same logical event.
const received = new Map();
let failedOnce;
let invalidHook;
let revokeOnRetry;
let revokedTask;
async function hook(req, key) {
  for await (const chunk of req) {
    if (chunk.length) return 400;
  }
  const [timestamp, delivery, task, status, signature] = ['timestamp', 'delivery', 'task', 'status', 'signature']
    .map(field => req.headers['x-heal-' + field] ?? '');
  if (!/^\d{10}$/.test(timestamp) || Math.abs(now() - Number(timestamp)) > 60
      || !/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(delivery)
      || !/^[A-Za-z0-9.-]{1,64}$/.test(task) || !['completed', 'rejected', 'failed'].includes(status)
      || !/^[a-f0-9]{64}$/.test(signature)) return 400;
  const digest = createHmac('sha256', clients[key].secret)
    .update([timestamp, delivery, task, status].join('\n')).digest();
  if (!timingSafeEqual(digest, Buffer.from(signature, 'hex'))) return 401;
  if (!failedOnce) {
    failedOnce = delivery;
    return 503;
  }
  if (revokeOnRetry && key === 'b' && status === 'rejected') {
    // Revoke in HAPI before returning the transient failure, so the retry has to read fresh consent.
    await seed({ ...revokeOnRetry, status: 'inactive' });
    revokeOnRetry = undefined;
    revokedTask = task;
    return 503;
  }
  const previous = received.get(delivery);
  if (previous && (previous.key !== key || previous.task !== task || previous.status !== status)) return 409;
  received.set(delivery, { key, task, status });
  return 204;
}

async function terminal(key, task, expected) {
  check(task.resourceType === 'Task' && task.id && task.requester?.reference === 'Organization/' + clients[key].organization
    && task.owner?.reference === owner, 'Task binding');
  let current;
  await waitFor('terminal Task', 80_000, async () => {
    current = await call(key, 'Task/' + task.id);
    return !['ready', 'in-progress'].includes(current.status);
  });
  const actual = ['completed', 'rejected', 'failed'].includes(current.status) ? current.status : 'unknown';
  check(current.status === expected, 'expected Task ' + expected + ', got ' + actual);
  return current;
}

async function delivered(key, task) {
  await waitFor('signed webhook', 50_000, () => {
    check(!invalidHook, 'invalid webhook');
    return [...received.values()].some(event =>
      event.key === key && event.task === task.id && event.status === task.status);
  });
}

async function run(log) {
  const step = label => log.push(label);
  received.clear();
  invalidHook = failedOnce = revokeOnRetry = revokedTask = undefined;
  step('HAPI and gateway readiness');
  check(process.env.SIM_GATEWAY_TOKEN && clients.a.secret && clients.b.secret
    && clients.a.secret !== clients.b.secret, 'simulation configuration');
  await waitFor('HAPI and gateway', 180_000, ready);

  step('Synthetic organizations and patient');
  for (const id of ['healplus-001', clients.a.organization, clients.b.organization]) {
    await seed({ resourceType: 'Organization', id, active: true, name: 'Synthetic organization ' + id });
  }
  const patient = { resourceType: 'Patient', id: 'sim-' + randomUUID(), active: true };
  await seed(patient);
  const reference = 'Patient/' + patient.id;
  const permit = consent(reference);
  const media = async file => ({
    resourceType: 'Media', status: 'completed', subject: { reference }, createdDateTime: new Date().toISOString(),
    content: { contentType: 'image/jpeg', data: (await readFile('/sim/' + file)).toString('base64') },
  });
  const good = await media('good.jpg');
  const bad = await media('bad.jpg');

  step('Wrong callback rejected');
  await call('a', 'Subscription', [422], 'POST', subscription('a', 'b'));
  step('Subscriptions for two SMART clients, idempotent registration and isolation');
  const first = await call('a', 'Subscription', [201, 200], 'POST', subscription('a'));
  const second = await call('b', 'Subscription', [201, 200], 'POST', subscription('b'));
  check(first.id && second.id && first.id !== second.id && second.status === 'active', 'distinct subscriptions');
  const firstPath = 'Subscription/' + first.id;
  check((await call('a', firstPath)).status === 'active', 'active subscription');
  check((await call('a', 'Subscription', [200], 'POST', subscription('a'))).id === first.id, 'duplicate subscription');
  await call('b', firstPath, [404]);

  step('Missing consent and missing confirmation denied');
  await submit('a', good, randomUUID(), 403);
  await seed(permit);
  await submit('a', good, randomUUID(), 403, false);
  step('Empty capture rejected');
  await submit('a', { resourceType: 'Bundle', type: 'collection' }, randomUUID(), 422);
  step('JPEG accepted, repeated submission reuses Task, conflicting replay denied');
  const idempotency = randomUUID();
  const requested = await submit('a', good, idempotency);
  check((await submit('a', good, idempotency)).id === requested.id, 'duplicate Task');
  await submit('a', bad, idempotency, 409);

  step('Completed Task and signed webhook retried after HTTP 503');
  const completed = await terminal('a', requested, 'completed');
  await delivered('a', completed);
  check(received.size === 1 && received.get(failedOnce)?.task === completed.id, 'unstable delivery ID');

  step('Preliminary DiagnosticReport and Observation linked to input Media');
  const reportRef = completed.output?.find(o => o.valueReference?.reference?.startsWith('DiagnosticReport/'))?.valueReference.reference;
  check(reportRef, 'missing DiagnosticReport');
  const report = await call('a', reportRef);
  check(report.status === 'preliminary' && report.subject?.reference === reference && report.result?.length === 1,
    'report link or review status');
  const obsRef = report.result[0].reference;
  const observation = await call('a', obsRef);
  const mediaRef = completed.input[0].valueReference.reference;
  check(observation.status === 'preliminary' && observation.subject?.reference === reference
    && observation.derivedFrom?.[0].reference === mediaRef, 'observation link or review status');

  step('Authenticated access to original JPEG and PNG mask');
  const maskRef = completed.output.find(o => o.valueReference?.reference?.startsWith('Media/'))?.valueReference.reference;
  check(maskRef && report.media?.some(m => m.link?.reference === maskRef), 'missing segmentation mask');
  for (const [path, type] of [[mediaRef, 'image/jpeg'], [maskRef, 'image/png']]) {
    const media = await call('a', path);
    const url = gateway + '/' + path + '/$content';
    check(media.content.url === url, 'media URL');
    const bytes = await fetch(url, { headers: { Authorization: 'Bearer ' + jwt(clients.a) },
      redirect: 'error', signal: AbortSignal.timeout(15000) });
    check(bytes.ok && bytes.headers.get('content-type') === type, 'binary access');
    const data = Buffer.from(await bytes.arrayBuffer());
    check(type === 'image/jpeg' ? data.equals(Buffer.from(good.content.data, 'base64'))
      : data.subarray(0, 8).toString('hex') === '89504e470d0a1a0a', 'invalid media contents');
  }

  step('Other organization denied access despite shared patient consent');
  for (const path of ['Task/' + completed.id, reportRef, obsRef, mediaRef, mediaRef + '/$content', maskRef + '/$content']) {
    await call('b', path, [403]);
  }
  const query = 'Task?patient=' + patient.id;
  const visible = await call('a', query);
  check(visible.entry?.length === 1 && visible.entry[0].resource.id === completed.id, 'requester search');
  const isolated = await call('b', query);
  check(!isolated.entry?.length && !isolated.total, 'cross-organization search');

  step('Cancellation disables webhook while polling remains available');
  await call('a', firstPath, [204], 'DELETE');
  await call('a', firstPath, [404]);
  await terminal('a', await submit('a', bad), 'rejected');

  step('One blurred photo rejects the batch without a report, same key isolated by requester');
  const batch = { resourceType: 'Bundle', type: 'collection', entry: [{ resource: good }, { resource: bad }] };
  const rejected = await terminal('b', await submit('b', batch, idempotency), 'rejected');
  check(rejected.id !== completed.id && rejected.input?.length === 2 && !rejected.output?.length
    && rejected.statusReason?.text === 'image_quality_rejected', 'rejection reason or unexpected report');
  await delivered('b', rejected);

  // Inject a broken reference only in the isolated store to exercise the worker's integrity check.
  step('Inconsistent internal image ownership fails the Task and notifies only the requester');
  const broken = await seed({
    resourceType: 'Task', id: 'sim-' + randomUUID(), intent: 'order', status: 'ready',
    meta: { security: rejected.meta.security }, code: rejected.code, for: { reference },
    requester: rejected.requester, owner: rejected.owner, authoredOn: new Date().toISOString(),
    input: [{ type: rejected.input[0].type, valueReference: { reference: mediaRef } }],
  });
  const failed = await terminal('b', broken, 'failed');
  check(failed.statusReason?.text === 'image_scope_mismatch' && !failed.output?.length, 'failure reason');
  await delivered('b', failed);
  check(!invalidHook && received.size === 3, 'unexpected webhook or duplicate delivery');

  step('Consent revoked during a transient webhook failure blocks subsequent access');
  revokeOnRetry = permit;
  const last = await submit('b', bad);
  await waitFor('revocation on first attempt', 80_000, () => revokedTask === last.id);
  check((await call('b', 'Subscription/' + second.id)).status === 'active', 'unexpected cancellation');
  await call('a', reportRef, [403]);
  await call('a', 'Task/' + completed.id, [403]);
  await call('b', 'Task/' + last.id, [403]);
  await submit('a', good, idempotency, 403);
}

let running = false;
const discovery = {
  issuer, jwks_uri: issuer + '/jwks', response_types_supported: ['code'],
  subject_types_supported: ['public'], id_token_signing_alg_values_supported: ['RS256'],
};
async function serve(req, res) {
  const send = (status, text = '', contentType = 'text/plain') =>
    res.writeHead(status, { 'Content-Type': contentType, 'Cache-Control': 'no-store' }).end(text);
  if (req.method === 'POST' && (req.url === '/hooks/a' || req.url === '/hooks/b')) {
    const status = await hook(req, req.url.at(-1));
    if (status !== 204 && status !== 503) invalidHook = true;
    return send(status);
  }
  if (req.method !== 'GET') return send(405);
  switch (req.url) {
    case '/health': return send(200, 'OK');
    case '/verify':
      return !running && !invalidHook && received.size === 3 && revokedTask
        ? send(200, 'OK') : send(500, 'FAIL');
    case '/.well-known/openid-configuration':
    case '/.well-known/oauth-authorization-server': return send(200, JSON.stringify(discovery), 'application/json');
    case '/jwks': return send(200, JSON.stringify({ keys: [signingKey] }), 'application/json');
    case '/run': {
      if (running) return send(409, 'BUSY');
      running = true;
      const checks = [];
      try {
        await run(checks);
        return send(200, checks.map(label => 'PASS ' + label).join('\n') + '\n');
      } catch (error) {
        const reason = error instanceof CheckFailed ? error.message : 'request or configuration error';
        return send(500, 'FAIL ' + checks.at(-1) + ' - ' + reason + '\n');
      } finally {
        running = false;
      }
    }
    default: return send(404);
  }
}

createServer((req, res) => serve(req, res).catch(() => res.writeHead(500).end())).listen(3000, '0.0.0.0');
