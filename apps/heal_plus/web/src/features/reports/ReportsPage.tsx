import { patientChoices } from '../../lib/contactFormat';
import { Link } from 'react-router';
import { formatDate } from '../../lib/date';
import { ReportNavigation } from './ReportNavigation';
import { useReportData } from './useReportData';
import { generateLatex } from './clinicalLatex';
import { Printer, FileText } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';

import { useAuth } from '../../app/providers/AuthProvider';
import { getAccessToken } from '../../lib/getAccessToken';
import { ReportPreview } from '../../components/reports/ReportPreview';
import { Button } from '../../components/ui/button';
import { EmptyState } from '../../components/ui/EmptyState';
import { LoadingState } from '../../components/ui/LoadingState';
import { PageHeader } from '../../components/ui/PageHeader';
import { Select } from '../../components/ui/Select';
import { ModelSelector } from '../../components/ui/ModelSelector';
import { AiAnalysisDialogs } from '../ai-analysis/AiAnalysisDialogs';
import { buildEvaluationAnalysisPrompt } from '../ai-analysis/analysisPrompts';
import { useClinicalAiAnalysis, type AnalysisSource } from '../ai-analysis/useClinicalAiAnalysis';

async function imageUrlToDataUrl(url: string): Promise<string> {
  if (url.startsWith('data:image/png;base64,') || url.startsWith('data:image/jpeg;base64,')) {
    return url;
  }
  const parsed = new URL(url, location.origin);
  if (parsed.origin !== location.origin && parsed.origin !== new URL(import.meta.env.VITE_SUPABASE_URL).origin)
    throw Error();
  const response = await fetch(url, {
    redirect: 'error',
    credentials: 'omit',
    referrerPolicy: 'no-referrer'
  });
  if (!response.ok) {
    throw new Error('Não foi possível carregar a imagem clínica para o relatório.');
  }
  const imageBlob = await response.blob();
  if (!['image/png', 'image/jpeg'].includes(imageBlob.type) || imageBlob.size > 6_000_000) {
    throw new Error('A imagem clínica não possui formato ou tamanho permitido para o relatório.');
  }
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error('Falha ao preparar a imagem clínica para o relatório.'));
    reader.onload = () => resolve(String(reader.result || ''));
    reader.readAsDataURL(imageBlob);
  });
}

