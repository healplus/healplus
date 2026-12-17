import { patientChoices } from '../../lib/contactFormat';
import { Link } from 'react-router';
import { formatDate } from '../../lib/date';
import { ReportNavigation } from './ReportNavigation';
import { useReportData } from './useReportData';
import { Search, SplitSquareHorizontal } from 'lucide-react';
import { useMemo, useState } from 'react';

import { useAuth } from '../../app/providers/AuthProvider';
import { ComparisonView } from '../../components/reports/ComparisonView';
import { EmptyState } from '../../components/ui/EmptyState';
import { Input } from '../../components/ui/input';
import { LoadingState } from '../../components/ui/LoadingState';
import { PageHeader } from '../../components/ui/PageHeader';
import { Select } from '../../components/ui/Select';

export function CompareReportsPage() {
  const { user } = useAuth();
  const { patients, evaluationsByPatient, loading, failed, retry } = useReportData(user?.uid);
  const [patientId, setPatientId] = useState('');
  const [evalAId, setEvalAId] = useState('');
  const [evalBId, setEvalBId] = useState('');
  const [query, setQuery] = useState('');

  const patientOptions = useMemo(
    () => patients.filter((patient) => (evaluationsByPatient[patient.id] || []).length >= 2),
    [evaluationsByPatient, patients]
  );
  const filteredPatients = useMemo(() => {
    const normalized = query.trim().toLowerCase();
    return patientOptions.filter((patient) => !normalized || patient.name.toLowerCase().includes(normalized));
  }, [patientOptions, query]);
  const selectedPatient = patientOptions.find((patient) => patient.id === patientId) || null;
  const evaluations = useMemo(
    () =>
      patientId ? [...(evaluationsByPatient[patientId] || [])].sort((a, b) => a.date.localeCompare(b.date)) : [],
    [evaluationsByPatient, patientId]
  );
  const evalA = evaluations.find((evaluation) => evaluation.id === evalAId) || null;
  const evalB = evaluations.find((evaluation) => evaluation.id === evalBId) || null;

  const selectPatient = (nextPatientId: string) => {
    setPatientId(nextPatientId);
    const nextEvaluations = [...(evaluationsByPatient[nextPatientId] || [])].sort((a, b) =>
      a.date.localeCompare(b.date)
    );
    setEvalAId(nextEvaluations[0]?.id || '');
    setEvalBId(nextEvaluations[nextEvaluations.length - 1]?.id || '');
  };

  if (loading) return <LoadingState label="Carregando comparativo..." />;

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
            icon={<SplitSquareHorizontal size={28} />}
            title="Ainda não há avaliações para comparar"
            description="Registre duas avaliações do mesmo paciente para acompanhar a evolução da ferida."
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
            <div className="surface grid gap-4 sm:grid-cols-2">
              <Input
                aria-label="Buscar paciente"
                label="Buscar paciente"
                placeholder="Digite o nome"
                value={query}
                onChange={(event) => {
                  setQuery(event.target.value);
                  selectPatient('');
                }}
                icon={<Search className="h-4 w-4" />}
              />
              <Select
                label="Paciente"
                placeholder="Selecione"
                options={
                  filteredPatients.length > 0
                    ? patientChoices(filteredPatients)
                    : [{ value: '', label: 'Nenhum paciente encontrado' }]
                }
                value={patientId}
                disabled={filteredPatients.length === 0}
                onChange={(event) => selectPatient(event.target.value)}
              />
              <Select
                label="Antes"
                placeholder="Avaliação inicial"
                options={
                  evaluations.length > 0
                    ? evaluations.map((evaluation) => ({
                        value: evaluation.id,
                        label: `${formatDate(evaluation.date)} · ${evaluation.woundLocation}`
                      }))
                    : [{ value: '', label: 'Nenhuma avaliação' }]
                }
                value={evalAId}
                disabled={evaluations.length === 0}
                onChange={(event) => setEvalAId(event.target.value)}
              />
              <Select
                label="Agora"
                placeholder="Avaliação recente"
                options={
                  evaluations.length > 0
                    ? evaluations.map((evaluation) => ({
                        value: evaluation.id,
                        label: `${formatDate(evaluation.date)} · ${evaluation.woundLocation}`
                      }))
                    : [{ value: '', label: 'Nenhuma avaliação' }]
                }
                value={evalBId}
                disabled={evaluations.length === 0}
                onChange={(event) => setEvalBId(event.target.value)}
              />
            </div>

            {/* Comparison view */}
            <div className="space-y-4">
              {selectedPatient && evalA && evalB && evalA.id !== evalB.id ? (
                <ComparisonView
                  patient={selectedPatient}
                  evaluationA={evalA}
                  evaluationB={evalB}
                  allEvaluations={evaluations}
                />
              ) : (
                <EmptyState
                  title={selectedPatient ? 'Escolha duas avaliações diferentes' : 'Selecione um paciente'}
                  description="Compare as datas e confirme se os registros correspondem à mesma lesão."
                />
              )}
            </div>
          </>
        )}
      </div>
    </div>
  );
}
