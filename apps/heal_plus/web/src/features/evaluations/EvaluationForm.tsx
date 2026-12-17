import { patientChoices } from '../../lib/contactFormat';
import { zodResolver } from '@hookform/resolvers/zod';
import { Camera, PenLine, ScanLine, Trash2, Upload } from 'lucide-react';
import { useEffect, useMemo, useState, useRef, type KeyboardEvent as ReactKeyboardEvent } from 'react';
import { useForm, type Resolver } from 'react-hook-form';

import { EvaluationStepper } from '../../components/evaluations/EvaluationStepper';
import { TimersStructuredSection, defaultTimersDraft, type TimersDraft } from '../../components/evaluations/TimersStructuredSection';
import { RoiEditor } from '../../components/roi/RoiEditor';
import { RoiImageOverlay } from '../../components/roi/RoiImageOverlay';
import { Badge } from '../../components/ui/Badge';
import { Button } from '../../components/ui/button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/input';
import { Textarea } from '../../components/ui/textarea';
import { Select } from '../../components/ui/Select';
import { FORM_OPTIONS } from '../../lib/constants';
import { todayISO } from '../../lib/date';
import { formatBytes } from '../../lib/format';
import type { ImageDraft, Patient, Roi } from '../../lib/types';
import { validateImageFile } from '../../lib/validators';
import { evaluationSchema, type EvaluationFormValues } from './evaluationSchema';

interface EvaluationFormProps {
  patients: Patient[];
  defaultPatientId?: string;
  onCancel?: () => void;
  onSubmit: (values: EvaluationFormValues, images: ImageDraft[]) => Promise<void>;
}

const steps = ['Paciente', 'Clínica', 'Imagem e ROI', 'Revisão'];

const defaultValues: Omit<EvaluationFormValues, 'painLevel'> = {
  patientId: '',
  patientName: '',
  date: todayISO(),
  woundLocation: '',
  woundEtiology: '',
  exudateAmount: '',
  exudateType: '',
  borderCharacteristics: '',
  periwoundSkin: '',
  infectionSigns: [],
  timers: {
    tissue: '',
    infection: '',
    moisture: '',
    edge: '',
    repair: '',
    social: ''
  },
  comorbidities: [],
  medications: [],
  notes: ''
};

