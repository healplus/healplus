import { ClipboardPlus } from 'lucide-react';
import { EmptyState } from '../../components/ui/EmptyState';
import { useEffect, useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';

import { useAuth } from '../../app/providers/AuthProvider';
import { LoadingState } from '../../components/ui/LoadingState';
import { PageHeader } from '../../components/ui/PageHeader';
import type { Patient } from '../../lib/types';
import { subscribePatients } from '../patients/patientService';
import { EvaluationForm } from './EvaluationForm';
import { createEvaluation } from './evaluationService';
import type { EvaluationFormValues } from './evaluationSchema';
import type { ImageDraft } from '../../lib/types';

export function EvaluationPage() {
  const { user } = useAuth();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const [patients, setPatients] = useState<Patient[]>([]);
  const [failed, setFailed] = useState(false);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    if (!user) return undefined;
    return subscribePatients(user.uid, next => {
      setFailed(false);
      setPatients(next.filter(patient => !patient.archived));
      setLoading(false);
    }, () => { setFailed(true); setLoading(false); });
  }, [user]);

  const handleSubmit = async (values: EvaluationFormValues, images: ImageDraft[]) => {
    if (!user) return;
    const result = await createEvaluation(user.uid, values, images, { requireAllImages: true });
    navigate(`/patients/${values.patientId}`, {
      state: result.imageUploadError
        ? {
            evaluationNotice: {
              type: 'warning',
              message: result.imageUploadError
            }
          }
        : {
            evaluationNotice: {
              type: 'success',
              evaluationId: result.id,
              message: 'Avaliação salva com sucesso.'
            }
          }
    });
  };

  if (loading) return <LoadingState label="Carregando pacientes..." />;

  return (
    <div className="workspace-page evaluation-page">
      {/* Coluna Central */}
      <div className="page-content">
        <PageHeader
          showBack
          title="Nova avaliação"
          description="Registre as condições da ferida e acompanhe a evolução."
        />
        
        <div>
          {failed ? <EmptyState title="Não foi possível carregar os pacientes" description="Atualize a página para tentar novamente."/> : patients.length ? (
            <EvaluationForm
              key={user?.uid}
              patients={patients}
              defaultPatientId={searchParams.get('patientId') || undefined}
              onCancel={() => navigate('/patients')}
              onSubmit={handleSubmit}
            />
          ) : (
            <EmptyState icon={<ClipboardPlus size={28}/>} title="Comece pelo paciente" description="A avaliação precisa de um paciente ativo. Cadastre um paciente ou reative um cadastro arquivado." action={<Link to="/patients" className="workspace-link">Ir para pacientes</Link>}/>
          )}
        </div>
      </div>
    </div>
  );
}
