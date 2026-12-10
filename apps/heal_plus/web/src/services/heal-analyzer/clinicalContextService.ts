import { supabase } from '../../lib/supabase';
import { persistableImages } from '../../lib/clinicalImages';
import { ensureClinicalRois, ROI_VERSION } from './roiProcessingService';
import { getPatient } from '../../features/patients/patientService';
import { listEvaluations } from '../../features/evaluations/evaluationService';
import type { ClinicalAnalysisResult, Evaluation, Patient, Roi } from '../../lib/types';

export interface ClinicalAnalysisContext {
  patient: Patient | null;
  assessment: Evaluation | null;
  history: Evaluation[];
  mode: 'assessment_context' | 'standalone';
}

export async function loadClinicalAnalysisContext(options: {
  uid: string;
  patientId?: string;
  assessmentId?: string;
}): Promise<ClinicalAnalysisContext> {
  const patientId = options.patientId?.trim();
  if (!patientId) {
    return { patient: null, assessment: null, history: [], mode: 'standalone' };
  }

  const [patient, history] = await Promise.all([
    getPatient(options.uid, patientId),
    listEvaluations(options.uid, patientId)
  ]);
  const assessment = options.assessmentId ? history.find(item => item.id === options.assessmentId) || null : null;

  return {
    patient,
    assessment,
    history,
    mode: assessment ? 'assessment_context' : 'standalone'
  };
}

export async function saveAssessmentImageRois(options: {
  uid: string;
  assessment: Evaluation;
  imageId: string;
  rois: Roi[];
  updatedBy: string;
}) {
  const normalizedRois = ensureClinicalRois(options.rois).map(roi => ({
    ...roi,
    patientId: options.assessment.patientId,
    assessmentId: options.assessment.id,
    imageId: options.imageId,
    verifiedByProfessional: Boolean(roi.verifiedByProfessional),
    consentForResearch: Boolean(roi.consentForResearch),
    anonymizedExportReady: Boolean(roi.anonymizedExportReady)
  }));
  
  const images = options.assessment.images.map(image =>
    image.id === options.imageId
      ? {
          ...image,
          rois: normalizedRois,
          roiVersion: ROI_VERSION,
          updatedAt: new Date().toISOString(),
          updatedBy: options.updatedBy
        }
      : image
  );

  let update = supabase
    .from('evaluations')
    .update({
      images: persistableImages(images),
      correction_reason: 'Correção da região de interesse no analisador',
      updated_at: new Date().toISOString()
    })
    .eq('id', options.assessment.id)
    .eq('patient_id', options.assessment.patientId)
    .eq('user_id', options.uid);

  if (options.assessment.updatedAt) update = update.eq('updated_at', options.assessment.updatedAt);
  const { data, error } = await update.select('updated_at').maybeSingle();
  if (error || !data) throw new Error('Não foi possível corrigir a ROI. Reabra a avaliação e tente novamente.');
  return data.updated_at as string;
}

function cleanUndefined(obj: any): any {
  if (Array.isArray(obj)) {
    return obj.map(cleanUndefined);
  }
  if (obj !== null && typeof obj === 'object') {
    const cleaned: any = {};
    for (const key of Object.keys(obj)) {
      const val = obj[key];
      if (val !== undefined) {
        cleaned[key] = cleanUndefined(val);
      }
    }
    return cleaned;
  }
  return obj;
}

export async function saveClinicalAnalysisResult(options: {
  uid: string;
  result: ClinicalAnalysisResult;
  reviewed: true;
}) {
  if (!options.result.assessmentId || !options.result.patientId || !options.result.imageId) {
    throw new Error('Vincule uma imagem da avalia\u00e7\u00e3o para salvar.');
  }
  const { maskUrl: _maskUrl, overlayUrl: _overlayUrl, ...persistableSegmentation } = options.result.segmentation;
  const persistableResult: ClinicalAnalysisResult = {
    ...options.result,
    segmentation: persistableSegmentation
  };

  const { error } = await supabase
    .from('analysis_results')
    .insert({
      id: options.result.id,
      patient_id: options.result.patientId || null,
      assessment_id: options.result.assessmentId || null,
      user_id: options.uid,
      result_data: cleanUndefined(persistableResult),
      review_confirmed: options.reviewed
    });

  if (error && error.code !== '23505') throw new Error('N\u00e3o foi poss\u00edvel salvar o resultado revisado. Tente novamente.');

  return options.result.id;
}
