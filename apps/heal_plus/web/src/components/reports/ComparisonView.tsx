import { useEffect } from 'react';
import { ArrowDown, ArrowRight, ArrowUp, Image as ImageIcon, LineChart, BrainCircuit, Loader2, Sparkles, AlertTriangle } from 'lucide-react';
import { useAuth } from '../../app/providers/AuthProvider';
import { AiAnalysisDialogs } from '../../features/ai-analysis/AiAnalysisDialogs';
import { buildComparisonAnalysisPrompt } from '../../features/ai-analysis/analysisPrompts';
import { useClinicalAiAnalysis, type AnalysisSource } from '../../features/ai-analysis/useClinicalAiAnalysis';

import { EvaluationRevisionHistory } from '../../features/patients/EvaluationRevisionHistory';
import { sameWoundRegion } from '../../services/heal-analyzer/woundEvolutionService';
import { formatRecordedDimensions } from '../../services/heal-analyzer/woundEvolutionService';
import { formatDate } from '../../lib/date';
import { estimateRoisAreaPercent } from '../../lib/roi';
import type { Evaluation, Patient } from '../../lib/types';
import { RoiImageOverlay } from '../roi/RoiImageOverlay';
import { Badge } from '../ui/Badge';
import { Card } from '../ui/Card';
import { MarkdownRenderer } from '../ui/MarkdownRenderer';
import { ModelSelector } from '../ui/ModelSelector';

interface ComparisonViewProps {
  patient: Patient;
  evaluationA: Evaluation;
  evaluationB: Evaluation;
  allEvaluations?: Evaluation[];
}

