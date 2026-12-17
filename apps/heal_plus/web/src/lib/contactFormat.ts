import { formatDate } from './date';
import type { Patient } from './types';

export function patientChoices(patients: Patient[]) {
  const names = new Set<string>();
  const duplicates = new Set<string>();
  for (const patient of patients) {
    if (names.has(patient.name)) duplicates.add(patient.name);
    names.add(patient.name);
  }
  return patients.map((patient) => ({
    value: patient.id,
    label: duplicates.has(patient.name)
      ? [patient.name, formatDate(patient.birthDate), patient.id.slice(-5)].join(' · ')
      : patient.name
  }));
}

// Preserve international numbers and extensions instead of truncating them.
export function formatPhone(raw: string) {
  const value = raw.trim();
  if (!/^(?:\+55\s*)?[\d()\s.-]*$/.test(value)) return value;
  const prefix = value.startsWith('+55') ? '+55 ' : '';
  const digits = value.slice(prefix ? 3 : 0).replace(/\D/g, '');
  if (digits.length > 11) return value;
  if (digits.length < 3) return prefix.trim() + (prefix && digits ? ' ' : '') + digits;
  const split = digits.length === 11 ? 7 : 6;
  return (
    prefix +
    '(' +
    digits.slice(0, 2) +
    ') ' +
    digits.slice(2, split) +
    (digits.length > split ? '-' + digits.slice(split) : '')
  );
}
