import { useEffect, useRef, useState } from 'react';
import {
  House,
  Building2,
  CalendarDays,
  ClipboardList,
  FileBarChart,
  GitCompareArrows,
  LayoutDashboard,
  LogOut,
  MoreHorizontal,
  ScanSearch,
  Settings,
  User as UserIcon,
  Users,
  X
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { Link, useLocation } from 'react-router';
import { useAuth } from '../../app/providers/AuthProvider';
import { LogoutError, logout } from '../../features/auth/authService';
import { filterForPresentation } from '../../lib/presentationMode';
import { UserAvatar } from '../profile/UserAvatar';

interface SidebarProps {
  isOpen: boolean;
  setIsOpen: (open: boolean) => void;
  isDesktopHidden?: boolean;
}

type RouteMatch = 'exact' | 'prefix';

interface NavItemConfig {
  to: string;
  label: string;
  icon: LucideIcon;
  match?: RouteMatch;
}

/* ──────────────────────────────────────────────
   Navigation items — flat list like DevDeck
   ────────────────────────────────────────────── */

const navItems: NavItemConfig[] = [
  { to: '/dashboard', label: 'Dashboard', icon: LayoutDashboard, match: 'exact' },
  { to: '/patients', label: 'Pacientes', icon: Users, match: 'prefix' },
  { to: '/evaluations/new', label: 'Avaliações', icon: ClipboardList, match: 'exact' },
  { to: '/agenda', label: 'Agenda', icon: CalendarDays, match: 'exact' },
  { to: '/reports', label: 'Relatórios', icon: FileBarChart, match: 'exact' },
  { to: '/profile', label: 'Perfil', icon: UserIcon, match: 'prefix' }
];

/* Items inside the "Mais" dropdown */
const moreMenuItems: NavItemConfig[] = [
  { to: '/reports/compare', label: 'Comparar evolução', icon: GitCompareArrows, match: 'exact' },
  { to: '/analyzer', label: 'HEAL Analyzer', icon: ScanSearch, match: 'exact' },
  { to: '/settings', label: 'Configurações', icon: Settings, match: 'exact' }
];

/* Bottom bar keeps the core clinical flow; everything else goes to the drawer. */

function getNavigation() {
  const primary = filterForPresentation(navItems);
  const more = filterForPresentation(moreMenuItems);
  const bottom = [...primary.filter(item=>['/dashboard','/patients','/evaluations/new','/agenda'].includes(item.to)),...more.filter(item=>item.to==='/settings')];
  const drawer = [...primary.filter((item) => !bottom.includes(item)), ...more];
  return { primary, more, bottom, drawer };
}

/* ──────────────────────────────────────────────
   Helpers
   ────────────────────────────────────────────── */

function normalizePath(pathname: string) {
  if (pathname.length > 1 && pathname.endsWith('/')) {
    return pathname.slice(0, -1);
  }
  return pathname;
}

function isRouteActive(pathname: string, item: NavItemConfig) {
  const current = normalizePath(pathname);
  const target = normalizePath(item.to);
  if ((item.match ?? 'exact') === 'prefix') {
    return current === target || current.startsWith(`${target}/`);
  }
  return current === target;
}

/* ──────────────────────────────────────────────
   NavLink — Sidebar link
   ────────────────────────────────────────────── */

function NavLink({ item, onClick }: { item: NavItemConfig; onClick?: () => void }) {
  const { pathname } = useLocation();
  const active = isRouteActive(pathname, item);
  const Icon = item.icon;

  return (
    <Link
      to={item.to}
      onClick={onClick}
      aria-current={active ? 'page' : undefined}
      className={`group flex items-center gap-3.5 py-2.5 px-3.5 rounded-xl text-sm font-semibold transition-all duration-200 border w-full cursor-pointer ${
        active
          ? 'bg-transparent text-heal-ink dark:text-white font-black border-transparent'
          : 'text-heal-muted border-transparent hover:bg-heal-surfaceHover dark:hover:bg-zinc-900 hover:text-heal-ink dark:hover:text-white dark:text-zinc-400'
      }`}
    >
      <div className="relative flex items-center justify-center w-5 h-5">
        <Icon
          className={`w-5 h-5 transition-transform group-hover:scale-105 duration-200 ${
            active ? 'text-heal-blue dark:text-blue-400' : 'text-heal-muted dark:text-zinc-400'
          }`}
        />
      </div>
      <span>{item.label}</span>
    </Link>
  );
}

/* ──────────────────────────────────────────────
   User Profile Widget (bottom of sidebar)
   ────────────────────────────────────────────── */

function UserProfileWidget({ onSignOut }: { onSignOut: () => void }) {
  const { user, profile } = useAuth();
  const [dropdownOpen, setDropdownOpen] = useState(false);

  const displayName = profile?.displayName || user?.displayName || user?.email || 'Usuário';
  const photoURL = profile?.settings?.showProfilePhoto === false ? null : profile?.photoURL || user?.photoURL;
  const email = profile?.settings?.hideEmailPreview ? '' : profile?.email || user?.email || '';

  if (!user) return null;

  return (
    <div className="relative">
      <button
        type="button"
        onClick={() => setDropdownOpen(!dropdownOpen)}
        aria-haspopup="menu"
        aria-expanded={dropdownOpen}
        className="group w-full flex items-center justify-between p-3 rounded-2xl border border-transparent hover:border-heal-line dark:hover:border-zinc-800 hover:bg-heal-surfaceHover/60 dark:hover:bg-zinc-900/60 transition-all duration-200 cursor-pointer"
      >
        <div className="flex items-center gap-3 min-w-0 flex-grow">
          <UserAvatar
            name={displayName}
            src={photoURL}
            imageClassName="w-10 h-10 rounded-full object-cover border border-heal-line dark:border-zinc-700 shrink-0"
            fallbackClassName="w-10 h-10 rounded-full bg-heal-softBlue dark:bg-blue-950/40 text-heal-blue flex items-center justify-center text-sm font-bold border border-heal-blue/10 shrink-0"
          />
          <div className="text-left min-w-0 flex-grow">
            <p className="text-sm font-bold text-heal-ink dark:text-white truncate leading-tight">{displayName}</p>
            <p
              className="text-[11px] text-heal-muted dark:text-zinc-500 font-medium truncate leading-none mt-1"
              title={email}
            >
              {email}
            </p>
          </div>
        </div>
        <MoreHorizontal className="w-5 h-5 text-heal-muted dark:text-zinc-500 shrink-0 transition-colors duration-200 group-hover:text-heal-ink dark:group-hover:text-white" />
      </button>

      {/* Dropdown menu */}
      {dropdownOpen && (
        <>
          <button
            type="button"
            aria-label="Fechar menu da conta"
            className="fixed inset-0 z-40 cursor-default"
            onClick={() => setDropdownOpen(false)}
          />
          <div
            role="menu"
            className="absolute bottom-full left-0 z-50 mb-3 w-[min(288px,calc(100vw-2rem))] overflow-hidden rounded-[1.5rem] border border-slate-200 bg-white p-2.5 shadow-[0_18px_44px_rgba(15,23,42,0.18)] animate-slide-up dark:border-[#2f3336] dark:bg-[#16181c] dark:shadow-[0_18px_44px_rgba(0,0,0,0.45)]"
          >
            <Link
              to="/profile"
              role="menuitem"
              className="flex items-center gap-3.5 rounded-2xl px-4 py-3.5 text-[13.5px] font-extrabold text-slate-800 transition-colors hover:bg-slate-100 dark:text-[#e7e9ea] dark:hover:bg-white/[0.06]"
              onClick={() => setDropdownOpen(false)}
            >
              <UserIcon className="h-[21.5px] w-[21.5px] shrink-0" strokeWidth={2.1} />
              Meu Perfil
            </Link>
            <Link
              to="/settings"
              role="menuitem"
              className="flex items-center gap-3.5 rounded-2xl px-4 py-3.5 text-[13.5px] font-extrabold text-slate-800 transition-colors hover:bg-slate-100 dark:text-[#e7e9ea] dark:hover:bg-white/[0.06]"
              onClick={() => setDropdownOpen(false)}
            >
              <Settings className="h-[21.5px] w-[21.5px] shrink-0" strokeWidth={2.1} />
              Configurações
            </Link>
            <button
              type="button"
              role="menuitem"
              onClick={() => {
                setDropdownOpen(false);
                onSignOut();
              }}
              className="flex w-full items-center gap-3.5 rounded-2xl px-4 py-3.5 text-left text-[13.5px] font-extrabold text-red-500 transition-colors hover:bg-red-50 hover:text-red-600 dark:text-[#ff4545] dark:hover:bg-red-500/10 cursor-pointer"
            >
              <LogOut className="h-[21.5px] w-[21.5px] shrink-0" strokeWidth={2.1} />
              <span>Sair da Conta</span>
            </button>
          </div>
        </>
      )}
    </div>
  );
}

/* ──────────────────────────────────────────────
   Desktop Sidebar Content
   ────────────────────────────────────────────── */

function MoreDropdown({ onNavigate }: { onNavigate?: () => void }) {
  const [open, setOpen] = useState(false);
  const { pathname } = useLocation();
  const menuItems = getNavigation().more;
  const active = menuItems.some((item) => isRouteActive(pathname, item));

  return (
    <div className="relative">
      <button
        type="button"
        onClick={() => setOpen(!open)}
        aria-haspopup="menu"
        aria-expanded={open}
        className={`group flex items-center gap-3.5 py-2.5 px-3.5 rounded-xl text-sm font-semibold transition-all duration-200 border w-full cursor-pointer ${
          active
            ? 'text-heal-ink dark:text-white font-black border-transparent'
            : 'text-heal-muted border-transparent hover:bg-heal-surfaceHover dark:hover:bg-zinc-900 hover:text-heal-ink dark:hover:text-white dark:text-zinc-400'
        }`}
      >
        <div className="relative flex items-center justify-center w-5 h-5">
          <MoreHorizontal
            className={`w-5 h-5 transition-transform group-hover:scale-105 duration-200 ${active ? 'text-heal-blue' : 'text-heal-muted dark:text-zinc-400'}`}
          />
        </div>
        <span>Mais</span>
      </button>

      {open && (
        <>
          <button
            type="button"
            className="fixed inset-0 z-40 cursor-default"
            aria-label="Fechar menu Mais"
            onClick={() => setOpen(false)}
          />
          <div
            role="menu"
            className="absolute left-0 top-full z-50 mt-3 w-[min(288px,calc(100vw-2rem))] overflow-hidden rounded-[1.5rem] border border-slate-200 bg-white p-2.5 shadow-[0_18px_44px_rgba(15,23,42,0.18)] animate-slide-down dark:border-[#2f3336] dark:bg-[#16181c] dark:shadow-[0_18px_44px_rgba(0,0,0,0.45)]"
          >
            {menuItems.map((item) => {
              const Icon = item.icon;
              const itemActive = isRouteActive(pathname, item);
              return (
                <Link
                  key={item.to}
                  to={item.to}
                  role="menuitem"
                  className={`flex items-center gap-3.5 rounded-2xl px-4 py-3.5 text-[13.5px] font-extrabold transition-colors ${
                    itemActive
                      ? 'bg-heal-softBlue/55 text-heal-blue dark:bg-white/[0.06] dark:text-heal-blue'
                      : 'text-slate-800 hover:bg-slate-100 dark:text-[#e7e9ea] dark:hover:bg-white/[0.06]'
                  }`}
                  onClick={() => {
                    setOpen(false);
                    onNavigate?.();
                  }}
                >
                  <Icon className="h-[21.5px] w-[21.5px] shrink-0" strokeWidth={2.1} />
                  {item.label}
                </Link>
              );
            })}
          </div>
        </>
      )}
    </div>
  );
}

function SidebarContent({
  onNavigate,
  variant = 'desktop'
}: {
  onNavigate?: () => void;
  variant?: 'desktop' | 'mobile';
}) {
  const { profile } = useAuth();
  const [logoutError, setLogoutError] = useState<string | null>(null);
  const navigation = getNavigation();

  const handleSignOut = async () => {
    setLogoutError(null);
    try {
      await logout();
      window.location.href = '/login';
    } catch (error) {
      if (error instanceof LogoutError && error.localSessionClosed) {
        window.location.href = '/login';
        return;
      }
      setLogoutError(
        error instanceof Error ? error.message : 'Não foi possível encerrar a sessão. Tente novamente.'
      );
    }
  };

  return (
    <div className="workspace-rail flex h-full min-h-0 flex-col justify-between bg-white p-5 pb-[max(1.25rem,env(safe-area-inset-bottom))] pt-[max(1.25rem,env(safe-area-inset-top))] select-none dark:bg-zinc-950 lg:pb-5 lg:pt-5">
      <div className="space-y-5">
        {/* Logo */}
        <Link to="/dashboard" onClick={onNavigate} className="flex items-center px-3 py-1 group w-fit mb-2">
          <img
            src="/images/Logo_final_modobranco.png"
            width="155"
            height="41"
            alt="Heal+"
            className="h-10 w-auto object-contain group-hover:scale-105 transition-transform duration-300"
          />
        </Link>

        {/* Navegação principal */}
        <nav className="flex flex-col gap-0.5">
          {(variant === 'mobile' ? navigation.drawer : navigation.primary).map((item) => (
            <NavLink key={item.to} item={item} onClick={onNavigate} />
          ))}
          {variant === 'desktop' ? <MoreDropdown onNavigate={onNavigate} /> : null}
          {import.meta.env.MODE === 'staging' && (
            <a
              href="/swagger/"
              target="_blank"
              rel="noopener noreferrer"
              className="rounded-lg px-3.5 py-2 text-sm font-semibold text-sky-800 hover:bg-sky-50 dark:text-sky-300 dark:hover:bg-zinc-900"
            >
              Swagger Java ↗
            </a>
          )}
        </nav>
      </div>

      {/* Footer: user profile widget and institution */}
      <div className="shrink-0 space-y-2.5">
        <hr className="border-heal-line dark:border-zinc-800 mb-2" />
        {profile?.clinicName && (
          <div className="flex items-center gap-3 px-3.5 py-2 text-sm font-semibold text-heal-muted dark:text-zinc-400">
            <Building2 className="w-5 h-5 text-heal-muted dark:text-zinc-400 shrink-0" />
            <span className="truncate" title={profile.clinicName}>
              {profile.clinicName}
            </span>
          </div>
        )}
        {logoutError && (
          <p
            className="rounded-xl border border-red-200 bg-red-50 px-3 py-2 text-xs font-semibold text-red-700 dark:border-red-900/50 dark:bg-red-950/30 dark:text-red-300"
            role="alert"
          >
            {logoutError}
          </p>
        )}
        <UserProfileWidget onSignOut={handleSignOut} />
      </div>
    </div>
  );
}

/* ──────────────────────────────────────────────
   Mobile Bottom Nav (Twitter-style)
   ────────────────────────────────────────────── */

function MobileBottomNav() {
  const { pathname } = useLocation();
  const items = getNavigation().bottom;
  const selected = items.findIndex((item) => isRouteActive(pathname, item));
  const index = selected;

  return (
    <nav aria-label="Navegação principal" className="mobile-capsule lg:hidden" style={{gridTemplateColumns:"repeat("+items.length+",minmax(0,1fr))"}}>
      {index >= 0 && <span aria-hidden="true" className="tab-cursor" style={{width:"calc((100% - 12px) / "+items.length+")",transform: `translateX(${index * 100}%)` }} />}
      {items.map((item, i) => {
        const Icon = i === 0 ? House : item.icon;
        return (
          <Link key={item.to} to={item.to} aria-label={i===0?"Início":item.label} aria-current={selected === i ? 'page' : undefined}>
            <Icon aria-hidden="true" size={21} strokeWidth={i === index ? 2.3 : 2} />
            <span className="tab-label">{i === 0 ? 'Início' : item.label}</span>
          </Link>
        );
      })}

    </nav>
  );
}

export function Sidebar({ isOpen, setIsOpen, isDesktopHidden = false }: SidebarProps) {
  const drawer = useRef<HTMLElement>(null);
  useEffect(() => {
    if (!isOpen) return;
    const previous = document.activeElement;
    const panel = drawer.current;
    panel?.querySelector('button')?.focus();
    const keyboard = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setIsOpen(false);
      if (event.key !== 'Tab' || !panel) return;
      const targets = panel.querySelectorAll<HTMLElement>('button:not([disabled]),a[href]');
      const first = targets[0],
        last = targets[targets.length - 1];
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last?.focus();
      }
      if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first?.focus();
      }
    };
    document.addEventListener('keydown', keyboard);
    return () => {
      document.removeEventListener('keydown', keyboard);
      if (previous instanceof HTMLElement) previous.focus();
    };
  }, [isOpen, setIsOpen]);

  return (
    <>
      {/* Desktop sidebar */}
      <aside
        className={`${isDesktopHidden ? 'lg:hidden' : 'lg:flex'} hidden h-screen w-[280px] flex-col border-r border-heal-line bg-white dark:border-zinc-800 dark:bg-zinc-950 lg:fixed lg:inset-y-0 lg:z-40`}
      >
        <SidebarContent />
      </aside>

      {/* Mobile sidebar overlay */}
      {isOpen ? (
        <div className="fixed inset-0 z-50 lg:hidden">
          <button
            type="button"
            className="absolute inset-0 bg-slate-950/45 backdrop-blur-sm"
            aria-label="Fechar menu"
            onClick={() => setIsOpen(false)}
          />
          <aside
            ref={drawer}
            aria-label="Menu móvel"
            className="mobile-drawer relative h-full w-[min(86vw,320px)] min-w-[280px] border-r border-heal-line dark:border-zinc-800 bg-white dark:bg-zinc-950 shadow-lg"
          >
            <button
              type="button"
              className="absolute right-3 top-[max(0.75rem,env(safe-area-inset-top))] z-10 rounded-xl bg-white/80 p-2 text-heal-muted shadow-sm dark:bg-zinc-900"
              onClick={() => setIsOpen(false)}
              aria-label="Fechar sidebar"
            >
              <X className="h-5 w-5" />
            </button>
            <SidebarContent onNavigate={() => setIsOpen(false)} variant="mobile" />
          </aside>
        </div>
      ) : null}

      {/* Mobile bottom navigation bar */}
      <MobileBottomNav />
    </>
  );
}
