import { z } from 'zod';

import { isCalendarDate } from './clinicalValidation';
import type { Evaluation, Patient } from './types';

/**
 * Adapter between what the web app stores (Supabase `patients` / `evaluations`) and the canonical
 * clinical case (`contracts/heal_plus/clinical-case.schema.json`, mapping in docs/data/clinical-contract.md).
 *
 * Rules: absent data stays absent (nothing is defaulted), contact data and storage URLs are not
 * exported, and the etiology keeps its free text when it has no canonical code.
 */
export const CLINICAL_CASE_CONTRACT_VERSION = '1.0';

const WOUND_TYPE_BY_LABEL: Record<string, CanonicalWoundType> = {
  'lesao por pressao': 'pressure_injury',
  'ulcera venosa': 'venous_ulcer',
  'ulcera arterial': 'arterial_ulcer',
  'pe diabetico': 'diabetic_foot',
  'ferida cirurgica': 'surgical_wound',
};

export type CanonicalWoundType =
  | 'venous_ulcer'
  | 'arterial_ulcer'
  | 'diabetic_foot'
  | 'pressure_injury'
  | 'surgical_wound'
  | 'unspecified_wound';

const LABEL_BY_WOUND_TYPE: Partial<Record<CanonicalWoundType, string>> = {
  pressure_injury: 'Lesão por Pressão',
  venous_ulcer: 'Úlcera Venosa',
  arterial_ulcer: 'Úlcera Arterial',
  diabetic_foot: 'Pé Diabético',
  surgical_wound: 'Ferida Cirúrgica',
};

function normalizeLabel(value: string) {
  return value
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .trim();
}

export const canonicalPatientSchema = z
  .object({
    id: z.string().min(1).max(80),
    name: z.string().min(1).max(200),
    birth_date: z.string().refine(isCalendarDate).optional(),
    phone: z.string().max(32).optional(),
    email: z.string().email().max(254).optional(),
  })
  .strict();

const evaluationDate = z.string().regex(/^\d{4}-\d{2}-\d{2}(T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2}))?$/);

export const canonicalEvaluationSchema = z
  .object({
    id: z.string().min(1).max(80),
    evaluation_date: evaluationDate,
    wound_type: z.enum(['venous_ulcer', 'arterial_ulcer', 'diabetic_foot', 'pressure_injury', 'surgical_wound', 'unspecified_wound']).optional(),
    wound_type_text: z.string().max(120).optional(),
    wound_location: z.string().min(1).max(200).optional(),
    clinical_description: z.string().max(2000).optional(),
    pain_score: z.number().int().min(0).max(10).optional(),
    exudate_amount: z.string().optional(),
    exudate_type: z.string().optional(),
    border_characteristics: z.string().optional(),
    periwound_skin: z.string().optional(),
    infection_signs: z.array(z.string()).optional(),
    timers: z.record(z.string(), z.string().max(600)).optional(),
    images: z.array(z.object({ content_type: z.enum(['image/jpeg', 'image/png', 'image/webp']) })).max(20).optional(),
    // Fields owned by other sources (professional, scores, measurements) are not produced by the web adapter.
    case_id: z.string().max(80).optional(),
  })
  .strict();

export type CanonicalPatient = z.infer<typeof canonicalPatientSchema>;
export type CanonicalEvaluation = z.infer<typeof canonicalEvaluationSchema>;

export interface CanonicalCase {
  contract_version: typeof CLINICAL_CASE_CONTRACT_VERSION;
  patient: CanonicalPatient;
  evaluation: CanonicalEvaluation;
}

function present(value: string | undefined | null) {
  const text = value?.trim();
  return text ? text : undefined;
}

export function toCanonicalPatient(patient: Patient, options: { includeContact?: boolean } = {}): CanonicalPatient {
  const out: CanonicalPatient = { id: patient.id, name: patient.name.trim() };
  if (isCalendarDate(patient.birthDate)) out.birth_date = patient.birthDate;
  if (options.includeContact) {
    const phone = present(patient.phone);
    const email = present(patient.email);
    if (phone) out.phone = phone;
    if (email) out.email = email;
  }
  return out;
}

