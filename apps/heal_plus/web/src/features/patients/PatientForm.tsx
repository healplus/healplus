import { EARLIEST_BIRTH_DATE } from '../../lib/clinicalValidation';
import { todayISO } from '../../lib/date';
import { formatPhone } from '../../lib/contactFormat';
import { zodResolver } from '@hookform/resolvers/zod';
import { useEffect } from 'react';
import { useForm } from 'react-hook-form';

import { Button } from '../../components/ui/button';
import { Input } from '../../components/ui/input';
import { Textarea } from '../../components/ui/textarea';
import type { Patient } from '../../lib/types';
import { patientSchema, type PatientFormValues } from './patientSchema';
import type { z } from 'zod';

interface PatientFormProps {
  patient?: Patient | null;
  onSubmit: (values: PatientFormValues) => Promise<void>;
  onCancel?: () => void;
}

const defaultValues: PatientFormValues = {
  name: '',
  phone: '',
  email: '',
  birthDate: '',
  notes: '',
  archived: false
};

export function PatientForm({ patient, onSubmit, onCancel }: PatientFormProps) {
  const {
    register,
    reset,
    handleSubmit,
    formState: { errors, isSubmitting }
  } = useForm<z.input<typeof patientSchema>, unknown, PatientFormValues>({
    resolver: zodResolver(patientSchema),
    defaultValues
  });

  useEffect(() => {
    reset(
      patient
        ? {
            name: patient.name,
            phone: formatPhone(patient.phone),
            email: patient.email,
            birthDate: patient.birthDate,
            notes: patient.notes,
            archived: patient.archived
          }
        : defaultValues
    );
  }, [patient, reset]);

  return (
    <form className="grid gap-4" onSubmit={handleSubmit(onSubmit)}>
      <Input
        label="Nome completo"
        autoComplete="off"
        placeholder="Nome do paciente"
        required
        maxLength={120}
        error={errors.name?.message}
        {...register('name')}
      />
      <div className="grid gap-4 sm:grid-cols-2">
        <Input
          label="Data de nascimento"
          lang="pt-BR"
          type="date"
          required
          min={EARLIEST_BIRTH_DATE}
          max={todayISO()}
          helperText="Dia, mês e ano"
          error={errors.birthDate?.message}
          {...register('birthDate')}
        />
        <Input
          label="Telefone"
          type="tel"
          autoComplete="off"
          inputMode="tel"
          placeholder="(11) 91234-5678"
          required
          maxLength={30}
          error={errors.phone?.message}
          {...register('phone')}
        />
      </div>
      <Input
        label="E-mail (opcional)"
        type="email"
        inputMode="email"
        autoCapitalize="none"
        autoComplete="off"
        placeholder="nome@exemplo.com"
        error={errors.email?.message}
        {...register('email')}
      />
      <Textarea
        label="Observações (opcional)"
        maxLength={1200}
        rows={3}
        error={errors.notes?.message}
        {...register('notes')}
      />
      {patient && (
        <label className="flex items-center gap-2 text-sm font-semibold">
          <input type="checkbox" className="h-5 w-5" {...register('archived')} />
          Paciente arquivado
        </label>
      )}
      <div className="flex justify-end gap-2">
        {onCancel ? (
          <Button type="button" variant="secondary" onClick={onCancel}>
            Cancelar
          </Button>
        ) : null}
        <Button type="submit" isLoading={isSubmitting}>
          Salvar paciente
        </Button>
      </div>
    </form>
  );
}
