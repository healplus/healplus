import { useEffect, useState } from 'react';
import type { Evaluation, Patient } from '../../lib/types';
import { listEvaluations } from '../evaluations/evaluationService';
import { subscribePatients } from '../patients/patientService';

export function useReportData(uid?: string) {
  const [patients, setPatients] = useState<Patient[]>([]);
  const [evaluationsByPatient, setEvaluations] = useState<Record<string, Evaluation[]>>({});
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [revision, reload] = useState(0);
  useEffect(() => {
    if (!uid) return;
    setLoading(true);
    let generation = 0;
    const fail = () => {
      generation++;
      setFailed(true);
      setLoading(false);
    };
    const unsubscribe = subscribePatients(
      uid,
      (next) => {
        const id = ++generation;
        void Promise.all(next.map((patient) => listEvaluations(uid, patient.id)))
          .then((groups) => {
            if (id !== generation) return;
            setPatients(next);
            setEvaluations(Object.fromEntries(next.map((patient, i) => [patient.id, groups[i]])));
            setFailed(false);
            setLoading(false);
          })
          .catch(() => {
            if (id === generation) fail();
          });
      },
      fail
    );
    return () => {
      generation++;
      unsubscribe();
    };
  }, [uid, revision]);
  return { patients, evaluationsByPatient, loading, failed, retry: () => reload((i) => i + 1) };
}
