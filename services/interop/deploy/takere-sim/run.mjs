import { spawnSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { copyFileSync, mkdirSync, unlinkSync, rmdirSync } from 'node:fs';
import { join } from 'node:path';

const cwd = fileURLToPath(new URL('../../', import.meta.url));
const random = () => randomBytes(32).toString('hex');
const digest = value => createHash('sha256').update(value).digest('hex');
const project = 'heal-takere-' + random().slice(0, 12);
const gateway = random();
const worker = random();
const env = {
  ...process.env, COMPOSE_DISABLE_ENV_FILE: '1',
  HEAL_GATEWAY_SERVICE_TOKEN: gateway, HEAL_ML_SERVICE_TOKEN: worker,
  HEAL_FHIR_SERVICE_TOKENS: 'gateway:' + digest(gateway) + ',ml-platform:' + digest(worker),
  HEAL_POSTGRES_PASSWORD: random(), HEAL_GATEWAY_DB_PASSWORD: random(), HEAL_FHIR_DB_PASSWORD: random(),
  HEAL_STORAGE_ACCESS_KEY: random().slice(0, 20), HEAL_STORAGE_SECRET_KEY: random(),
  HEAL_EXPORT_ENABLED: 'false', HEAL_JOBS_TRIGGER_TOKENS: '', HEAL_ML_WORKER_ENABLED: 'true',
  HEAL_SMART_ISSUER: '', HEAL_SMART_AUTHORIZATION_ENDPOINT: '', HEAL_SMART_TOKEN_ENDPOINT: '',
  HEAL_EXPORT_SERVICE_TOKEN: '', HEAL_EXPORT_PSEUDONYM_KEY: '', SIM_SECRET_A: random(), SIM_SECRET_B: random(),
};
function docker(...args) {
  const child = spawnSync('docker', args, { cwd, env, stdio: 'inherit' });
  if (child.status !== 0) throw new Error('Docker operation failed');
}
const compose = (...args) => docker('compose', '-p', project, '-f', '../../docker-compose.interop.yml',
  '-f', 'deploy/takere-sim/compose.yml', ...args);

if (!process.argv.includes('--skip-build')) {
  docker('run', '--rm', '-v', cwd.replace(/[\\/]$/, '') + ':/src', '-w', '/src', '-v', 'heal-m2:/root/.m2',
    'maven:3.9-eclipse-temurin-21', 'mvn', '-B', '-q', '-pl',
    'heal-fhir-server-extensions,heal-interop-gateway,heal-ml-worker,heal-internal-jobs',
    '-am', '-DskipTests', 'package');
}
console.log('Synthetic project', project);
// Snapshot the jars so subsequent Maven builds cannot change a running JVM's classpath.
const dir = join(cwd, 'target', project);
const jars = ['gateway', 'worker', 'jobs'];
mkdirSync(dir, { recursive: true });
try {
  for (const [i, name] of ['heal-interop-gateway', 'heal-ml-worker', 'heal-internal-jobs'].entries()) {
    copyFileSync(join(cwd, name, 'target', name + '-0.1.0-SNAPSHOT.jar'), join(dir, jars[i] + '.jar'));
  }
  compose('up', '--no-build', '-d', 'simulator');
  compose('exec', '-T', 'simulator', 'node', '--input-type=module', '-e', `
    const { setTimeout: pause } = await import('node:timers/promises');
    for (let attempt = 0; attempt < 60; attempt++) {
      try {
        const ready = await fetch('http://127.0.0.1:3000/health', { signal: AbortSignal.timeout(1000) });
        if (ready.ok) break;
      } catch { /* The simulator generates a fresh signing key at startup. */ }
      await pause(250);
    }
    const response = await fetch('http://127.0.0.1:3000/run', { signal: AbortSignal.timeout(420000) });
    console.log(await response.text());
    if (!response.ok) process.exitCode = 1;
  `);
  // Verify negative cases from the durable queue, instead of treating silence during a sleep as success.
  compose('exec', '-T', 'postgres', 'psql', '-U', 'heal_admin', '-d', 'heal_gateway', '-v', 'ON_ERROR_STOP=1', '-c', `
    DO $$
    BEGIN
      FOR attempt IN 1..60 LOOP
        IF (SELECT count(*) = 5
              AND count(*) FILTER (WHERE state = 'delivered' AND attempts = 1) = 2
              AND count(*) FILTER (WHERE state = 'delivered' AND attempts = 2) = 1
              AND count(*) FILTER (WHERE state = 'suppressed' AND attempts = 1) = 1
              AND count(*) FILTER (WHERE state = 'suppressed' AND attempts = 2) = 1
            FROM (SELECT DISTINCT ON (task_id) state, attempts FROM takere_delivery
                  ORDER BY task_id, task_version::numeric DESC) latest)
           AND NOT EXISTS (SELECT FROM takere_delivery WHERE state IN ('pending', 'failed'))
        THEN RETURN;
        END IF;
        PERFORM pg_sleep(0.5);
      END LOOP;
      RAISE EXCEPTION 'Unexpected delivery states';
    END $$;
  `);
  compose('exec', '-T', 'simulator', 'node', '--input-type=module', '-e', `
    const result = await fetch('http://127.0.0.1:3000/verify', { signal: AbortSignal.timeout(5000) });
    if (!result.ok) process.exitCode = 1;
  `);
  console.log('PASS Three signed notifications, cancellation suppressed, retry suppressed after revocation');
} catch {
  console.error('Simulation failed');
  process.exitCode = 1;
  if (process.argv.includes('--inspect-failure')) {
    console.error('Keeping the isolated project for 5 minutes for inspection.');
    await new Promise(resolve => setTimeout(resolve, 300000));
  }
} finally {
  compose('down', '--volumes', '--timeout', '5');
  for (const jar of jars) {
    try { unlinkSync(join(dir, jar + '.jar')); } catch (error) { if (error.code !== 'ENOENT') throw error; }
  }
  rmdirSync(dir);
}
