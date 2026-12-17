import { useState, type ReactNode } from 'react';
import { Link, useSearchParams } from 'react-router';
import { Sidebar } from "../../components/layout/sidebar";
import { Topbar } from "../../components/layout/Topbar";
import { AnalyzerWorkbench } from "../../components/heal-analyzer/analyzer-workbench";

import { NeuralAnalyzer } from './NeuralAnalyzer';

function ResearchMode({ toggle, children }: { toggle: () => void; children: ReactNode }) {
  const [params] = useSearchParams();
  if (!params.has('patientId') && !params.has('assessmentId') && params.get('mode') !== 'manual') {
    return <NeuralAnalyzer toggle={toggle} />;
  }

  return (
    <>
      <Link className="mx-5 block py-2 text-sm font-semibold text-heal-blue" to="/analyzer">
        Voltar para análise neural
      </Link>
      {children}
    </>
  );
}

function AnalyzerPageWithSidebar() {
  const [isSidebarOpen, setIsSidebarOpen] = useState(false);
  const [isSidebarCollapsed, setIsSidebarCollapsed] = useState(false);

  const toggleSidebar = () => setIsSidebarCollapsed(current => !current);
  const workbench = (
    <AnalyzerWorkbench
      showSidebarToggle
      isSidebarCollapsed={isSidebarCollapsed}
      onToggleSidebar={toggleSidebar}
    />
  );
  return (
    <div className="heal-space analyzer-space flex h-screen w-full overflow-hidden bg-heal-canvas text-heal-ink antialiased dark:bg-[#060606] dark:text-white">
      {!isSidebarCollapsed ? <Sidebar isOpen={isSidebarOpen} setIsOpen={setIsSidebarOpen} /> : null}

      <div
        className={`relative flex min-h-0 min-w-0 flex-grow flex-col overflow-hidden bg-heal-canvas transition-[padding] duration-300 dark:bg-[#060606] ${
          isSidebarCollapsed ? '' : 'border-l border-heal-line lg:pl-[280px] dark:border-[#1f1f23]/40'
        }`}
      >
        <div className={`shrink-0 lg:hidden ${isSidebarCollapsed ? 'hidden' : ''}`}>
          <Topbar onMenuClick={() => setIsSidebarOpen(true)} />
        </div>

        <div className="analyzer-scroll relative min-h-0 flex-grow overflow-y-auto">
          {import.meta.env.MODE === 'staging'
            ? <ResearchMode toggle={toggleSidebar}>{workbench}</ResearchMode>
            : workbench}
        </div>
      </div>
    </div>
  );
}

export function AnalyzerPage() {
  return <AnalyzerPageWithSidebar />;
}

export function StandaloneAnalyzerPage() {
  return <AnalyzerPageWithSidebar />;
}
