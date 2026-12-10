import { describe, expect, it } from 'vitest';

import exampleSource from '../../../../../../contracts/clinical/examples/clinical-case.example.json?raw';

import {
  canonicalEvaluationSchema,
  canonicalPatientSchema,
  fromCanonicalEvaluation,
  toCanonicalCase,
  toCanonicalEvaluation,
  toCanonicalPatient,
} from '../../lib/clinicalCaseContract';
import type { Evaluation, Patient } from '../../lib/types';

const example = JSON.parse(exampleSource);

const patient: Patient = {
  id: '20000000-0000-4000-8000-000000000001',
  name: 'Paciente Sintético',
  phone: '11999990000',
  email: 'sintetico@example.test',
  birthDate: '1954-08-14',
  notes: 'Observação interna que não deve sair.',
  archived: false,
};

const evaluation: Evaluation = {
  id: '30000000-0000-4000-8000-000000000001',
  patientId: patient.id,
  patientName: patient.name,
  date: '2026-04-19',
  woundLocation: 'Maléolo medial esquerdo',
  woundEtiology: 'Úlcera Venosa',
  painLevel: 5,
  exudateAmount: 'Moderado',
  exudateType: 'Seroso',
  borderCharacteristics: 'Regulares',
  periwoundSkin: 'Íntegra',
  infectionSigns: ['Eritema'],
  timers: { tissue: 'Granulação predominante', infection: '', moisture: '', edge: '', repair: '', social: '' },
  comorbidities: ['Hipertensão'],
  medications: ['Medicamento sintético'],
  notes: 'Úlcera crônica com exsudato moderado.',
  images: [
    {
      id: 'img-1',
      storagePath: 'owner/eval/foto-maria-silva.webp',
      downloadURL: 'https://storage.example.test/signed?token=segredo',
      fileName: 'foto-maria-silva.webp',
      contentType: 'image/webp',
      size: 1234,
      rois: [],
      uploadedAt: '2026-04-19T14:31:00.000Z',
    },
  ],
};

describe('contrato clínico canônico no app web', () => {
  it('o exemplo compartilhado respeita as regras do adaptador', () => {
    expect(example.contract_version).toBe('1.0');
    expect(canonicalPatientSchema.safeParse({ id: example.patient.id, name: example.patient.name, birth_date: example.patient.birth_date }).success).toBe(true);
    const { id, evaluation_date, wound_type, wound_location, clinical_description, pain_score } = example.evaluation;
    expect(canonicalEvaluationSchema.safeParse({ id, evaluation_date, wound_type, wound_location, clinical_description, pain_score }).success).toBe(true);
  });

  it('converte avaliação e paciente sem inventar nem vazar dados', () => {
    const canonical = toCanonicalCase(patient, evaluation);

    expect(canonical.contract_version).toBe('1.0');
    expect(canonical.patient).toEqual({ id: patient.id, name: 'Paciente Sintético', birth_date: '1954-08-14' });
    expect(canonical.evaluation).toMatchObject({
      evaluation_date: '2026-04-19',
      wound_type: 'venous_ulcer',
      wound_location: 'Maléolo medial esquerdo',
      pain_score: 5,
      images: [{ content_type: 'image/webp' }],
    });
    expect(canonicalEvaluationSchema.safeParse(canonical.evaluation).success).toBe(true);
    expect(canonicalPatientSchema.safeParse(canonical.patient).success).toBe(true);

    const serialized = JSON.stringify(canonical);
    for (const secret of ['11999990000', 'sintetico@example.test', 'Observação interna', 'segredo', 'maria-silva', 'owner/eval', 'Hipertensão', 'Medicamento sintético']) {
      expect(serialized).not.toContain(secret);
    }
  });

  it('exporta contato somente quando pedido', () => {
    expect(toCanonicalPatient(patient, { includeContact: true })).toMatchObject({ phone: '11999990000', email: 'sintetico@example.test' });
  });

  it('mantém o texto da etiologia quando não há código canônico', () => {
    const burn = toCanonicalEvaluation({ ...evaluation, woundEtiology: 'Queimadura' });
    expect(burn.wound_type).toBeUndefined();
    expect(burn.wound_type_text).toBe('Queimadura');
    expect(toCanonicalEvaluation({ ...evaluation, woundEtiology: ' úlcera arterial ' }).wound_type).toBe('arterial_ulcer');
  });

  it('omite o que está ausente em vez de preencher com padrão', () => {
    const sparse = toCanonicalEvaluation({
      ...evaluation,
      woundEtiology: '',
      woundLocation: '  ',
      notes: '',
      exudateAmount: '',
      exudateType: '',
      borderCharacteristics: '',
      periwoundSkin: '',
      infectionSigns: [],
      timers: { tissue: '', infection: '', moisture: '', edge: '', repair: '', social: '' },
      images: [],
    });
    expect(Object.keys(sparse).sort()).toEqual(['evaluation_date', 'id', 'pain_score']);
    expect(toCanonicalPatient({ ...patient, birthDate: '' }).birth_date).toBeUndefined();
    expect(toCanonicalPatient({ ...patient, birthDate: '31/02/2020' }).birth_date).toBeUndefined();
  });

  it('não envia dor fora de 0 a 10 nem decimal', () => {
    expect(toCanonicalEvaluation({ ...evaluation, painLevel: 11 }).pain_score).toBeUndefined();
    expect(toCanonicalEvaluation({ ...evaluation, painLevel: 4.5 }).pain_score).toBeUndefined();
    expect(toCanonicalEvaluation({ ...evaluation, painLevel: Number.NaN }).pain_score).toBeUndefined();
  });

  it('recusa juntar avaliação de outro paciente', () => {
    expect(() => toCanonicalCase({ ...patient, id: 'outro' }, evaluation)).toThrow('outro paciente');
  });

  it('ida e volta preserva os campos que o contrato carrega', () => {
    const { evaluation: canonical } = toCanonicalCase(patient, evaluation);
    const back = fromCanonicalEvaluation(canonical, patient.id);
    expect(back).toMatchObject({
      id: evaluation.id,
      patientId: evaluation.patientId,
      date: evaluation.date,
      woundLocation: evaluation.woundLocation,
      woundEtiology: evaluation.woundEtiology,
      painLevel: evaluation.painLevel,
      exudateAmount: evaluation.exudateAmount,
      exudateType: evaluation.exudateType,
      borderCharacteristics: evaluation.borderCharacteristics,
      periwoundSkin: evaluation.periwoundSkin,
      infectionSigns: evaluation.infectionSigns,
      notes: evaluation.notes,
    });
  });
});