export function ComparisonView({ patient, evaluationA, evaluationB, allEvaluations = [] }: ComparisonViewProps) {
  const areaA = estimateRoisAreaPercent(evaluationA.images[0]?.rois || []);
  const areaB = estimateRoisAreaPercent(evaluationB.images[0]?.rois || []);
  const comparable = sameWoundRegion(evaluationA, evaluationB);
  const painDelta = comparable && Number.isFinite(evaluationA.painLevel) && Number.isFinite(evaluationB.painLevel)
    ? evaluationB.painLevel - evaluationA.painLevel : null;
  const sequence = (allEvaluations.length ? allEvaluations : [evaluationA, evaluationB])
    .filter(item => sameWoundRegion(evaluationA, item));

  const { user } = useAuth();
  const ai = useClinicalAiAnalysis(user?.id);
  const resetAnalysis = ai.reset;

  useEffect(() => {
    resetAnalysis();
  }, [evaluationA.id, evaluationB.id, resetAnalysis]);

  const handleGenerateAnalysis = () => {
    if (!comparable) return;
    ai.generate({
      prompt: buildComparisonAnalysisPrompt(evaluationA, evaluationB, null, null)
    });
  };

  return (
    <div className="space-y-6">
      <Card>
        <div className="flex flex-col justify-between gap-4 lg:flex-row lg:items-start">
          <div>
            <p className="text-xs font-black uppercase tracking-[0.18em] text-heal-muted dark:text-zinc-500">Comparativo clínico</p>
            <h2 className="mt-1 report-title text-2xl font-black text-heal-ink dark:text-white">{patient.name}</h2>
            <p className="mt-2 max-w-3xl text-sm leading-6 text-heal-muted dark:text-zinc-400">{comparable
              ? 'Confirme se os registros são da mesma ferida. A cobertura da ROI depende do enquadramento de cada foto.'
              : 'Selecione registros do mesmo paciente e da mesma região para comparar a evolução.'}</p>
          </div>
          <div className="grid grid-cols-2 gap-2 sm:min-w-[260px]">
            <DeltaPill label="Variação de dor" value={painDelta === null ? 'Indisponível' : formatDelta(painDelta, ' ponto')} trend={painDelta ?? 0} />
          </div>
        </div>

        <div className="mt-5 grid gap-5 lg:grid-cols-2 lg:items-stretch">
          <CompareCard title="Antes" evaluation={evaluationA} area={areaA} ownerId={user?.uid} />
          <CompareCard title="Agora" evaluation={evaluationB} area={areaB} ownerId={user?.uid} />
        </div>
      </Card>

      <section className="grid gap-6 xl:grid-cols-[1fr_420px] min-w-0">
        <Card className="min-w-0 flex flex-col h-full">
          <div className="flex items-center gap-3">
            <div className="flex h-11 w-11 items-center justify-center rounded-2xl bg-heal-softBlue text-heal-blue dark:bg-blue-950/40">
              <LineChart className="h-5 w-5" />
            </div>
            <div>
              <p className="text-xs font-black uppercase tracking-[0.18em] text-heal-muted dark:text-zinc-500">Sequencia</p>
              <h3 className="text-lg font-black text-heal-ink dark:text-white">Área visual estimada</h3>
            </div>
          </div>
          <div className="mt-5 flex flex-grow h-auto items-end gap-3 overflow-x-auto rounded-2xl bg-heal-canvas p-4 dark:bg-zinc-950 min-h-[176px] pb-5">
            {sequence.map(evaluation => {
              const area = estimateRoisAreaPercent(evaluation.images[0]?.rois || []);
              const height = Math.min(100, area);
              const selected = evaluation.id === evaluationA.id || evaluation.id === evaluationB.id;
              return (
                <div key={evaluation.id} className="flex min-w-20 flex-1 flex-col items-center justify-end gap-2 h-[180px]">
                  {area > 0 ? (
                    <div aria-hidden="true" className={`w-full rounded-t-2xl ${selected ? 'bg-heal-blue' : 'bg-heal-teal'}`} style={{ height: `${height}%` }} />
                  ) : null}
                  <p className="text-xs">{area > 0 ? `${area.toFixed(1)}% da foto` : 'Sem ROI'}</p>
                  <p className="text-center text-[11px] font-black text-heal-muted dark:text-zinc-400">{formatDate(evaluation.date)}</p>
                </div>
              );
            })}
          </div>
        </Card>

        <Card>
          <p className="text-xs font-black uppercase tracking-[0.18em] text-heal-muted dark:text-zinc-500">TIMERS</p>
          <h3 className="mt-1 text-lg font-black text-heal-ink dark:text-white">Comparativo clínico</h3>
          <div className="mt-4 space-y-3">
            <ClinicalRow label="T" title="Tecido" before={evaluationA.timers.tissue} after={evaluationB.timers.tissue} />
            <ClinicalRow label="I" title="Inflamação / infecção" before={evaluationA.timers.infection} after={evaluationB.timers.infection} />
            <ClinicalRow label="M" title="Umidade" before={evaluationA.timers.moisture} after={evaluationB.timers.moisture} />
            <ClinicalRow label="E" title="Bordas" before={evaluationA.timers.edge} after={evaluationB.timers.edge} />
          </div>
        </Card>
      </section>

      {comparable ? (
      <Card className="no-print">
        <div className="rounded-2xl border border-heal-blue/20 bg-heal-softBlue/10 p-5 dark:border-blue-500/20 dark:bg-blue-950/20">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-heal-softBlue text-heal-blue dark:bg-blue-950/40">
              <BrainCircuit className="h-5 w-5" />
            </div>
            <div className="flex-grow flex flex-col md:flex-row md:items-center md:justify-between gap-2">
              <div>
                <p className="text-xs font-black uppercase tracking-wide text-heal-blue">Análise de IA Generativa</p>
                <h4 className="text-sm font-bold text-heal-ink dark:text-white">Parecer Clínico Evolutivo</h4>
              </div>
              <div className="no-print">
                <ModelSelector
                  value={ai.source}
                  onChange={value => ai.setSource(value as AnalysisSource)}
                  align="right"
                />
                {ai.source === 'byok' ? (
                  <button
                    type="button"
                    onClick={ai.openProviderDialog}
                    className="ml-2 text-xs font-bold text-heal-blue underline-offset-2 hover:underline"
                  >
                    {ai.providerConfig ? 'Conta de IA' : 'Conectar conta de IA'}
                  </button>
                ) : null}
              </div>
            </div>
          </div>

          {ai.result ? (
            <div className="mt-4 animate-fade-in">
              <div className="text-sm leading-relaxed text-slate-700 dark:text-zinc-300">
                <MarkdownRenderer text={ai.result} />
              </div>
              <div className="mt-4 flex items-center justify-between gap-3 border-t border-heal-line/40 dark:border-zinc-800/40 pt-4">
                <p className="text-[11px] text-heal-muted dark:text-zinc-500 font-medium">
                  Aviso: Esta análise é gerada por inteligência artificial para apoio clínico e deve ser validada por um profissional de saúde.
                </p>
                <button
                  onClick={handleGenerateAnalysis}
                  className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-heal-blue/20 bg-white dark:bg-zinc-900 text-xs font-bold text-heal-blue cursor-pointer hover:bg-heal-softBlue/30 transition-colors"
                >
                  <Sparkles className="h-3 w-3" />
                  Regerar
                </button>
              </div>
            </div>
          ) : (
            <div className="mt-4 flex flex-col items-center py-4 text-center">
              {ai.loading ? (
                <div className="flex flex-col items-center gap-2">
                  <Loader2 className="h-6 w-6 animate-spin text-heal-blue" />
                  <p className="text-xs font-semibold text-heal-muted dark:text-zinc-400">Analisando evolução clínica da lesão...</p>
                </div>
              ) : (
                <>
                  <p className="text-xs text-heal-muted dark:text-zinc-400 mb-4 max-w-md">
                    Gere uma análise comparativa completa da evolução da ferida (variação de dor, exsudato e leito) com parecer clínico usando inteligência artificial.
                  </p>
                  <button
                    onClick={handleGenerateAnalysis}
                    className="flex items-center gap-2 px-5 py-2.5 rounded-full bg-heal-blue hover:bg-heal-blueDark text-slate-950 text-xs font-bold shadow-md cursor-pointer transition-all hover:scale-[1.02] active:scale-[0.98]"
                  >
                    <Sparkles className="h-4 w-4" />
                    Gerar Comparativo por IA
                  </button>
                </>
              )}

              {ai.error && (
                <div className="mt-3 flex items-center gap-2 text-xs font-semibold text-red-500 bg-red-500/10 px-3 py-2 rounded-lg border border-red-500/20">
                  <AlertTriangle className="h-4 w-4" />
                  <span>{ai.error}</span>
                </div>
              )}
            </div>
          )}
        </div>
      </Card>
      ) : null}
      <AiAnalysisDialogs analysis={ai} />
    </div>
  );
}

