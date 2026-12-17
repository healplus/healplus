import { useEffect, useState } from 'react';
import { Braces, RefreshCw } from 'lucide-react';

export function DeveloperPanel() {
  const [attempt, retry] = useState(0);
  const [status, setStatus] = useState('Verificando…');
  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => controller.abort(), 6000);
    let active = true;
    setStatus('Verificando…');
    void fetch('/api/clinical/health', {signal:controller.signal, cache:'no-store'})
      .then(async response => {
        const ok = response.ok && (await response.json()).service === 'heal-clinical-api';
        if (active) setStatus(ok ? 'Disponível' : 'Indisponível');
      })
      .catch(() => { if (active) setStatus('Sem conexão'); })
      .finally(() => window.clearTimeout(timer));
    return () => { active = false; window.clearTimeout(timer); controller.abort(); };
  }, [attempt]);
  return <section className="developer" aria-label="Ambiente de desenvolvimento">
    <Braces size={22}/><strong>API Java</strong><span>Staging</span>
    <span role="status">{status}</span>
    <button type="button" aria-label="Verificar API novamente" disabled={status === 'Verificando…'} onClick={() => retry(value=>value+1)}><RefreshCw size={16}/></button>
    <a href="/swagger/" target="_blank" rel="noopener noreferrer">Swagger</a><a href="/openapi.json" target="_blank" rel="noopener noreferrer">OpenAPI JSON</a>
  </section>;
}