export function EvaluationForm({ patients, defaultPatientId, onCancel, onSubmit }: EvaluationFormProps) {
  const [step, setStep] = useState(0);
  const [cancelOpen, setCancelOpen] = useState(false);
  const [images, setImages] = useState<ImageDraft[]>([]);
  const [imageError, setImageError] = useState('');
  const [submitError, setSubmitError] = useState('');
  const [reviewConfirmed, setReviewConfirmed] = useState(false);
  const [reviewError, setReviewError] = useState('');
  const [stepErrorAnnouncement, setStepErrorAnnouncement] = useState('');
  const [submitSucceeded, setSubmitSucceeded] = useState(false);
  const [editingImageId, setEditingImageId] = useState<string | null>(null);
  const [timersDraft, setTimersDraft] = useState<TimersDraft>(defaultTimersDraft);

  const cancelDialogRef = useRef<HTMLDialogElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const formRef = useRef<HTMLFormElement>(null);
  const stepHeadingRef = useRef<HTMLHeadingElement>(null);
  const previousStepRef = useRef(step);
  const reviewConfirmationRef = useRef<HTMLInputElement>(null);
  const submitErrorRef = useRef<HTMLDivElement>(null);
  const submitLockRef = useRef(false);
  const [isDrawing, setIsDrawing] = useState(false);

  useEffect(() => {
    const dialog = cancelDialogRef.current;
    if (!cancelOpen || !dialog) return;
    const opener = document.activeElement;
    if (dialog.showModal) dialog.showModal();
    else dialog.open = true;
    return () => {
      dialog.close?.();
      if (opener instanceof HTMLElement) opener.focus();
    };
  }, [cancelOpen]);

  const getCoordinates = (e: React.PointerEvent<HTMLCanvasElement>) => {
    const canvas = canvasRef.current;
    if (!canvas) return { x: 0, y: 0 };
    const rect = canvas.getBoundingClientRect();
    return {
      x: e.clientX - rect.left,
      y: e.clientY - rect.top
    };
  };

  const startDrawing = (e: React.PointerEvent<HTMLCanvasElement>) => {
    const coords = getCoordinates(e);
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.beginPath();
    ctx.moveTo(coords.x, coords.y);
    setIsDrawing(true);
  };

  const draw = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!isDrawing) return;
    const coords = getCoordinates(e);
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.lineTo(coords.x, coords.y);
    ctx.stroke();
  };

  const stopDrawing = () => {
    if (!isDrawing) return;
    setIsDrawing(false);
    const canvas = canvasRef.current;
    if (!canvas) return;
    const dataUrl = canvas.toDataURL('image/png');
    setValue('signature', dataUrl);
  };

  const clearSignature = () => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    setValue('signature', '');
  };
  const {
    register,
    handleSubmit,
    watch,
    trigger,
    setValue,
    formState: { errors, isSubmitting }
  } = useForm<EvaluationFormValues>({ resolver: zodResolver(evaluationSchema) as Resolver<EvaluationFormValues>, defaultValues });

  const selectedPatientId = watch('patientId');
  const woundLocation = watch('woundLocation');
  const woundEtiology = watch('woundEtiology');
  const painLevel = watch('painLevel');
  const exudateAmount = watch('exudateAmount');
  const exudateType = watch('exudateType');
  const borderCharacteristics = watch('borderCharacteristics');
  const periwoundSkin = watch('periwoundSkin');
  const infectionSigns = watch('infectionSigns');
  const editingImage = useMemo(() => images.find(image => image.id === editingImageId) || null, [editingImageId, images]);

  useEffect(() => {
    if (defaultPatientId) setValue('patientId', defaultPatientId);
  }, [defaultPatientId, setValue]);

  useEffect(() => {
    const patient = patients.find(item => item.id === selectedPatientId);
    setValue('patientName', patient?.name || '');
  }, [patients, selectedPatientId, setValue]);

  useEffect(() => {
    const nextPeriwound = timersDraft.periwoundConditions.join(', ') || timersDraft.periwoundMoisture || periwoundSkin;
    if (nextPeriwound && nextPeriwound !== periwoundSkin) {
      setValue('periwoundSkin', nextPeriwound, { shouldValidate: true });
    }
  }, [periwoundSkin, setValue, timersDraft.periwoundConditions, timersDraft.periwoundMoisture]);

  useEffect(() => {
    if (previousStepRef.current !== step) {
      previousStepRef.current = step;
      stepHeadingRef.current?.focus();
      setStepErrorAnnouncement('');
    }
  }, [step]);

  useEffect(() => {
    if (step === 3 && canvasRef.current) {
      const canvas = canvasRef.current;
      const ctx = canvas.getContext('2d');
      if (ctx) {
        ctx.strokeStyle = '#29ABE2';
        ctx.lineWidth = 3;
        ctx.lineCap = 'round';
        ctx.lineJoin = 'round';
      }
      const existingSignature = watch('signature');
      if (existingSignature && ctx) {
        const img = new Image();
        img.onload = () => {
          ctx.drawImage(img, 0, 0);
        };
        img.src = existingSignature;
      }
    }
  }, [step]);

  useEffect(() => {
    setValue(
      'timers.tissue',
      [
        woundLocation && `Localização: ${woundLocation}`,
        woundEtiology && `Etiologia: ${woundEtiology}`,
        timersDraft.width && `Largura: ${timersDraft.width} cm`,
        timersDraft.length && `Comprimento: ${timersDraft.length} cm`,
        timersDraft.depth && `Profundidade: ${timersDraft.depth} cm`,
        timersDraft.evolutionTime && `Tempo de evolução: ${timersDraft.evolutionTime}`,
        `Leito: Granulação ${timersDraft.granulation || 0}%, Epitelização ${timersDraft.epithelialization || 0}%, Esfacelo ${timersDraft.slough || 0}%, Necrose seca ${timersDraft.dryNecrosis || 0}%`
      ]
        .filter(Boolean)
        .join(' | ')
    );
    setValue(
      'timers.infection',
      [
        painLevel != null && `Dor: ${painLevel}/10`,
        infectionSigns.length ? `Sinais marcados: ${infectionSigns.join(', ')}` : 'Sem sinais marcados',
        timersDraft.painFactors && `Fatores da dor: ${timersDraft.painFactors}`,
        timersDraft.cultureDone && `Cultura: ${timersDraft.cultureResult || 'realizada'}`
      ]
        .filter(Boolean)
        .join(' | ')
    );
    setValue(
      'timers.moisture',
      [
        exudateAmount && `Quantidade: ${exudateAmount}`,
        exudateType && `Tipo: ${exudateType}`,
        timersDraft.exudateConsistency && `Consistência: ${timersDraft.exudateConsistency}`
      ]
        .filter(Boolean)
        .join(' | ')
    );
    setValue(
      'timers.edge',
      [
        borderCharacteristics && `Características: ${borderCharacteristics}`,
        timersDraft.edgeFixation && `Fixação: ${timersDraft.edgeFixation}`,
        timersDraft.healingSpeed && `Velocidade: ${timersDraft.healingSpeed}`,
        timersDraft.hasTunnel && `Túnel/cavidade: ${timersDraft.tunnelLocation || 'presente'}`,
        timersDraft.periwoundMoisture && `Umidade perilesional: ${timersDraft.periwoundMoisture}`,
        timersDraft.periwoundExtent && `Extensão perilesional: ${timersDraft.periwoundExtent}`,
        periwoundSkin && `Pele: ${periwoundSkin}`
      ]
        .filter(Boolean)
        .join(' | ')
    );
    setValue(
      'timers.repair',
      [
        timersDraft.treatmentPlan && `Plano: ${timersDraft.treatmentPlan}`,
        timersDraft.followUpDate && `Retorno: ${timersDraft.followUpDate}`,
        timersDraft.responsibleProfessional && `Profissional: ${timersDraft.responsibleProfessional}`,
        timersDraft.registry && `Registro: ${timersDraft.registry}`
      ]
        .filter(Boolean)
        .join(' | ')
    );
    setValue(
      'timers.social',
      [
        timersDraft.activityLevel && `Nível de atividade: ${timersDraft.activityLevel}`,
        timersDraft.adherence && `Compreensão/adesão: ${timersDraft.adherence}`,
        timersDraft.socialSupport && `Suporte social: ${timersDraft.socialSupport}`,
        timersDraft.physicalActivity && `Atividade física: ${timersDraft.activityDescription || 'sim'}`,
        timersDraft.alcoholUse && `Álcool: ${timersDraft.alcoholFrequency || 'sim'}`,
        timersDraft.smoker && 'Fumante',
        timersDraft.nutritionalStatus && `Nutrição: ${timersDraft.nutritionalStatus}`
      ]
        .filter(Boolean)
        .join(' | ')
    );
  }, [
    borderCharacteristics,
    exudateAmount,
    exudateType,
    infectionSigns,
    painLevel,
    periwoundSkin,
    setValue,
    timersDraft,
    woundEtiology,
    woundLocation
  ]);

  const addFiles = (fileList: FileList | null) => {
    setImageError('');
    if (!fileList) return;

    const drafts: ImageDraft[] = [];
    for (const file of Array.from(fileList)) {
      const error = validateImageFile(file);
      if (error) {
        setImageError(error);
        continue;
      }
      drafts.push({
        id: crypto.randomUUID(),
        file,
        previewURL: URL.createObjectURL(file),
        fileName: file.name,
        contentType: file.type,
        size: file.size,
        rois: []
      });
    }
    setImages(current => [...current, ...drafts]);
  };

  const nextStep = async () => {
    const fieldsByStep: Array<Array<keyof EvaluationFormValues>> = [
      ['patientId', 'date'],
      ['woundLocation', 'woundEtiology', 'painLevel', 'exudateAmount', 'exudateType', 'borderCharacteristics', 'periwoundSkin'],
      [],
      []
    ];
    const valid = await trigger(fieldsByStep[step], { shouldFocus: true });
    if (valid) {
      setStep(current => Math.min(current + 1, steps.length - 1));
      return;
    }
    setStepErrorAnnouncement('Revise os campos obrigatórios destacados antes de continuar.');
    requestAnimationFrame(() => {
      const firstInvalid = formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]');
      firstInvalid?.focus();
    });
  };

  const previousStep = () => {
    if (isSubmitting) return;
    setStep(current => Math.max(current - 1, 0));
  };

  const handleKeyboardNavigation = (event: ReactKeyboardEvent<HTMLFormElement>) => {
    if (!event.altKey || isSubmitting) return;
    if (event.key === 'ArrowLeft' && step > 0) {
      event.preventDefault();
      previousStep();
    }
    if (event.key === 'ArrowRight' && step < steps.length - 1) {
      event.preventDefault();
      void nextStep();
    }
  };

  const saveRois = (rois: Roi[]) => {
    if (!editingImageId) return;
    setImages(current => current.map(image => (image.id === editingImageId ? { ...image, rois } : image)));
    setEditingImageId(null);
  };

  const toggleArrayField = (field: 'infectionSigns' | 'comorbidities' | 'medications', value: string) => {
    const current = watch(field);
    const next = current.includes(value) ? current.filter(item => item !== value) : [...current, value];
    setValue(field, next, { shouldValidate: true });
  };

  const submitEvaluation = async (values: EvaluationFormValues) => {
    if (submitLockRef.current || submitSucceeded) return;
    if (!reviewConfirmed) {
      setReviewError('Confirme a revisão profissional antes de salvar a avaliação.');
      requestAnimationFrame(() => reviewConfirmationRef.current?.focus());
      return;
    }
    submitLockRef.current = true;
    setSubmitError('');
    try {
      await onSubmit(values, images);
      setSubmitSucceeded(true);
    } catch {
      setSubmitError('Não foi possível salvar a avaliação. Os dados continuam nesta tela; verifique a conexão e tente novamente.');
      requestAnimationFrame(() => submitErrorRef.current?.focus());
    } finally {
      submitLockRef.current = false;
    }
  };

  return (
    <form
      ref={formRef}
      className="space-y-6"
      onKeyDown={handleKeyboardNavigation}
      onSubmit={handleSubmit(submitEvaluation)}
    >
      <EvaluationStepper steps={steps} currentStep={step} />
      <h2
        className="sr-only"
        id={`evaluation-step-${step}`}
        ref={stepHeadingRef}
        tabIndex={-1}
      >
        Etapa {step + 1} de {steps.length}: {steps[step]}
      </h2>
      <p className="sr-only">Use Alt mais seta para a esquerda ou direita para navegar entre etapas disponíveis.</p>
      {stepErrorAnnouncement ? (
        <p aria-live="assertive" className="sr-only" role="alert">{stepErrorAnnouncement}</p>
      ) : null}

      {step === 0 ? (
        <Card className="grid gap-4 lg:grid-cols-2">
          <Select
            label="Paciente"
            options={patientChoices(patients)}
            placeholder="Selecione um paciente"
            value={selectedPatientId}
            onChange={event => setValue('patientId', event.target.value, { shouldValidate: true })}
            error={errors.patientId?.message}
          />
          <input type="hidden" {...register('patientId')} />
          <input type="hidden" {...register('patientName')} />
          <Input label="Data da avaliação" type="date" max={todayISO()} lang="pt-BR" error={errors.date?.message} {...register('date')} />
        </Card>
      ) : null}

      {step === 1 ? (
        <div className="space-y-6">
          <TimersStructuredSection
            register={register}
            watch={watch}
            setValue={setValue}
            errors={errors}
            draft={timersDraft}
            setDraft={setTimersDraft}
            infectionSigns={infectionSigns}
            toggleArrayField={toggleArrayField}
          />

          <Card className="grid gap-5 lg:grid-cols-2">
            <Checklist title="Comorbidades" options={FORM_OPTIONS.comorbidities} selected={watch('comorbidities')} onToggle={value => toggleArrayField('comorbidities', value)} />
            <Checklist title="Medicamentos" options={FORM_OPTIONS.medications} selected={watch('medications')} onToggle={value => toggleArrayField('medications', value)} />
          </Card>
        </div>
      ) : null}

      {step === 2 ? (
        <Card>
          <div
            className="rounded-card border border-dashed border-heal-line bg-heal-canvas p-6 text-center motion-safe:transition hover:border-heal-blue hover:bg-heal-softBlue dark:border-zinc-800 dark:bg-zinc-950 dark:hover:bg-blue-950/30"
            onDragOver={event => event.preventDefault()}
            onDrop={event => {
              event.preventDefault();
              addFiles(event.dataTransfer.files);
            }}
          >
            <Camera className="mx-auto h-9 w-9 text-heal-blue" />
            <p className="mt-3 text-sm font-black text-heal-ink dark:text-white">Arraste imagens da ferida ou envie pelo botão</p>
            <p className="mt-1 text-xs text-heal-muted dark:text-zinc-400">Somente imagens, limite configurável em VITE_MAX_IMAGE_UPLOAD_MB.</p>
            <label className="focus-within:ring-2 focus-within:ring-heal-blue mt-5 inline-flex cursor-pointer items-center justify-center gap-2 rounded-xl bg-heal-blue px-4 py-2 text-sm font-bold text-slate-950 hover:bg-heal-blueDark">
              <Upload className="h-4 w-4" />
              Enviar imagem
              <input type="file" accept="image/*" multiple className="sr-only" onChange={event => addFiles(event.target.files)} />
            </label>
          </div>

          {imageError ? <div role="alert" className="mt-4 rounded-xl border border-red-200 bg-red-50 px-3 py-2 text-sm font-bold text-red-700">{imageError}</div> : null}

          {images.length ? (
            <div className="mt-5 grid gap-4 md:grid-cols-2 xl:grid-cols-3">
              {images.map(image => (
                <div key={image.id} className="rounded-2xl border border-heal-line p-3 dark:border-zinc-800">
                  <div className="relative aspect-[4/3] overflow-hidden rounded-2xl bg-slate-950">
                    <img src={image.previewURL} alt={image.fileName} className="h-full w-full object-contain" />
                    <RoiImageOverlay rois={image.rois} />
                  </div>
                  <div className="mt-3 flex items-center justify-between gap-2">
                    <div className="min-w-0">
                      <p className="truncate text-sm font-black text-heal-ink dark:text-white">{image.fileName}</p>
                      <p className="text-xs text-heal-muted dark:text-zinc-400">{formatBytes(image.size)} - {image.rois.length} ROI(s)</p>
                    </div>
                    <div className="flex gap-2">
                      <Button type="button" variant="secondary" size="sm" icon={<ScanLine className="h-4 w-4" />} onClick={() => setEditingImageId(image.id)}>
                        ROI
                      </Button>
                      <Button type="button" variant="danger" size="sm" onClick={() => setImages(current => current.filter(item => item.id !== image.id))} aria-label="Remover imagem">
                        <Trash2 className="h-4 w-4" />
                      </Button>
                    </div>
                  </div>
                </div>
              ))}
            </div>
          ) : null}
        </Card>
      ) : null}

      {step === 3 ? (
        <Card>
          <p className="text-xs font-black uppercase tracking-[0.18em] text-heal-teal">Revisão</p>
          <h3 className="mt-1 text-xl font-black text-heal-ink dark:text-white">Pronto para salvar na nuvem</h3>
          <div className="mt-5 grid gap-3 md:grid-cols-3">
            <ReviewItem label="Paciente" value={watch('patientName') || 'Não selecionado'} />
            <ReviewItem label="Data" value={watch('date')} />
            <ReviewItem label="Dor" value={`${watch('painLevel')}/10`} />
            <ReviewItem label="Localização" value={watch('woundLocation') || 'Não informado'} />
            <ReviewItem label="Etiologia" value={watch('woundEtiology') || 'Não informado'} />
            <ReviewItem label="Imagens" value={`${images.length} arquivo(s)`} />
          </div>
          <div className="mt-5 rounded-2xl bg-heal-softBlue p-4 text-sm leading-6 text-heal-muted dark:bg-blue-950/30 dark:text-zinc-400">
            <PenLine className="mr-2 inline h-4 w-4 text-heal-blue" />
            As imagens serão enviadas ao Supabase Storage e as ROIs normalizadas ficarão salvas na avaliação.
          </div>

          <Textarea
            className="mt-5"
            label="Plano de cuidado (opcional)"
            maxLength={2000}
            helperText="Registre a conduta definida pelo profissional. Você pode completá-la depois, pelo prontuário."
            {...register('carePlan')}
          />
          <div className="mt-5 rounded-2xl border border-heal-line p-4 dark:border-zinc-800">
            <label className="flex items-start gap-3" htmlFor="professional-review-confirmation">
              <input
                aria-describedby={reviewError ? 'professional-review-error' : 'professional-review-help'}
                aria-invalid={Boolean(reviewError)}
                aria-required="true"
                checked={reviewConfirmed}
                className="mt-1 h-4 w-4 accent-heal-blue"
                id="professional-review-confirmation"
                onChange={event => {
                  setReviewConfirmed(event.target.checked);
                  if (event.target.checked) setReviewError('');
                }}
                ref={reviewConfirmationRef}
                type="checkbox"
              />
              <span className="text-sm font-bold text-heal-ink dark:text-white">
                Confirmo que revisei os dados, imagens e qualquer conteúdo assistido por IA antes do salvamento.
              </span>
            </label>
            <p className="mt-2 text-xs leading-relaxed text-heal-muted dark:text-zinc-400" id="professional-review-help">
              A IA oferece apoio à decisão e não substitui a avaliação profissional. Você pode voltar e corrigir qualquer etapa.
            </p>
            {reviewError ? (
              <p className="mt-2 text-xs font-bold text-heal-danger" id="professional-review-error" role="alert">
                {reviewError}
              </p>
            ) : null}
          </div>
          
          <div className="mt-6 border-t border-heal-line/60 dark:border-zinc-800/60 pt-6">
            <label className="text-xs font-black uppercase tracking-[0.18em] text-heal-muted dark:text-zinc-500">
              Assinatura do Profissional (opcional)
            </label>
            <p className="text-xs text-heal-muted dark:text-zinc-400 mt-1 mb-3">
              Desenhe sua assinatura no quadro abaixo. Ela será incluída no relatório gerado.
            </p>
            <div className="relative border border-heal-line dark:border-zinc-800 rounded-xl bg-slate-50 dark:bg-zinc-950 overflow-hidden w-full max-w-md h-40">
              <canvas
                aria-label="Área opcional para assinatura do profissional"
                ref={canvasRef}
                width={400}
                height={160}
                className="absolute inset-0 w-full h-full cursor-crosshair touch-none"
                onPointerDown={startDrawing}
                onPointerMove={draw}
                onPointerUp={stopDrawing}
                onPointerLeave={stopDrawing}
              />
            </div>
            <button
              type="button"
              onClick={clearSignature}
              className="mt-2 text-xs font-bold text-heal-muted hover:text-red-500 motion-safe:transition-colors"
            >
              Limpar Assinatura
            </button>
          </div>
        </Card>
      ) : null}

      <div className="flex flex-col-reverse gap-3 sm:flex-row sm:justify-between">
        <div className="flex flex-wrap gap-2">
          <Button type="button" variant="secondary" onClick={previousStep} disabled={step === 0 || isSubmitting}>
            Voltar
          </Button>
          {onCancel ? (
            <Button type="button" variant="secondary" onClick={() => setCancelOpen(true)} disabled={isSubmitting}>
              Cancelar avaliação
            </Button>
          ) : null}
        </div>
        {step < steps.length - 1 ? (
          <Button type="button" onClick={() => void nextStep()}>
            Continuar
          </Button>
        ) : (
          <Button type="submit" isLoading={isSubmitting} disabled={submitSucceeded}>
            {submitSucceeded ? 'Avaliação salva' : 'Salvar avaliação'}
          </Button>
        )}
      </div>

      {submitError ? (
        <div ref={submitErrorRef} role="alert" tabIndex={-1} className="rounded-xl border border-red-200 bg-red-50 px-3 py-2 text-sm font-bold text-red-700">
          {submitError}
        </div>
      ) : null}

      {onCancel && cancelOpen ? (
        <dialog
          ref={cancelDialogRef}
          aria-labelledby="cancel-evaluation-heading"
          className="m-auto w-[calc(100%-2rem)] max-w-md rounded-xl border border-heal-line bg-white p-5 text-heal-ink backdrop:bg-slate-950/45 dark:border-zinc-800 dark:bg-zinc-900 dark:text-white"
          onCancel={event => {
            event.preventDefault();
            setCancelOpen(false);
          }}
        >
          <h2 id="cancel-evaluation-heading" className="mb-2 text-lg font-bold">Sair da avaliação?</h2>
          <p className="text-sm">Os dados desta avaliação ainda estão no formulário.</p>
          <div className="mt-4 flex flex-wrap justify-end gap-2">
            <Button type="button" variant="secondary" onClick={() => setCancelOpen(false)}>Continuar preenchendo</Button>
            <Button type="button" variant="danger" onClick={onCancel}>Descartar avaliação</Button>
          </div>
        </dialog>
      ) : null}

      {editingImage ? (
        <RoiEditor open={!!editingImage} imageUrl={editingImage.previewURL} initialRois={editingImage.rois} onClose={() => setEditingImageId(null)} onSave={saveRois} />
      ) : null}
    </form>
  );
}