function CompareCard({ title, evaluation, area, ownerId }: { title: string; evaluation: Evaluation; area: number; ownerId?: string }) {
  const image = evaluation.images[0];

  return (
    <article className="rounded-2xl border border-heal-line bg-heal-canvas p-4 dark:border-zinc-800 dark:bg-zinc-950">
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <Badge tone={title === 'Antes' ? 'amber' : 'blue'}>{title}</Badge>
        <Badge tone="slate">{formatDate(evaluation.date)}</Badge>
        <Badge tone={evaluation.painLevel >= 7 ? 'red' : evaluation.painLevel >= 4 ? 'amber' : 'green'}>Dor {evaluation.painLevel}/10</Badge>
      </div>
      <div className={image ? 'relative aspect-[4/3] overflow-hidden rounded-2xl bg-slate-950' : 'surface'}>
        {image ? (
          <>
            <img src={image.downloadURL} alt="" className="h-full w-full object-contain" />
            <RoiImageOverlay rois={image.rois} />
          </>
        ) : (
          <div className="flex h-full items-center justify-center text-sm font-semibold text-heal-muted">
            <ImageIcon className="mr-2 h-5 w-5" />
            Sem imagem
          </div>
        )}
      </div>
      <dl className="mt-4 grid gap-2 text-sm">
        <InfoRow label="Local" value={evaluation.woundLocation} />
        <InfoRow label="Exsudato" value={[evaluation.exudateAmount, evaluation.exudateType].filter(Boolean).join(' · ') || 'Não informado'} />
        <InfoRow label="Origem" value="Registro profissional" />
        <InfoRow label="Medidas" value={formatRecordedDimensions(evaluation.timers?.tissue)} />
        <InfoRow label="Cobertura ROI" value={area ? `${area.toFixed(1)}% da imagem` : 'Sem ROI suficiente'} />
      </dl>
      {ownerId ? <EvaluationRevisionHistory ownerId={ownerId} evaluationId={evaluation.id} /> : null}
    </article>
  );
}

