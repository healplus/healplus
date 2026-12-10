import type { ClinicalAnalysisResult, Evaluation } from '../../lib/types';

type Evolution = ClinicalAnalysisResult['evolution'];

function normalize(value: string) {
  return value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .trim();
}

export function sameWoundRegion(left: Evaluation, right: Evaluation) {
  const region = normalize(left.woundLocation || '');
  return Boolean(region && left.patientId === right.patientId && region === normalize(right.woundLocation || ''));
}

export function formatRecordedDimensions(tissue?: string) {
  if (!tissue) return 'Não informadas em cm';
  const dimensions = [...tissue.matchAll(/(?:^|\|)\s*(comprimento|largura|profundidade):\s*(\d+(?:[.,]\d+)?)\s*cm(?=\s*(?:\||$))/gi)];
  return dimensions.length ? dimensions.map(([, label, value]) => `${label} ${value.replace('.', ',')} cm`).join(' · ') : 'Não informadas em cm';
}

function comparePain(current?: Evaluation | null, previous?: Evaluation | null): Evolution['painTrend'] {
  if (!current || !previous) return 'unknown';
  // Missing or non-numeric pain is "unknown": NaN must not fall through to "stable".
  if (!Number.isFinite(current.painLevel) || !Number.isFinite(previous.painLevel)) return 'unknown';
  const delta = current.painLevel - previous.painLevel;
  if (delta >= 2) return 'increased';
  if (delta <= -2) return 'decreased';
  return 'stable';
}

function compareExudate(current?: Evaluation | null, previous?: Evaluation | null): Evolution['exudateTrend'] {
  if (!current || !previous) return 'unknown';
  const currentExudate = normalize(`${current.exudateAmount} ${current.exudateType}`);
  const previousExudate = normalize(`${previous.exudateAmount} ${previous.exudateType}`);
  if (!currentExudate || !previousExudate) return 'unknown';
  return currentExudate === previousExudate ? 'stable' : 'changed';
}

function compareRegion(current?: Evaluation | null, previous?: Evaluation | null): Evolution['regionComparison'] {
  if (!current || !previous) return 'unknown';
  const currentRegion = normalize(current.woundLocation);
  const previousRegion = normalize(previous.woundLocation);
  if (!currentRegion || !previousRegion) return 'unknown';
  return currentRegion === previousRegion ? 'same' : 'different';
}

function inferGeneralTrend(painTrend: Evolution['painTrend'], exudateTrend: Evolution['exudateTrend'], previous?: Evaluation | null): Evolution['generalTrend'] {
  if (!previous) return 'insufficient_data';
  if (painTrend === 'increased') return 'possible_worsening';
  if (painTrend === 'decreased' && exudateTrend === 'stable') return 'possible_improvement';
  if (painTrend === 'stable' && exudateTrend === 'stable') return 'stable';
  return 'insufficient_data';
}

function timeOf(value?: string) {
  if (!value) return Number.NaN;
  return new Date(value).getTime();
}

/**
 * The closest earlier assessment of the same wound region. A wound has no identifier in the data
 * model, so the region is the only link: without a registered region, a valid date on both sides, or
 * a match, there is no comparison. Returning another region's assessment would present a different
 * wound as the same one.
 */
export function findPreviousRelatedAssessment(current: Evaluation | null, history: Evaluation[]) {
  if (!current) return null;
  const region = normalize(current.woundLocation || '');
  const currentTime = timeOf(current.date);
  if (!region || Number.isNaN(currentTime)) return null;

  const candidates = history
    .filter(item => item.id !== current.id)
    .filter(item => sameWoundRegion(current, item))
    .map(item => ({ item, time: timeOf(item.date) }))
    .filter(({ time }) => !Number.isNaN(time) && time < currentTime)
    .sort((left, right) => right.time - left.time);

  return candidates[0]?.item ?? null;
}

export function buildWoundEvolution(current: Evaluation | null, history: Evaluation[]): Evolution {
  const previous = findPreviousRelatedAssessment(current, history);
  const painTrend = comparePain(current, previous);
  const exudateTrend = compareExudate(current, previous);
  const regionComparison = compareRegion(current, previous);
  const generalTrend = inferGeneralTrend(painTrend, exudateTrend, previous);

  if (!previous) {
    return {
      hasPreviousAssessment: false,
      painTrend,
      exudateTrend,
      regionComparison,
      generalTrend,
      summary: 'Nao ha avaliacoes anteriores suficientes para comparacao evolutiva.'
    };
  }

  const painCopy =
    painTrend === 'increased'
      ? 'dor aumentou'
      : painTrend === 'decreased'
        ? 'dor diminuiu'
        : painTrend === 'stable'
          ? 'dor permaneceu estavel'
          : 'tendencia de dor indefinida';
  const exudateCopy = exudateTrend === 'changed' ? 'houve mudanca no exsudato' : exudateTrend === 'stable' ? 'exsudato permaneceu estavel' : 'exsudato sem comparacao segura';

  return {
    hasPreviousAssessment: true,
    previousAssessmentId: previous.id,
    previousAssessmentDate: previous.date,
    painTrend,
    exudateTrend,
    regionComparison,
    generalTrend,
    summary: `Comparado com ${previous.date || 'avaliacao anterior'}, ${painCopy} e ${exudateCopy}. ${
      regionComparison === 'different' ? 'A regiao registrada mudou, entao a comparacao pode nao ser equivalente.' : 'A regiao registrada permanece equivalente.'
    }`
  };
}
