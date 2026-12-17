import { APP_VERSION } from '../../lib/constants';
import { PageHeader } from '../../components/ui/PageHeader';

export function AboutPage() {
  return (
    <div className="workspace-page account-page">
      {/* Coluna Central */}
      <div className="page-content">
        <PageHeader showBack title="Sobre o Heal+" description={`Versão ${APP_VERSION}`} />

        <div className="surface space-y-4">
          <p className="text-xs leading-relaxed text-slate-600 dark:text-zinc-400 select-none">
            Versão web acadêmica do Heal+, reconstruída em React, TypeScript, Vite e Supabase para demonstrar testes de autenticação,
            regras, persistência, upload, ROI e relatórios.
          </p>
          <p className="text-[10px] font-bold text-slate-400 dark:text-zinc-600 uppercase tracking-wider select-none">
            Versão do Aplicativo: {APP_VERSION}
          </p>
        </div>
      </div>
    </div>
  );
}