function Checklist({ title, options, selected, onToggle }: { title: string; options: readonly string[]; selected: string[]; onToggle: (value: string) => void }) {
  return (
    <div>
      <p className="mb-3 text-sm font-black text-heal-ink dark:text-white">{title}</p>
      <div className="flex flex-wrap gap-2">
        {options.map(option => (
          <button
            aria-pressed={selected.includes(option)}
            key={option}
            type="button"
            className={`rounded-full px-3 py-1.5 text-xs font-bold ring-1 motion-safe:transition ${
              selected.includes(option)
                ? 'bg-heal-blue text-slate-950 ring-heal-blue'
                : 'bg-slate-50 text-slate-600 ring-heal-line hover:bg-heal-softBlue dark:bg-zinc-950 dark:text-zinc-300 dark:ring-zinc-800'
            }`}
            onClick={() => onToggle(option)}
          >
            {option}
          </button>
        ))}
      </div>
      {selected.length ? (
        <div className="mt-3 flex flex-wrap gap-1">
          {selected.map(item => <Badge key={item} tone="blue">{item}</Badge>)}
        </div>
      ) : null}
    </div>
  );
}

function ReviewItem({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-2xl border border-heal-line bg-heal-canvas p-4 dark:border-zinc-800 dark:bg-zinc-950">
      <p className="text-xs font-bold uppercase tracking-wide text-heal-muted">{label}</p>
      <p className="mt-1 text-sm font-black text-heal-ink dark:text-white">{value}</p>
    </div>
  );
}
