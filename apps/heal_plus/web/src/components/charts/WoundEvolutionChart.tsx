import { formatDate } from '../../lib/date';
import type { Evaluation } from '../../lib/types';
import { formatRecordedDimensions } from '../../services/heal-analyzer/woundEvolutionService';

export function WoundEvolutionChart({ evaluations }: { evaluations: Evaluation[] }) {
  if (!evaluations.length) return <p className="text-sm">Nenhuma avaliação registrada.</p>;
  const timeline = [...evaluations].sort((a, b) => b.date.localeCompare(a.date));

  return (
    <section aria-label="Linha do tempo das avaliações" className="space-y-3">
      <h3 className="text-sm font-bold">Linha do tempo das avaliações</h3>
      <p className="text-sm text-heal-muted dark:text-zinc-400">Medidas e sinais informados pelo profissional em cada atendimento.</p>
      <div className="overflow-x-auto">
        <table className="w-full text-left text-sm">
          <thead>
            <tr className="border-b border-heal-line dark:border-zinc-800">
              <th scope="col" className="p-2">Data</th>
              <th scope="col" className="p-2">Região</th>
              <th scope="col" className="p-2">Medidas</th>
              <th scope="col" className="p-2">Dor</th>
              <th scope="col" className="p-2">Exsudato</th>
            </tr>
          </thead>
          <tbody>
            {timeline.map(item => (
              <tr key={item.id} className="border-b border-heal-line dark:border-zinc-800">
                <td className="p-2">{formatDate(item.date)}</td>
                <td className="p-2">{item.woundLocation || 'Não informada'}</td>
                <td className="p-2">{formatRecordedDimensions(item.timers?.tissue)}</td>
                <td className="p-2">{Number.isFinite(item.painLevel) ? `${item.painLevel}/10` : 'Não informada'}</td>
                <td className="p-2">{item.exudateAmount || 'Não informado'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
