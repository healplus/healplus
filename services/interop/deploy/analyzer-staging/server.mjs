import { createServer } from 'node:http';
import { serve, clinical } from './staging-routes.mjs';

const port = Number(process.env.STAGING_PORT || 4175);
const supabase = new URL(process.env.SUPABASE_URL);
if (supabase.username || supabase.password || supabase.search ||
    (supabase.protocol !== 'https:' && !(supabase.protocol === 'http:' && ['localhost', '127.0.0.1'].includes(supabase.hostname)))) {
  throw new Error('Informe a URL pública do Supabase em SUPABASE_URL.');
}
const headers = {
  'Cache-Control': 'no-store',
  'Referrer-Policy': 'no-referrer',
  'X-Content-Type-Options': 'nosniff'
};
const server = createServer((req, res) => {
  if (![`localhost:${port}`, `127.0.0.1:${port}`].includes(req.headers.host)) {
    res.writeHead(403, headers).end();
  } else if (req.url.startsWith('/api/clinical/')) {
    return clinical(req, res, headers);
  } else if (req.method !== 'GET') {
    res.writeHead(405, headers).end();
  } else if (req.url === '/swagger') {
    res.writeHead(302, { ...headers, Location: '/swagger/' }).end();
  } else {
    return serve(req, res, headers, supabase.origin);
  }
});
server.on('error', () => {
  console.error('Falha ao iniciar o servidor de staging.');
  process.exitCode = 1;
});
server.listen(port, '127.0.0.1', () => console.log(`Staging em http://127.0.0.1:${port}`));
