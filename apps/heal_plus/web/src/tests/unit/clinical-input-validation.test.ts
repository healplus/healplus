import { describe, expect, it } from 'vitest';

import { detectImageKind, isCalendarDate, isNotFuture, validateImageSignature } from '../../lib/clinicalValidation';
import { evaluationSchema } from '../../features/evaluations/evaluationSchema';
import { patientSchema } from '../../features/patients/patientSchema';
import { validateImageFile } from '../../lib/validators';

const validEvaluation = {
  patientId: 'p1',
  patientName: 'Paciente Sintético',
  date: '2026-04-19',
  woundLocation: 'Calcanhar',
  woundEtiology: 'Úlcera Venosa',
  painLevel: 3,
  exudateAmount: 'Moderado',
  exudateType: 'Seroso',
  borderCharacteristics: 'Regulares',
  periwoundSkin: 'Íntegra',
  timers: {},
};

const validPatient = { name: 'Paciente Sintético', phone: '11999990000', email: '', birthDate: '1980-05-12', notes: '', archived: false };

function file(bytes: number[], name: string, type: string) {
  return new File([new Uint8Array(bytes)], name, { type });
}

const JPEG = [0xff, 0xd8, 0xff, 0xe0, 0, 0x10, 0x4a, 0x46, 0x49, 0x46, 0, 1];
const PNG = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13];
const WEBP = [0x52, 0x49, 0x46, 0x46, 1, 2, 3, 4, 0x57, 0x45, 0x42, 0x50];

describe('datas clínicas', () => {
  it.each([
    ['2026-04-19', true],
    ['2024-02-29', true],
    ['2026-02-31', false],
    ['2026-13-01', false],
    ['19/04/2026', false],
    ['2026-4-9', false],
    ['abc', false],
    ['', false],
  ])('isCalendarDate(%s) = %s', (value, expected) => {
    expect(isCalendarDate(value)).toBe(expected);
  });

  it('compara com o dia local, não com UTC', () => {
    const lateEvening = new Date(2026, 3, 19, 23, 30);
    expect(isNotFuture('2026-04-19', lateEvening)).toBe(true);
    expect(isNotFuture('2026-04-20', lateEvening)).toBe(false);
  });
});

describe('avaliação: matriz de campos vazios, inválidos e limites', () => {
  it('aceita um registro mínimo válido', () => {
    expect(evaluationSchema.safeParse(validEvaluation).success).toBe(true);
  });

  it.each([
    ['sem paciente', { patientId: '' }],
    ['sem data', { date: '' }],
    ['data inexistente', { date: '2026-02-31' }],
    ['data em texto livre', { date: 'ontem' }],
    ['data futura', { date: '2999-01-01' }],
    ['sem localização', { woundLocation: '' }],
    ['localização de um caractere', { woundLocation: 'A' }],
    ['sem etiologia', { woundEtiology: '' }],
    ['sem exsudato', { exudateAmount: '' }],
    ['sem bordas', { borderCharacteristics: '' }],
    ['sem pele perilesional', { periwoundSkin: '' }],
    ['dor vazia não vira 0', { painLevel: '' }],
    ['dor ausente', { painLevel: undefined }],
    ['dor nula', { painLevel: null }],
    ['dor em texto', { painLevel: 'forte' }],
    ['dor negativa', { painLevel: -1 }],
    ['dor acima de 10', { painLevel: 11 }],
    ['dor decimal', { painLevel: 5.5 }],
    ['notas acima do limite', { notes: 'x'.repeat(2001) }],
    ['nota de timers acima do limite', { timers: { tissue: 'x'.repeat(601) } }],
    ['lista de comorbidades enorme', { comorbidities: Array.from({ length: 31 }, (_, i) => `c${i}`) }],
    ['item de medicamento enorme', { medications: ['x'.repeat(121)] }],
    ['item de lista vazio', { infectionSigns: ['  '] }],
  ])('recusa %s', (_label, change) => {
    const result = evaluationSchema.safeParse({ ...validEvaluation, ...change });
    expect(result.success).toBe(false);
  });

  it('aceita dor 0 informada explicitamente e dor "7" vinda de campo de texto', () => {
    expect(evaluationSchema.safeParse({ ...validEvaluation, painLevel: 0 }).success).toBe(true);
    const parsed = evaluationSchema.safeParse({ ...validEvaluation, painLevel: '7' });
    expect(parsed.success && parsed.data.painLevel).toBe(7);
  });

  it('a mensagem de erro orienta a correção sem repetir o valor digitado', () => {
    const result = evaluationSchema.safeParse({ ...validEvaluation, painLevel: 11, notes: 'dado sensível' });
    expect(result.success).toBe(false);
    const messages = JSON.stringify(!result.success ? result.error.issues.map(issue => issue.message) : []);
    expect(messages).toContain('0 e 10');
    expect(messages).not.toContain('dado sensível');
  });
});

