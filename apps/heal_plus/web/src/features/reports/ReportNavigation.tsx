import { FileText, GitCompareArrows } from 'lucide-react';
import { NavLink } from 'react-router';

export function ReportNavigation() {
  return (
    <nav className="report-nav no-print" aria-label="Documentos">
      <NavLink to="/reports" end>
        <FileText size={18} />
        Relatório
      </NavLink>
      <NavLink to="/reports/compare">
        <GitCompareArrows size={18} />
        Comparar evolução
      </NavLink>
    </nav>
  );
}
