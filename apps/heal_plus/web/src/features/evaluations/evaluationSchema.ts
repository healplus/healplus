import { z } from 'zod';

import { isCalendarDate, isNotFuture } from '../../lib/clinicalValidation';

const listOfText = (label: string) =>
  z.array(z.string().trim().min(1).max(120, `${label}: item muito longo.`)).max(30, `${label}: muitos itens.`).default([]);

export const evaluationSchema = z.object({
  patientId: z.string().min(1, 'Selecione um paciente.'),
  patientName: z.string().min(1, 'Paciente inválido.'),
  date: z
    .string()
    .min(1, 'Informe a data da avaliação.')
    .refine(isCalendarDate, 'Use uma data válida (aaaa-mm-dd).')
    .refine(value => !isCalendarDate(value) || isNotFuture(value), 'A data da avaliação não pode ser futura.'),
  woundLocation: z.string().min(2, 'Informe a localização da ferida.'),
  woundEtiology: z.string().min(2, 'Informe a etiologia.'),
  // An empty field must not become 0 ("no pain"): it is refused so the professional states a value.
  painLevel: z.preprocess(
    value => (value === '' || value === null || value === undefined ? undefined : value),
    z.coerce
      .number({ required_error: 'Informe a dor de 0 a 10.', invalid_type_error: 'Informe a dor de 0 a 10.' })
      .int('A dor deve ser um número inteiro de 0 a 10.')
      .min(0, 'A dor deve estar entre 0 e 10.')
      .max(10, 'A dor deve estar entre 0 e 10.')
  ),
  exudateAmount: z.string().min(1, 'Informe a quantidade de exsudato.'),
  exudateType: z.string().min(1, 'Informe o tipo de exsudato.'),
  borderCharacteristics: z.string().min(1, 'Informe as bordas.'),
  periwoundSkin: z.string().min(1, 'Informe a pele perilesional.'),
  infectionSigns: listOfText('Sinais de infecção'),
  timers: z.object({
    tissue: z.string().max(600).default(''),
    infection: z.string().max(600).default(''),
    moisture: z.string().max(600).default(''),
    edge: z.string().max(600).default(''),
    repair: z.string().max(600).default(''),
    social: z.string().max(600).default('')
  }),
  comorbidities: listOfText('Comorbidades'),
  medications: listOfText('Medicamentos'),
  notes: z.string().max(2000).optional().default(''),
  carePlan: z.string().trim().max(2000).optional(),
  signature: z.string().optional()
});

export type EvaluationFormValues = z.infer<typeof evaluationSchema>;