export function ReportsPage() {
  const { user, profile } = useAuth();
  const { patients, evaluationsByPatient, loading, failed, retry } = useReportData(user?.uid);
  const [patientId, setPatientId] = useState('');
  const [evaluationId, setEvaluationId] = useState('');

  // Lifted AI analysis states
  const ai = useClinicalAiAnalysis(user?.id);
  const resetAnalysis = ai.reset;
  const analysis = ai.result;
  const [includeAi, setIncludeAi] = useState(false);
  const [feedback, setFeedback] = useState('');
  const [generatingPdf, setGeneratingPdf] = useState(false);

  const selectedPatient = patients.find((patient) => patient.id === patientId) || null;
  const evaluations = patientId ? evaluationsByPatient[patientId] || [] : [];
  const selectedEvaluation =
    evaluations.find((evaluation) => evaluation.id === evaluationId) || evaluations[0] || null;
  const patientOptions = useMemo(
    () => patients.filter((patient) => (evaluationsByPatient[patient.id] || []).length > 0),
    [evaluationsByPatient, patients]
  );

  useEffect(() => {
    if (!patientOptions.length) {
      if (patientId) setPatientId('');
      if (evaluationId) setEvaluationId('');
      return;
    }

    if (!patientOptions.some((patient) => patient.id === patientId)) {
      setPatientId(patientOptions[0].id);
      setEvaluationId('');
    }
  }, [evaluationId, patientId, patientOptions]);

  useEffect(() => {
    if (selectedEvaluation && selectedEvaluation.id !== evaluationId) setEvaluationId(selectedEvaluation.id);
  }, [evaluationId, selectedEvaluation]);

  // Reset analysis when evaluation changes
  useEffect(() => {
    resetAnalysis();
    setFeedback('');
    setIncludeAi(false);
  }, [evaluationId, resetAnalysis]);

  const handleGenerateAnalysis = () => {
    if (!selectedEvaluation) return;
    ai.generate({
      prompt: buildEvaluationAnalysisPrompt(selectedEvaluation)
    });
  };

  const handleExportLatex = () => {
    if (!selectedPatient || !selectedEvaluation) return;
    const latexContent = generateLatex(selectedPatient, selectedEvaluation, profile, includeAi, analysis);
    const blob = new Blob([latexContent], { type: 'application/x-latex;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    const filename = 'relatorio-heal.tex';
    link.download = filename;
    link.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 30000);
    setFeedback('Fonte LaTeX exportada sem imagens e assinatura gráfica.');
  };

  const handlePrintPdf = async () => {
    if (!selectedPatient || !selectedEvaluation) return;
    setGeneratingPdf(true);
    setFeedback('Preparando relatório…');
    let omitted = false;
    try {
      const token = await getAccessToken();
      let evaluationForPdf = selectedEvaluation;
      const primaryImage = selectedEvaluation.images?.[0];
      if (primaryImage) {
        try {
          const embeddedImage = await imageUrlToDataUrl(primaryImage.downloadURL);
          evaluationForPdf = {
            ...selectedEvaluation,
            images: [{ ...primaryImage, downloadURL: embeddedImage }]
          };
        } catch {
          omitted = true;
          evaluationForPdf = { ...selectedEvaluation, images: [] };
        }
      }
      const latexContent = generateLatex(selectedPatient, evaluationForPdf, profile, includeAi, analysis, true);
      if (latexContent.length > 1_500_000) {
        setFeedback('Relatório muito grande. Reduza o tamanho da imagem e tente novamente.');
        return;
      }
      const headers = { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token };
      const response = await fetch('/api/clinical/generate-pdf', {
        method: 'POST',
        headers,
        body: JSON.stringify({ latex_code: latexContent })
      });

      if (!response.ok || !response.headers.get('content-type')?.startsWith('application/pdf')) {
        const messages: Record<number, string> = {
          401: 'Sessão expirada. Entre novamente.',
          403: 'Esta conta não tem permissão para gerar PDF. Solicite acesso clínico ao administrador do ambiente.',
          413: 'Relatório muito grande. Reduza o tamanho da imagem e tente novamente.',
          429: 'Limite de exportações atingido. Aguarde antes de tentar novamente.'
        };
        setFeedback(
          messages[response.status] ?? 'Não foi possível gerar o PDF. Verifique a avaliação e tente novamente.'
        );
        return;
      }
      const blob = await response.blob();
      if ((await blob.slice(0, 5).text()) !== '%PDF-') throw Error();
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      const filename = 'relatorio-heal.pdf';
      link.download = filename;
      link.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 30000);
      setFeedback(
        omitted
          ? 'PDF gerado sem a foto. Verifique a imagem antes de utilizar o relatório.'
          : 'PDF gerado. Confira o arquivo em Downloads.'
      );
    } catch {
      setFeedback('Verifique a sessão e a conexão com a API e tente novamente.');
    } finally {
      setGeneratingPdf(false);
    }
  };

  if (loading) return <LoadingState label="Carregando relatórios..." />;

  return (
    <div className="workspace-page reports-page">
      {/* Coluna Central */}
      <div className="page-content">
        <PageHeader title="Relatórios" description="Consulte uma avaliação ou compare dois registros." />
        <ReportNavigation />
        {failed ? (
          <EmptyState
            title="Não foi possível carregar as avaliações"
            action={
              <button className="workspace-link" onClick={retry}>
                Tentar novamente
              </button>
            }
          />
        ) : !patientOptions.length ? (
          <EmptyState
            icon={<FileText size={28} />}
            title="Nenhum relatório disponível"
            description="Após salvar uma avaliação, você poderá revisar o relatório e exportar o documento."
            action={
              <Link
                className="workspace-link"
                to={patients.some((p) => !p.archived) ? '/evaluations/new' : '/patients'}
              >
                {patients.some((p) => !p.archived) ? 'Nova avaliação' : 'Ir para pacientes'}
              </Link>
            }
          />
        ) : (
          <>
            {/* Flat selectors */}
            <div className="surface report-controls no-print">
              <div className="grid gap-4 sm:grid-cols-2">
                <Select
                  label="Paciente"
                  options={
                    patientOptions.length > 0
                      ? patientChoices(patientOptions)
                      : [{ value: '', label: 'Nenhum paciente com avaliação' }]
                  }
                  value={patientId}
                  disabled={generatingPdf || patientOptions.length === 0}
                  onChange={(event) => {
                    setPatientId(event.target.value);
                    setEvaluationId('');
                  }}
                />
                <Select
                  label="Avaliação"
                  options={
                    evaluations.length > 0
                      ? evaluations.map((evaluation) => ({
                          value: evaluation.id,
                          label: `${formatDate(evaluation.date)} · ${evaluation.woundLocation}`
                        }))
                      : [{ value: '', label: 'Nenhuma avaliação disponível' }]
                  }
                  value={selectedEvaluation?.id || ''}
                  disabled={generatingPdf || evaluations.length === 0}
                  onChange={(event) => setEvaluationId(event.target.value)}
                />
              </div>
              <details>
                <summary>Opções de análise com IA</summary>
                <div className="flex flex-col gap-1 mb-3">
                  <span className="text-[11px] font-bold text-heal-muted dark:text-zinc-500 uppercase tracking-wider mb-1">
                    Origem da análise de IA
                  </span>
                  <ModelSelector
                    value={ai.source}
                    onChange={(value) => ai.setSource(value as AnalysisSource)}
                    align="left"
                    className="w-full"
                  />
                  {ai.source === 'byok' ? (
                    <button
                      type="button"
                      onClick={ai.openProviderDialog}
                      className="self-start text-xs font-bold text-heal-blue underline-offset-2 hover:underline"
                    >
                      {ai.providerConfig ? 'Conta de IA' : 'Conectar conta de IA'}
                    </button>
                  ) : null}
                </div>
                <label className="flex items-center gap-2 text-xs font-bold text-heal-muted dark:text-zinc-400 select-none cursor-pointer bg-heal-canvas dark:bg-zinc-900/60 px-3 py-2 rounded-xl border border-heal-line dark:border-zinc-800">
                  <input
                    type="checkbox"
                    disabled={generatingPdf}
                    checked={includeAi}
                    onChange={(e) => setIncludeAi(e.target.checked)}
                    className="rounded border-heal-line text-heal-blue focus:ring-heal-blue/30 h-4 w-4 bg-transparent cursor-pointer"
                  />
                  <span>Exibir seção de análise e incluir o texto gerado no relatório</span>
                </label>
              </details>
              <div className="report-actions no-print">
                <Button
                  variant="outline"
                  icon={<FileText className="h-4 w-4" />}
                  onClick={handleExportLatex}
                  disabled={!selectedEvaluation || generatingPdf}
                >
                  Exportar .tex
                </Button>

                <Button
                  variant="primary"
                  icon={<Printer className="h-4 w-4" />}
                  onClick={handlePrintPdf}
                  disabled={!selectedEvaluation || generatingPdf}
                >
                  {generatingPdf ? 'Gerando PDF…' : 'Baixar PDF'}
                </Button>
              </div>
              <p role="status" className="empty:hidden text-sm no-print">
                {feedback}
              </p>
            </div>

            {/* Report Preview */}
            <div className="space-y-4">
              {selectedPatient && selectedEvaluation ? (
                <ReportPreview
                  patient={selectedPatient}
                  evaluation={selectedEvaluation}
                  profile={profile}
                  analysis={analysis}
                  loadingAnalysis={ai.loading}
                  analysisError={ai.error}
                  onGenerateAnalysis={handleGenerateAnalysis}
                  includeAi={includeAi}
                />
              ) : (
                <EmptyState
                  title="Selecione uma avaliação"
                  description="Escolha um paciente com pelo menos uma avaliação salva."
                />
              )}
            </div>
          </>
        )}
      </div>
      <AiAnalysisDialogs analysis={ai} />
    </div>
  );
}
