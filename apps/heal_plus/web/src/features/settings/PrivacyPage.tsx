import { useAuth } from '../../app/providers/AuthProvider';
import { PageHeader } from '../../components/ui/PageHeader';
import { updateSettings } from '../profile/profileService';

export function PrivacyPage() {
  const { user, profile } = useAuth();
  const settings = profile?.settings;

  const toggle = (key: string, value: boolean) => {
    if (user) void updateSettings(user.uid, { [key]: value });
  };

  return (
    <div className="workspace-page account-page">
      {/* Coluna Central */}
      <div className="page-content">
        <PageHeader showBack title="Privacidade" description="Segurança e visibilidade da conta" />

        <div className="surface space-y-5">
          <p className="text-xs leading-relaxed text-heal-muted dark:text-zinc-500 font-semibold select-none">
            Escolha quais dados da conta aparecem na interface.
          </p>
          <div className="space-y-3">
            <Toggle label="Ocultar e-mail no topo" checked={settings?.hideEmailPreview ?? false} onChange={value => toggle('hideEmailPreview', value)} />
            <Toggle label="Exibir foto de perfil" checked={settings?.showProfilePhoto ?? true} onChange={value => toggle('showProfilePhoto', value)} />
          </div>
        </div>
      </div>
    </div>
  );
}

function Toggle({ label, checked, onChange }: { label: string; checked: boolean; onChange: (value: boolean) => void }) {
  return (
    <label className="flex cursor-pointer items-center justify-between gap-4 rounded-xl border border-heal-line/75 bg-heal-canvas/40 p-3.5 dark:border-zinc-800/80 dark:bg-zinc-950/40 hover:bg-heal-canvas/60 dark:hover:bg-zinc-900/30 transition-all select-none">
      <span className="text-xs font-bold text-heal-ink dark:text-white">{label}</span>
      <span className={`relative shrink-0 h-6 w-11 focus-within:ring-2 focus-within:ring-offset-2 focus-within:ring-sky-700 rounded-full transition ${checked ? 'bg-heal-blue' : 'bg-slate-300 dark:bg-zinc-850'}`}>
        <input type="checkbox" className="sr-only" checked={checked} onChange={event => onChange(event.target.checked)} />
        <span className={`absolute top-0.5 h-5 w-5 rounded-full bg-white shadow-sm transition ${checked ? 'left-5.5' : 'left-0.5'}`} />
      </span>
    </label>
  );
}
