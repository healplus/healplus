import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { Sidebar } from '../../components/layout/sidebar';

const mocks = vi.hoisted(() => ({
  user: { uid: 'alice', email: 'alice@example.com' },
  profile: { displayName: 'Alice Liddell', clinicName: 'Fatec Itaquera', email: 'alice@example.com' }
}));

const authServiceMocks = vi.hoisted(() => {
  class LogoutError extends Error {
    constructor(
      message: string,
      readonly localSessionClosed: boolean
    ) {
      super(message);
    }
  }

  return {
    logout: vi.fn(),
    LogoutError
  };
});

vi.mock('../../app/providers/AuthProvider', () => ({
  useAuth: () => ({ user: mocks.user, profile: mocks.profile, loading: false })
}));

vi.mock('../../app/providers/ThemeProvider', () => ({
  useTheme: () => ({ theme: 'light' })
}));

vi.mock('../../features/auth/authService', () => authServiceMocks);

describe('Sidebar', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('oculta agenda e assistente no modo de demonstração', async () => {
    vi.stubEnv('VITE_PRESENTATION_MODE', 'true');
    render(
      <MemoryRouter>
        <Sidebar isOpen setIsOpen={() => undefined} />
      </MemoryRouter>
    );

    expect(screen.queryByText('Agenda')).not.toBeInTheDocument();
    expect(screen.queryByText('Assistente')).not.toBeInTheDocument();
    expect(screen.getAllByText('Pacientes').length).toBeGreaterThan(0);

    const bottomNav = screen.getByRole('navigation', { name: 'Navegação principal' });
    expect(within(bottomNav).getAllByRole('link').map(link => link.getAttribute('href'))).toEqual([
      '/dashboard',
      '/patients',
      '/evaluations/new',
      '/settings'
    ]);

    const mobileMenu = screen.getByLabelText('Menu móvel');
    expect(within(mobileMenu).getByText('Relatórios')).toBeInTheDocument();
    expect(within(mobileMenu).getByText('HEAL Analyzer')).toBeInTheDocument();
    expect(within(mobileMenu).getByText('Perfil')).toBeInTheDocument();
  });

  it('renderiza itens principais, instituicao e email', async () => {
    render(
      <MemoryRouter>
        <Sidebar isOpen={false} setIsOpen={() => undefined} />
      </MemoryRouter>
    );

    const tabs = within(screen.getByRole('navigation',{name:'Navegação principal'}));
    expect(tabs.getAllByRole('link').map(a=>a.getAttribute('href'))).toEqual(['/dashboard','/patients','/evaluations/new','/agenda','/settings']);
    expect(tabs.queryByRole('button')).toBeNull();
    expect(screen.getAllByText('Dashboard').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Pacientes').length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Avalia[cç][oõ]es/i).length).toBeGreaterThan(0);
    expect(screen.getAllByText('Agenda').length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Relat[oó]rios/i).length).toBeGreaterThan(0);
    expect(screen.queryByText('Assistente')).not.toBeInTheDocument();
    expect(screen.getAllByText('Perfil').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Fatec Itaquera').length).toBeGreaterThan(0);
    expect(screen.getAllByText('alice@example.com').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Alice Liddell').length).toBeGreaterThan(0);

    // Clica em "Mais" para abrir o dropdown
    const maisButton = screen.getByRole('button', { name: /Mais/i });
    await userEvent.click(maisButton);

    expect(screen.getAllByText(/Comparar evolu[cç][aã]o/i).length).toBeGreaterThan(0);
    expect(screen.getAllByText('HEAL Analyzer').length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Configura[cç][oõ]es/i).length).toBeGreaterThan(0);
  });

  it('ativa apenas Relatórios na rota /reports', async () => {
    render(
      <MemoryRouter initialEntries={['/reports']}>
        <Sidebar isOpen={false} setIsOpen={() => undefined} />
      </MemoryRouter>
    );

    const reportsLink = screen.getAllByRole('link', { name: /Relat[oó]rios/i })[0];
    expect(reportsLink.className).toContain('font-black');

    // Abre o dropdown "Mais" para verificar "Comparar evolução"
    const maisButton = screen.getByRole('button', { name: /Mais/i });
    await userEvent.click(maisButton);

    const compareLink = screen.getByRole('menuitem', { name: /Comparar evolu[cç][aã]o/i });
    expect(compareLink.className).not.toContain('text-heal-blue');
  });

  it('ativa apenas Comparar evolução na rota /reports/compare', async () => {
    render(
      <MemoryRouter initialEntries={['/reports/compare']}>
        <Sidebar isOpen={false} setIsOpen={() => undefined} />
      </MemoryRouter>
    );

    const reportsLink = screen.getAllByRole('link', { name: /Relat[oó]rios/i })[0];
    expect(reportsLink.className).not.toContain('font-black');

    // Abre o dropdown "Mais" para verificar "Comparar evolução"
    const maisButton = screen.getByRole('button', { name: /Mais/i });
    await userEvent.click(maisButton);

    const compareLink = screen.getByRole('menuitem', { name: /Comparar evolu[cç][aã]o/i });
    expect(compareLink.className).toContain('text-heal-blue');
  });

  it('mantém no menu móvel perfil, comparação, Analyzer e configurações', () => {
    render(
      <MemoryRouter initialEntries={['/analyzer']}>
        <Sidebar isOpen setIsOpen={() => undefined} />
      </MemoryRouter>
    );

    const mobileMenu = screen.getByLabelText('Menu móvel');

    expect(within(mobileMenu).queryByText('Assistente')).not.toBeInTheDocument();
    expect(within(mobileMenu).getByText('Perfil')).toBeInTheDocument();
    expect(within(mobileMenu).getByText(/Comparar evolu[cç][aã]o/i)).toBeInTheDocument();
    expect(within(mobileMenu).getByText('Relatórios')).toBeInTheDocument();
    expect(within(mobileMenu).getByText('HEAL Analyzer')).toBeInTheDocument();
    expect(within(mobileMenu).getByText(/Configura[cç][oõ]es/i)).toBeInTheDocument();

    expect(within(mobileMenu).queryByText('Dashboard')).not.toBeInTheDocument();
    expect(within(mobileMenu).queryByText('Pacientes')).not.toBeInTheDocument();
    expect(within(mobileMenu).getByRole('link', { name: 'HEAL Analyzer' }).className).toContain('font-black');
  });

  it('mantém a área atual e mostra ação segura quando o logout local falha', async () => {
    authServiceMocks.logout.mockRejectedValueOnce(
      new authServiceMocks.LogoutError(
        'Não foi possível encerrar a sessão neste dispositivo. Tente novamente.',
        false
      )
    );
    const user = userEvent.setup();
    render(
      <MemoryRouter>
        <Sidebar isOpen={false} setIsOpen={() => undefined} />
      </MemoryRouter>
    );

    await user.click(screen.getByRole('button', { name: /Alice Liddell/i }));
    expect(screen.getByRole('menuitem', { name: 'Meu Perfil' })).toBeInTheDocument();
    expect(screen.queryByText('Encerra sessões em todos os dispositivos')).not.toBeInTheDocument();
    await user.click(screen.getByRole('menuitem', { name: /Sair da Conta/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Não foi possível encerrar a sessão neste dispositivo. Tente novamente.'
    );
  });
});
