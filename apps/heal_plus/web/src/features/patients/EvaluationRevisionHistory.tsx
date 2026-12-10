import { useState } from 'react';

import { supabase } from '../../lib/supabase';

const fieldLabels: Record<string, string> = {
  date: 'Data',
  wound_location: 'Região',
  wound_etiology: 'Tipo de lesão',
  pain_level: 'Dor (0 a 10)',
  exudate_amount: 'Quantidade de exsudato',
  exudate_type: 'Tipo de exsudato',
  border_characteristics: 'Bordas',
  periwound_skin: 'Pele perilesional',
  infection_signs: 'Sinais de infecção',
  timers: 'TIMERS',
  comorbidities: 'Comorbidades',
  medications: 'Medicamentos',
  notes: 'Observações',
  care_plan: 'Plano de cuidado',
  images: 'Imagem ou ROI'
};

function formatPrior(value: unknown): string {
  if (Array.isArray(value)) return value.map(formatPrior).join(', ') || 'Sem itens registrados';
  if (value && typeof value === 'object') {
    return Object.values(value).filter(item => typeof item === 'string' && item.trim()).join(' | ') || 'Sem dados registrados';
  }
  if (typeof value === 'number') return String(value);
  return typeof value === 'string' && value.trim() ? value : 'Não informado';
}

interface Revision {
  revision_no: number;
  changed_at: string;
  changed_by: string;
  reason: string;
  previous: Record<string, unknown>;
}

interface ReviewedAnalysis {
  id: string;
  reviewed_at: string;
  contract_version: string | null;
  model_version: string | null;
}

const dateTime = new Intl.DateTimeFormat('pt-BR', { dateStyle: 'short', timeStyle: 'short' });

export function EvaluationRevisionHistory({ ownerId, evaluationId }: { ownerId: string; evaluationId: string }) {
  const [revisions, setRevisions] = useState<Revision[]>();
  const [analyses, setAnalyses] = useState<ReviewedAnalysis[]>();
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState(false);

  async function load() {
    if (loading) return;
    setLoading(true);
    setFailed(false);
    try {
      const [history, results] = await Promise.all([
        supabase.from('evaluation_revisions')
          .select('revision_no, changed_at, changed_by, reason, previous')
          .eq('evaluation_id', evaluationId).eq('user_id', ownerId)
          .order('revision_no', { ascending: false }).limit(20),
        supabase.from('analysis_results')
          .select('id, reviewed_at, contract_version:result_data->>analyzerContractVersion, model_version:result_data->>analyzerModelVersion')
          .eq('assessment_id', evaluationId).eq('user_id', ownerId)
          .not('reviewed_at', 'is', null).order('reviewed_at', { ascending: false }).limit(20)
      ]);
      if (history.error || results.error) throw new Error();
      setRevisions(history.data);
      setAnalyses(results.data as ReviewedAnalysis[]);
    } catch {
      setFailed(true);
    } finally {
      setLoading(false);
    }
  }

  return (
    <details className="mt-4 text-sm" onToggle={event => {
      if (event.currentTarget.open && !revisions && !failed) void load();
    }}>
      <summary className="w-fit cursor-pointer font-semibold text-heal-blue underline underline-offset-2">Histórico e autoria</summary>
      {loading ? <p role="status" className="mt-2">Carregando histórico…</p> : null}
      {failed ? (
        <p role="alert" className="mt-2">
          O histórico está indisponível.{' '}
          <button type="button" className="underline" onClick={() => void load()}>Tentar novamente</button>
        </p>
      ) : null}
      {revisions && analyses ? (
        <div className="mt-3 space-y-3">
          {!revisions.length && !analyses.length ? <p>Nenhuma correção ou análise revisada registrada.</p> : null}
          {revisions.length === 20 || analyses.length === 20 ? <p>Exibindo até 20 registros recentes de cada tipo.</p> : null}
          {revisions.map(revision => (
            <article key={revision.revision_no} className="space-y-1 border-t border-heal-line pt-2 dark:border-zinc-800">
              <p className="font-semibold">Correção {revision.revision_no} · {dateTime.format(new Date(revision.changed_at))}</p>
              <p>Autoria: {revision.changed_by === ownerId ? 'sua conta profissional' : revision.changed_by}</p>
              <p className="break-words">Motivo: {revision.reason}</p>
              <ul className="list-disc space-y-1 pl-5">
                {Object.entries(revision.previous).map(([field, value]) => (
                  <li key={field} className="break-words">
                    {fieldLabels[field] || field}: {field === 'images' ? 'alteração registrada' : `valor anterior: ${formatPrior(value)}`}
                  </li>
                ))}
              </ul>
            </article>
          ))}
          {analyses.map(analysis => (
            <article key={analysis.id} className="border-t border-heal-line pt-2 dark:border-zinc-800">
              <p className="font-semibold">Resultado automático · revisado em {dateTime.format(new Date(analysis.reviewed_at))}</p>
              <p>Modelo {analysis.model_version || 'indisponível'} · Contrato {analysis.contract_version || 'indisponível'}</p>
            </article>
          ))}
        </div>
      ) : null}
    </details>
  );
}
