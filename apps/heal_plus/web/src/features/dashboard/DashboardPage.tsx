import { CalendarDays, ChevronRight, ClipboardPlus, FileText, ScanSearch, SplitSquareHorizontal } from 'lucide-react';
import './dashboard.css';
import { DeveloperPanel } from './DeveloperPanel';
import { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router';

import { useAuth } from '../../app/providers/AuthProvider';
import { LoadingState } from '../../components/ui/LoadingState';
import { formatDate, todayISO } from '../../lib/date';
import { isPresentationMode } from '../../lib/presentationMode';
import type { Appointment, Patient } from '../../lib/types';
import { subscribeAppointments } from '../agenda/agendaService';
import { listEvaluations } from '../evaluations/evaluationService';
import { subscribePatients } from '../patients/patientService';

export function DashboardPage() {
  const { user, profile } = useAuth();
  const [patients, setPatients] = useState<Patient[]>([]);
  const [appointments, setAppointments] = useState<Appointment[]>([]);
  const [evaluationCount, setEvaluationCount] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);

  const presentation = isPresentationMode();
  const [patientsFailed, failPatients] = useState(false);
  const [agendaFailed, failAgenda] = useState(false);
  useEffect(() => {
    if (!user) return;
    const stopPatients = subscribePatients(user.uid, rows => {
      setPatients(rows);
      failPatients(false);
      setLoading(false);
    }, () => { failPatients(true); setLoading(false); });
    const stopAgenda = presentation ? undefined : subscribeAppointments(user.uid, rows => {
      setAppointments(rows);
      failAgenda(false);
    }, () => failAgenda(true));
    return () => { stopPatients(); stopAgenda?.(); };
  }, [user, presentation]);

  useEffect(() => {
    if (!user) return;
    let current = true;
    setEvaluationCount(null);
    void Promise.all(patients.map(patient => listEvaluations(user.uid, patient.id)))
      .then(groups => { if (current) setEvaluationCount(groups.reduce((sum, rows) => sum + rows.length, 0)); })
      .catch(() => { if (current) setEvaluationCount(-1); });
    return () => { current = false; };
  }, [patients, user]);

  const upcoming = useMemo(() => appointments
    .filter(item => item.date >= todayISO() && item.status !== 'Cancelado')
    .sort((a,b) => a.date.localeCompare(b.date) || a.time.localeCompare(b.time)), [appointments]);
  const active = patients.filter(patient => !patient.archived).length;
  const display = profile?.displayName?.trim();
  const name = display && display !== user?.email?.split('@')[0] && !/[+@]/.test(display)
    ? display.split(' ')[0] : '';
  const date = new Intl.DateTimeFormat('pt-BR', {weekday:'long', day:'numeric',month:'long'}).format(new Date());
  if (loading) return <LoadingState label="Carregando painel..." />;
  return <div className="clinical-home">
    <header>
      <div><h1>{name && !presentation ? 'Olá, '+name : 'Painel clínico'}</h1><p className="date">{date}</p></div>
      <Link className="start" to="/evaluations/new"><ClipboardPlus size={18}/>Nova avaliação</Link>
    </header>
    <dl className="totals">
      <div><dt>Pacientes ativos</dt><dd>{patientsFailed?'—':active}</dd></div>
      <div><dt>Avaliações</dt><dd>{patientsFailed || evaluationCount === -1?'—':evaluationCount ?? '…'}</dd></div>
      {!presentation && <div><dt>Agendamentos</dt><dd>{agendaFailed?'—':upcoming.length}</dd></div>}
    </dl>
    {(patientsFailed || evaluationCount === -1) && <p role="alert">Atualize a página para recarregar os totais.</p>}
    <div className="sections">
      {!presentation && <section>
        <div className="section-title"><h2>Próximos atendimentos</h2><Link to="/agenda">Ver agenda</Link></div>
        <div className="grouped agenda">
          {agendaFailed ? <p role="alert">Agenda indisponível. Atualize para tentar novamente.</p> :
            upcoming.length ? upcoming.slice(0,5).map(item=><Link key={item.id} to="/agenda">
              <time>{item.time.slice(0,5)}</time>
              <span><strong>{item.patientName}</strong><small>{formatDate(item.date)} · {item.type}</small></span>
              <small>{item.status}</small>
            </Link>) : <div className="empty"><CalendarDays size={23}/><span>Nenhum atendimento agendado</span></div>}
        </div>
      </section>}
      <section>
        <div className="section-title"><h2>Ferramentas</h2></div>
        <div className="grouped">
          <Link to="/analyzer" aria-label="Heal Analyzer · Análise de imagem"><ScanSearch/>Heal Analyzer<ChevronRight/></Link>
          <Link to="/reports"><FileText/>Relatórios<ChevronRight/></Link>
          <Link to="/reports/compare"><SplitSquareHorizontal/>Comparar evolução<ChevronRight/></Link>
        </div>
      </section>
    </div>
    {import.meta.env.MODE === 'staging' && !presentation && <DeveloperPanel/>}
  </div>;
}
