import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

import { describe, expect, it } from 'vitest';

import { parseWoundAnalysisResult, WOUND_ANALYSIS_CONTRACT_VERSION } from '../../lib/woundAnalysisContract';

// Tests run from apps/heal_plus/web; the contracts live at the repository root.
const root = resolve(process.cwd(), '..', '..', '..');
const example = JSON.parse(
  readFileSync(resolve(root, 'contracts/heal_plus/examples/wound-analysis-result.example.json'), 'utf-8'),
) as Record<string, any>;
const schema = JSON.parse(
  readFileSync(resolve(root, 'contracts/heal_plus/wound-analysis-result.schema.json'), 'utf-8'),
) as { properties: { contract_version: { const: string } } };

function mutated(change: (copy: Record<string, any>) => void) {
  const copy = structuredClone(example);
  change(copy);
  return copy;
}

describe('contrato wound_analysis no app web', () => {
  it('aceita o exemplo compartilhado com a API e o esquema JSON', () => {
    expect(parseWoundAnalysisResult(example)).not.toBeNull();
    expect(schema.properties.contract_version.const).toBe(WOUND_ANALYSIS_CONTRACT_VERSION);
    expect(example.contract_version).toBe(WOUND_ANALYSIS_CONTRACT_VERSION);
  });

  it('aceita uma imagem rejeitada com motivo e sem tecidos', () => {
    const rejected = mutated(copy => {
      copy.is_valid_wound = false;
      copy.rejection_reason = 'Input Inválido — imagem vazia ou malformada.';
      copy.tissues = [];
      copy.visuals = { detection: null, segmentation: null, combined: null, attention: null };
    });
    expect(parseWoundAnalysisResult(rejected)).not.toBeNull();
    expect(parseWoundAnalysisResult({ ...rejected, rejection_reason: '' })).toBeNull();
  });

  it.each([
    ['sem revisão profissional', (c: Record<string, any>) => (c.interpretation.requires_expert_review = false)],
    ['que não é apoio à decisão', (c: Record<string, any>) => (c.safety.decision_support_only = false)],
    ['contingência não marcada como degradada', (c: Record<string, any>) => (c.execution.degraded = false)],
    ['contingência sem motivo', (c: Record<string, any>) => (c.execution.fallback_reason_codes = [])],
    ['contingência sem revisão', (c: Record<string, any>) => (c.inference.needs_expert_review = false)],
    ['versão de contrato desconhecida', (c: Record<string, any>) => (c.contract_version = '2.0')],
    ['confiança fora de 0 a 1', (c: Record<string, any>) => (c.inference.confidence = 87)],
    ['área negativa', (c: Record<string, any>) => (c.inference.wound_area_cm2 = -2)],
    ['imagem de origem externa', (c: Record<string, any>) => (c.visuals.detection.data_url = 'https://example.test/a.png')],
  ])('recusa resultado %s', (_label, change) => {
    expect(parseWoundAnalysisResult(mutated(change))).toBeNull();
  });

  it('tolera campos novos e opcionais sem quebrar', () => {
    expect(parseWoundAnalysisResult(mutated(copy => (copy.campo_futuro = { qualquer: true })))).not.toBeNull();
  });

  it('recusa respostas que não são o recurso', () => {
    expect(parseWoundAnalysisResult(null)).toBeNull();
    expect(parseWoundAnalysisResult({ analysis_id: 'x' })).toBeNull();
    expect(parseWoundAnalysisResult('texto')).toBeNull();
  });
});
