import { Plus, Search, Users } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';

import { useAuth } from '../../app/providers/AuthProvider';
import { PatientCard } from '../../components/patients/PatientCard';
import { Button } from '../../components/ui/button';

import { EmptyState } from '../../components/ui/EmptyState';
import { Input } from '../../components/ui/input';
import { LoadingState } from '../../components/ui/LoadingState';
import { Modal } from '../../components/ui/Modal';
import { PageHeader } from '../../components/ui/PageHeader';
import type { Patient } from '../../lib/types';
import { PatientForm } from './PatientForm';
import { createPatient, setPatientArchived, subscribePatients, updatePatient } from './patientService';
import type { PatientFormValues } from './patientSchema';

type StatusFilter = 'active' | 'archived' | 'all';

export function PatientsPage() {
  const { user } = useAuth();
  const [patients, setPatients] = useState<Patient[]>([]);
  const [loading, setLoading] = useState(true);
  const [query, setQuery] = useState('');
  const [status, setStatus] = useState<StatusFilter>('active');
  const [editing, setEditing] = useState<Patient | null>(null);
  const [failure, setFailure] = useState('');
  const [modalOpen, setModalOpen] = useState(false);

  const PATIENTS_PAGE_SIZE = 6;
  const [visibleCount, setVisibleCount] = useState(PATIENTS_PAGE_SIZE);

  useEffect(() => {
    if (!user) return undefined;
    return subscribePatients(
      user.uid,
      next => {
        setFailure('');
        setPatients(next);
        setLoading(false);
      },
      () => { setFailure('Não foi possível carregar os pacientes. Atualize a página para tentar novamente.'); setLoading(false); }
    );
  }, [user]);

  useEffect(() => {
    setVisibleCount(PATIENTS_PAGE_SIZE);
  }, [query, status]);

  const filtered = useMemo(() => {
    const normalized = query.trim().toLowerCase();
    return patients.filter(patient => {
      const matchesStatus =
        status === 'all' || (status === 'active' && !patient.archived) || (status === 'archived' && patient.archived);
      const matchesQuery = !normalized || patient.name.toLowerCase().includes(normalized);
      return matchesStatus && matchesQuery;
    });
  }, [patients, query, status]);

  const handleSubmit = async (values: PatientFormValues) => {
    if (!user) return;
    try {
      if (editing) await updatePatient(user.uid, editing.id, values);
      else await createPatient(user.uid, values);
      setModalOpen(false);
      setEditing(null);
    } catch {
      setFailure('Não foi possível salvar. Confira os dados e tente novamente.');
    }
  };

  const openCreate = () => {
    setEditing(null);
    setModalOpen(true);
  };

  if (loading) return <LoadingState label="Carregando pacientes…" />;

  return (
    <div className="workspace-page patients-page">
      {/* Coluna Central */}
      <div className="page-content">
        <PageHeader
          title="Pacientes"
          description={`${filtered.length} ${filtered.length === 1 ? 'paciente cadastrado' : 'pacientes cadastrados'}`}
          action={
            <Button type="button" size="lg" icon={<Plus className="h-4 w-4" />} onClick={openCreate}>
              Novo paciente
            </Button>
          }
        />

        {/* Flat search and filter container */}
        <div className="patient-tools">
          <Input
            aria-label="Buscar paciente"
            type="search" placeholder="Buscar por nome"
            value={query}
            onChange={event => setQuery(event.target.value)}
            icon={<Search className="h-4 w-4" />}
          />
          <div className="segments">
            {[
              ['active', 'Ativos'],
              ['archived', 'Arquivados'],
              ['all', 'Todos']
            ].map(([value, label]) => {
              const active = status === value;
              return (
                <button
                  key={value} aria-pressed={active}
                  type="button"
                  className={`relative flex-1 py-3 text-xs font-bold transition-colors text-center cursor-pointer ${
                    active ? 'text-heal-ink dark:text-white' : 'text-heal-muted hover:text-heal-ink dark:hover:text-white'
                  }`}
                  onClick={() => setStatus(value as StatusFilter)}
                >
                  {label}
                  {active && <div className="absolute bottom-0 left-1/4 right-1/4 h-0.5 rounded-full bg-heal-blue" />}
                </button>
              );
            })}
          </div>
        </div>

        {/* Content list */}
        <div className="space-y-4">
          {failure && !modalOpen ? <p role="alert">{failure}</p> : filtered.length ? (
            <div className="space-y-4">
              <div className="grid gap-4 sm:grid-cols-2">
                {filtered.slice(0, visibleCount).map(patient => (
                  <PatientCard
                    key={patient.id}
                    patient={patient}
                    onEdit={item => {
                      setEditing(item);
                      setModalOpen(true);
                    }}
                    onArchive={item => user && void setPatientArchived(user.uid, item.id, !item.archived)}
                  />
                ))}
              </div>

              {visibleCount < filtered.length && (
                <div className="flex justify-center py-6 border-b border-heal-line/40 dark:border-zinc-800/40">
                  <button
                    type="button"
                    onClick={() => setVisibleCount(prev => prev + PATIENTS_PAGE_SIZE)}
                    className="px-5 py-2.5 bg-[#f4f4f5] dark:bg-[#16181c] hover:bg-[#eff3f4] dark:hover:bg-[#2f3336] border border-[#eff3f4] dark:border-[#2f3336] text-[#0f1419] dark:text-[#e7e9ea] rounded-full text-xs font-bold transition-all cursor-pointer hover:border-heal-blue/30 dark:hover:border-heal-blue/30 active:scale-95 select-none"
                  >
                    Carregar Mais
                  </button>
                </div>
              )}


            </div>
          ) : (
            <EmptyState
              icon={<Users className="h-7 w-7 text-heal-blue" />}
              title={patients.length ? "Nenhum resultado" : "Cadastre o primeiro paciente"}
              description={patients.length ? "Tente outro nome ou selecione outro filtro." : "O cadastro permite registrar avaliações e agendar atendimentos."}
              action={patients.length ? <Button type="button" variant="secondary" onClick={() => {setQuery('');setStatus('all')}}>Limpar filtros</Button> : undefined}
            />
          )}
        </div>
      </div>



      <Modal open={modalOpen} title={editing ? 'Editar paciente' : 'Novo paciente'} onClose={() => {setFailure("");setModalOpen(false)}}>
        {failure && <p role="alert">{failure}</p>}
        <PatientForm patient={editing} onSubmit={handleSubmit} onCancel={() => {setFailure("");setModalOpen(false)}} />
      </Modal>
    </div>
  );
}