describe('paciente: matriz de campos', () => {
  it('aceita um cadastro mínimo', () => {
    expect(patientSchema.safeParse(validPatient).success).toBe(true);
  });

  it.each([
    ['nome curto', { name: 'A' }],
    ['nome longo', { name: 'x'.repeat(121) }],
    ['telefone curto', { phone: '123' }],
    ['e-mail inválido', { email: 'sem-arroba' }],
    ['nascimento vazio', { birthDate: '' }],
    ['nascimento inexistente', { birthDate: '2020-02-31' }],
    ['nascimento em formato brasileiro', { birthDate: '12/05/1980' }],
    ['nascimento futuro', { birthDate: '2999-01-01' }],
    ['nascimento implausível', { birthDate: '1850-01-01' }],
    ['observações longas', { notes: 'x'.repeat(1201) }],
  ])('recusa %s', (_label, change) => {
    expect(patientSchema.safeParse({ ...validPatient, ...change }).success).toBe(false);
  });
});

describe('arquivos de imagem: inválidos, vazios, corrompidos e excessivos', () => {
  it('reconhece o formato pelos primeiros bytes', () => {
    expect(detectImageKind(new Uint8Array(JPEG))).toBe('image/jpeg');
    expect(detectImageKind(new Uint8Array(PNG))).toBe('image/png');
    expect(detectImageKind(new Uint8Array(WEBP))).toBe('image/webp');
    expect(detectImageKind(new Uint8Array([0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0, 0, 0, 0, 0, 0]))).toBeNull();
    expect(detectImageKind(new Uint8Array([]))).toBeNull();
  });

  it('recusa arquivo vazio, de tipo não aceito e grande demais', () => {
    expect(validateImageFile(file([], 'a.jpg', 'image/jpeg'))).toContain('vazio');
    expect(validateImageFile(file(JPEG, 'a.gif', 'image/gif'))).toContain('Formato inválido');
    expect(validateImageFile(file(JPEG, 'a.pdf', 'application/pdf'))).toContain('Formato inválido');
    const huge = new File([new Uint8Array(11 * 1024 * 1024)], 'grande.jpg', { type: 'image/jpeg' });
    expect(validateImageFile(huge)).toContain('maior que');
    expect(validateImageFile(file(JPEG, 'ok.jpg', 'image/jpeg'))).toBeNull();
  });

  it('recusa arquivo renomeado ou corrompido antes de analisar', async () => {
    expect(await validateImageSignature(file(JPEG, 'ok.jpg', 'image/jpeg'))).toBeNull();
    expect(await validateImageSignature(file(PNG, 'ok.png', 'image/png'))).toBeNull();
    expect(await validateImageSignature(file(WEBP, 'ok.webp', 'image/webp'))).toBeNull();
    expect(await validateImageSignature(file(PNG, 'falso.jpg', 'image/jpeg'))).toContain('não corresponde');
    expect(await validateImageSignature(file([0x25, 0x50, 0x44, 0x46, 0, 0, 0, 0, 0, 0, 0, 0], 'doc.jpg', 'image/jpeg'))).toContain('não parece');
    expect(await validateImageSignature(file([0, 0, 0, 0], 'lixo.png', 'image/png'))).toContain('não parece');
  });
});
