import { z } from 'zod';

/**
 * The `wound_analysis` resource of the clinical API, read at the boundary instead of trusted.
 * The JSON Schema in `contracts/clinical/wound-analysis-result.schema.json` is the reference; this
 * schema covers what the interface reads plus the safety invariants (decision support only, review
 * required, an honest fallback). Unknown fields pass through so additive changes do not break the app.
 */
export const WOUND_ANALYSIS_CONTRACT_VERSION = '2026-04-07';

const visualSchema = z
  .object({
    label: z.string(),
    description: z.string(),
    mime_type: z.enum(['image/jpeg', 'image/png']),
    data_url: z.string().regex(/^data:image\/(jpeg|png);base64,[A-Za-z0-9+/=]+$/),
  })
  .passthrough()
  .nullable();

const tissueSchema = z
  .object({
    name: z.string(),
    name_en: z.string(),
    percentage: z.number().min(0).max(100),
    color_hex: z.string().regex(/^#[0-9a-fA-F]{6}$/),
    description: z.string().optional(),
    clinical_action: z.string().optional(),
  })
  .passthrough();

const executionSchema = z
  .object({
    engine: z.string(),
    mode: z.enum(['model_assisted', 'deterministic_fallback']),
    degraded: z.boolean(),
    processing_time_ms: z.number().min(0),
    component_status: z.record(z.string(), z.object({ status: z.string(), reason_code: z.string() }).passthrough()),
    fallback_reason_codes: z.array(z.string()),
    warnings: z.array(z.string()),
  })
  .passthrough()
  .superRefine((execution, context) => {
    if (execution.mode === 'deterministic_fallback' && (!execution.degraded || execution.fallback_reason_codes.length === 0)) {
      context.addIssue({
        code: z.ZodIssueCode.custom,
        message: 'Um resultado de contingência deve ser marcado como degradado e explicar o motivo.',
      });
    }
  });

const inferenceSchema = z
  .object({
    etiology: z.string(),
    etiology_label: z.string().optional(),
    confidence: z.number().min(0).max(1),
    confidence_status: z.enum(['available', 'unavailable_no_learned_model']).optional(),
    tissue_percentages: z.record(z.string(), z.number().min(0).max(100)),
    wound_area_cm2: z.number().min(0),
    wound_area_status: z.enum(['measured', 'unavailable_no_scale']).optional(),
    fallback_used: z.boolean(),
    needs_expert_review: z.boolean(),
  })
  .passthrough()
  .superRefine((inference, context) => {
    if (inference.fallback_used && !inference.needs_expert_review) {
      context.addIssue({ code: z.ZodIssueCode.custom, message: 'Contingência exige revisão profissional.' });
    }
  });

export const woundAnalysisResultSchema = z
  .object({
    resource_type: z.literal('wound_analysis'),
    api_version: z.string(),
    contract_version: z.literal(WOUND_ANALYSIS_CONTRACT_VERSION),
    analysis_id: z.string().uuid(),
    status: z.literal('completed'),
    generated_at: z.string(),
    model_version: z.string().min(1),
    subject: z.object({ patient_id: z.string().nullable(), evaluation_id: z.string().nullable() }).passthrough(),
    execution: executionSchema,
    safety: z
      .object({
        intended_use: z.string(),
        decision_support_only: z.literal(true),
        clinician_review_required: z.literal(true),
        regulatory_status: z.string(),
        limitations: z.array(z.string()).min(1),
      })
      .passthrough(),
    is_valid_wound: z.boolean(),
    rejection_reason: z.string(),
    processing_time_ms: z.number().min(0),
    wound_area_px: z.number().int().min(0),
    tissues: z.array(tissueSchema),
    inference: inferenceSchema,
    interpretation: z
      .object({
        summary: z.string(),
        risk_level: z.enum(['baixo', 'moderado', 'alto', 'critico']),
        priority: z.string(),
        follow_up_days: z.number().int().min(0),
        requires_expert_review: z.literal(true),
        recommendations: z.array(z.string()),
      })
      .passthrough(),
    metadata: z.record(z.string(), z.unknown()),
    links: z.object({ self: z.string(), capabilities: z.string() }).passthrough(),
    visuals: z.object({ detection: visualSchema, segmentation: visualSchema, combined: visualSchema, attention: visualSchema }),
    primary_tissue: z.string().optional(),
    primary_justification: z.string().optional(),
    health_score: z.number().min(0).max(100).optional(),
    border_analysis: z.record(z.string(), z.unknown()).nullable().optional(),
  })
  .passthrough()
  .superRefine((result, context) => {
    if (result.is_valid_wound && result.rejection_reason !== '') {
      context.addIssue({ code: z.ZodIssueCode.custom, message: 'Resultado válido não deve trazer motivo de rejeição.' });
    }
    if (!result.is_valid_wound && result.rejection_reason === '') {
      context.addIssue({ code: z.ZodIssueCode.custom, message: 'Imagem rejeitada deve informar o motivo.' });
    }
  });

export type WoundAnalysisResult = z.infer<typeof woundAnalysisResultSchema>;

/** Returns the validated result, or null. Never logs or returns the payload: it can hold clinical images. */
export function parseWoundAnalysisResult(payload: unknown): WoundAnalysisResult | null {
  const parsed = woundAnalysisResultSchema.safeParse(payload);
  return parsed.success ? parsed.data : null;
}
