import { describe, expect, it } from 'vitest';

import { buildWoundEvolution, formatRecordedDimensions, findPreviousRelatedAssessment } from '../../services/heal-analyzer/woundEvolutionService';
import type { Evaluation } from '../../lib/types';

function evaluation(overrides: Partial<Evaluation>): Evaluation {
  return {
    id: 'e-current',
    patientId: 'p-1',
    patientName: 'Paciente Sintético',
    date: '2026-12-09',
    woundLocation: 'Calcanhar esquerdo',
    woundEtiology: 'Úlcera Venosa',
    painLevel: 4,
    exudateAmount: 'Moderado',
    exudateType: 'Seroso',
    borderCharacteristics: '',
    periwoundSkin: '',
    infectionSigns: [],
    ...overrides,
  } as Evaluation;
}

describe('comparação longitudinal', () => {
  const current = evaluation({});

  it('escolhe a avaliação anterior mais próxima da mesma região, ignorando acentos e caixa', () => {
    const history = [
      evaluation({ id: 'old', date: '2026-11-01', woundLocation: 'calcanhar ESQUERDO' }),
      evaluation({ id: 'near', date: '2026-12-01', woundLocation: 'Calcanhar esquerdo' }),
    ];
    expect(findPreviousRelatedAssessment(current, history)?.id).toBe('near');
  });

  it('não compara com outra região: sem avaliação relacionada, não há comparação', () => {
    const history = [evaluation({ id: 'other', date: '2026-12-01', woundLocation: 'Sacro' })];
    expect(findPreviousRelatedAssessment(current, history)).toBeNull();
    const evolution = buildWoundEvolution(current, history);
    expect(evolution.hasPreviousAssessment).toBe(false);
    expect(evolution.generalTrend).toBe('insufficient_data');
  });

  it('não usa avaliação futura, sem data, de outro paciente ou a própria avaliação', () => {
    const history = [
      evaluation({ id: 'future', date: '2027-01-01' }),
      evaluation({ id: 'undated', date: '' }),
      evaluation({ id: 'invalid', date: 'ontem' }),
      evaluation({ id: 'stranger', date: '2026-12-01', patientId: 'p-2' }),
      current,
    ];
    expect(findPreviousRelatedAssessment(current, history)).toBeNull();
  });

  it('não compara quando a avaliação atual não tem região ou data válidas', () => {
    const history = [evaluation({ id: 'prev', date: '2026-12-01' })];
    expect(findPreviousRelatedAssessment(evaluation({ woundLocation: '' }), history)).toBeNull();
    expect(findPreviousRelatedAssessment(evaluation({ date: '' }), history)).toBeNull();
  });

  it('dado de dor ausente ou inválido é "unknown", nunca "stable"', () => {
    const previous = evaluation({ id: 'prev', date: '2026-12-01' });
    for (const painLevel of [Number.NaN, undefined as unknown as number]) {
      const evolution = buildWoundEvolution(evaluation({ painLevel }), [previous]);
      expect(evolution.painTrend).toBe('unknown');
      expect(evolution.generalTrend).toBe('insufficient_data');
    }
    const missingPrevious = buildWoundEvolution(current, [evaluation({ id: 'prev', date: '2026-12-01', painLevel: undefined as unknown as number })]);
    expect(missingPrevious.painTrend).toBe('unknown');
  });

  it('classifica a variação de dor com limiar de 2 pontos', () => {
    const previous = (painLevel: number) => [evaluation({ id: 'prev', date: '2026-12-01', painLevel })];
    expect(buildWoundEvolution(evaluation({ painLevel: 7 }), previous(4)).painTrend).toBe('increased');
    expect(buildWoundEvolution(evaluation({ painLevel: 2 }), previous(4)).painTrend).toBe('decreased');
    expect(buildWoundEvolution(evaluation({ painLevel: 5 }), previous(4)).painTrend).toBe('stable');
  });

  it('exibe somente medidas com unidade de comprimento explícita em cm', () => {
    expect(formatRecordedDimensions('Largura: 4.5 cm | Comprimento: 2 cm | Profundidade: 6 mm'))
      .toBe('Largura 4,5 cm · Comprimento 2 cm');
    expect(formatRecordedDimensions('Largura: 20 px | Comprimento: 10')).toBe('Não informadas em cm');
  });

  it('informa a avaliação usada na comparação', () => {
    const evolution = buildWoundEvolution(current, [evaluation({ id: 'prev', date: '2026-12-01' })]);
    expect(evolution).toMatchObject({ hasPreviousAssessment: true, previousAssessmentId: 'prev', regionComparison: 'same' });
  });
});