export function toCanonicalEvaluation(evaluation: Evaluation): CanonicalEvaluation {
  const out: CanonicalEvaluation = { id: evaluation.id, evaluation_date: evaluation.date };

  const etiology = present(evaluation.woundEtiology);
  if (etiology) {
    const code = WOUND_TYPE_BY_LABEL[normalizeLabel(etiology)];
    if (code) out.wound_type = code;
    else out.wound_type_text = etiology.slice(0, 120);
  }
  const location = present(evaluation.woundLocation);
  if (location) out.wound_location = location.slice(0, 200);
  const description = present(evaluation.notes);
  if (description) out.clinical_description = description.slice(0, 2000);
  if (Number.isInteger(evaluation.painLevel) && evaluation.painLevel >= 0 && evaluation.painLevel <= 10) {
    out.pain_score = evaluation.painLevel;
  }
  const exudateAmount = present(evaluation.exudateAmount);
  if (exudateAmount) out.exudate_amount = exudateAmount;
  const exudateType = present(evaluation.exudateType);
  if (exudateType) out.exudate_type = exudateType;
  const borders = present(evaluation.borderCharacteristics);
  if (borders) out.border_characteristics = borders;
  const periwound = present(evaluation.periwoundSkin);
  if (periwound) out.periwound_skin = periwound;
  if (evaluation.infectionSigns.length) out.infection_signs = [...evaluation.infectionSigns];
  const timers = Object.fromEntries(Object.entries(evaluation.timers).filter(([, value]) => present(value)));
  if (Object.keys(timers).length) out.timers = timers;
  // Only the format of each image: storage paths and signed URLs stay out, file names often identify the patient.
  const images = evaluation.images
    .map(image => image.contentType)
    .filter((type): type is 'image/jpeg' | 'image/png' | 'image/webp' => ['image/jpeg', 'image/png', 'image/webp'].includes(type))
    .map(content_type => ({ content_type }));
  if (images.length) out.images = images;
  return out;
}

/** A patient and one of their evaluations. Refuses to join records of different patients. */
export function toCanonicalCase(patient: Patient, evaluation: Evaluation, options: { includeContact?: boolean } = {}): CanonicalCase {
  if (evaluation.patientId !== patient.id) {
    throw new Error('A avaliação pertence a outro paciente.');
  }
  return {
    contract_version: CLINICAL_CASE_CONTRACT_VERSION,
    patient: toCanonicalPatient(patient, options),
    evaluation: toCanonicalEvaluation(evaluation),
  };
}

/** The part of an evaluation the canonical contract carries, read back into the web model. */
export function fromCanonicalEvaluation(canonical: CanonicalEvaluation, patientId: string): Partial<Evaluation> {
  const etiology = canonical.wound_type_text ?? (canonical.wound_type ? LABEL_BY_WOUND_TYPE[canonical.wound_type] : undefined);
  return {
    id: canonical.id,
    patientId,
    date: canonical.evaluation_date.slice(0, 10),
    ...(etiology ? { woundEtiology: etiology } : {}),
    ...(canonical.wound_location ? { woundLocation: canonical.wound_location } : {}),
    ...(canonical.clinical_description ? { notes: canonical.clinical_description } : {}),
    ...(canonical.pain_score !== undefined ? { painLevel: canonical.pain_score } : {}),
    ...(canonical.exudate_amount ? { exudateAmount: canonical.exudate_amount } : {}),
    ...(canonical.exudate_type ? { exudateType: canonical.exudate_type } : {}),
    ...(canonical.border_characteristics ? { borderCharacteristics: canonical.border_characteristics } : {}),
    ...(canonical.periwound_skin ? { periwoundSkin: canonical.periwound_skin } : {}),
    ...(canonical.infection_signs ? { infectionSigns: canonical.infection_signs } : {}),
  };
}