function ClinicalRow({ label, title, before, after }: { label: string; title: string; before: string; after: string }) {
  const changed = Boolean(before?.trim() && after?.trim() && summarize(before) !== summarize(after));
  return (
    <div className="rounded-2xl border border-heal-line bg-heal-canvas p-3 dark:border-zinc-800 dark:bg-zinc-950">
      <div className="mb-2 flex items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <span className="flex h-8 w-8 items-center justify-center rounded-xl bg-heal-softBlue text-sm font-black text-heal-blue dark:bg-blue-950/40">{label}</span>
          <p className="text-sm font-black text-heal-ink dark:text-white">{title}</p>
        </div>
        {changed ? <ArrowRight aria-hidden="true" className="h-4 w-4 text-heal-blue" /> : null}
      </div>
      <p className="text-xs leading-5 text-heal-muted dark:text-zinc-400">
        <strong>Antes:</strong> {summarize(before)}
      </p>
      <p className="mt-1 text-xs leading-5 text-heal-muted dark:text-zinc-400">
        <strong>Agora:</strong> {summarize(after)}
      </p>
    </div>
  );
}

function InfoRow({ label, value }: { label: string; value: string }) {
  return (
    <div className="grid grid-cols-[88px_1fr] gap-3">
      <dt className="font-semibold text-heal-muted dark:text-zinc-400">{label}</dt>
      <dd className="font-bold text-heal-ink dark:text-white">{value}</dd>
    </div>
  );
}

function DeltaPill({ label, value, trend }: { label: string; value: string; trend: number }) {
  const Icon = trend < 0 ? ArrowDown : trend > 0 ? ArrowUp : ArrowRight;
  const tone = trend < 0 ? 'bg-emerald-50 text-heal-teal dark:bg-emerald-950/40' : trend > 0 ? 'bg-amber-50 text-heal-warning dark:bg-amber-950/40' : 'bg-slate-100 text-slate-600 dark:bg-zinc-800 dark:text-zinc-300';
  return (
    <div className={`rounded-2xl px-3 py-2 ${tone}`}>
      <p className="text-[11px] font-black uppercase tracking-[0.12em]">{label}</p>
      <p className="mt-1 inline-flex items-center gap-1 text-sm font-black">
        <Icon className="h-4 w-4" />
        {value}
      </p>
    </div>
  );
}

function formatDelta(value: number, suffix: string) {
  if (value === 0) return 'estável';
  const formatted = Math.abs(value).toFixed(suffix === '%' ? 1 : 0);
  if (suffix === '%') return `${value > 0 ? '+' : '-'}${formatted}%`;
  return `${value > 0 ? '+' : '-'}${formatted}${suffix}${formatted === '1' ? '' : 's'}`;
}

function summarize(value: string) {
  if (!value) return 'Não informado';
  const firstParts = value
    .split('|')
    .map(item => item.trim())
    .filter(Boolean)
    .slice(0, 2)
    .join(' | ');
  return firstParts || 'Não informado';
}
