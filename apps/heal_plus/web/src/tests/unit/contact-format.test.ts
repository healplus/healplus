import { describe, expect, it } from 'vitest';
import { formatPhone, patientChoices } from '../../lib/contactFormat';
import type { Patient } from '../../lib/types';

describe('Formulários clínicos', () => {
  it('formata telefones com DDD sem cortar números internacionais', () => {
    expect(formatPhone('1133334444')).toBe('(11) 3333-4444');
    expect(formatPhone('11987654321')).toBe('(11) 98765-4321');
    expect(formatPhone('+5511987654321')).toBe('+55 (11) 98765-4321');
    expect(formatPhone('+351 213 456 789')).toBe('+351 213 456 789');
    expect(formatPhone('')).toBe('');
  });

  it('preserva os identificadores e diferencia homônimos sem expor a data dos demais', () => {
    const choices = patientChoices(
      ['Teste', 'Teste', 'Outro'].map((name, i) => ({ name, birthDate: '1990-12-31', id: 'id-' + i }) as Patient)
    );
    expect(choices[0].label).toContain('31/12/1990');
    expect(choices[0].label).not.toEqual(choices[1].label);
    expect(choices[1].value).toEqual('id-1');
    expect(choices[2].label).toEqual('Outro');
  });
});
