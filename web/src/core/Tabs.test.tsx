import type { Household } from '@abodenestly/contract';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createMemoryRouter, Navigate, RouterProvider } from 'react-router';
import { RequireModule } from '../app/RequireModule.tsx';
import { Shell } from '../app/Shell.tsx';
import { ApiProvider } from './api/ApiProvider.tsx';
import { FakeApiClient } from './api/FakeApiClient.ts';
import { AuthProvider } from './auth/AuthProvider.tsx';
import { FakeAuthClient } from './auth/FakeAuthClient.ts';
import { writeLastHousehold } from './auth/lastHousehold.ts';
import { startTab } from './auth/landing.ts';
import { useHousehold } from './household/HouseholdProvider.tsx';

beforeEach(() => localStorage.clear());
afterEach(cleanup);

const household = (shopping: boolean, pantry: boolean, maintenance: boolean) =>
  ({ id: 'h1', module_shopping: shopping, module_pantry: pantry, module_maintenance: maintenance }) as Household;

// What the real Landing route does for a signed-in member: open the household's start tab.
function StartTab() {
  const { household: current } = useHousehold();
  return current ? <Navigate to={startTab(current)} replace /> : null;
}

// The routes the real router gates (app/router.tsx), with a Home that can flip a flag the way settings does.
function Home() {
  const { household: current, replace } = useHousehold();
  return (
    <div>
      <p>home page</p>
      <button type="button" onClick={() => current && replace({ ...current, module_pantry: true })}>
        turn pantry on
      </button>
    </div>
  );
}

async function renderShell(flags: [boolean, boolean, boolean], path: string) {
  const api = new FakeApiClient();
  api.fetchHouseholdResult = { ok: true, value: { role: 'owner', household: household(...flags) } };
  writeLastHousehold('h1');
  const router = createMemoryRouter(
    [
      {
        path: '/',
        element: <Shell />,
        children: [
          { path: '/', element: <StartTab /> },
          { path: '/home', element: <Home /> },
          { element: <RequireModule module="shopping" />, children: [{ path: '/shopping', element: <p>shopping page</p> }] },
          { element: <RequireModule module="pantry" />, children: [{ path: '/pantry', element: <p>pantry page</p> }] },
          { element: <RequireModule module="maintenance" />, children: [{ path: '/maintenance', element: <p>maintenance page</p> }] },
        ],
      },
    ],
    { initialEntries: [path] },
  );
  render(
    <AuthProvider client={new FakeAuthClient({ user: { id: 'u1' } })}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
  await act(async () => {
    await new Promise((r) => setTimeout(r, 0));
  });
  return router;
}

const tabLabels = () =>
  screen
    .getAllByRole('link', { name: /^(?!Search$|Notifications)/ })
    .map((a) => a.textContent);

describe('X7: tabs and routes follow the module flags', () => {
  // RequireModule sends a gated route to `/`, which lands on the household's start tab (Landing), so a pantry route
  // with shopping on opens Shopping and with every module off opens Home. Either way there is no error page.
  it('X7: AC1: with pantry off there is no Pantry tab and a pantry route redirects to the start tab, not an error', async () => {
    const router = await renderShell([true, false, true], '/pantry');
    expect(tabLabels()).toEqual(['Shopping', 'Maintenance', 'Home', 'Profile']);
    expect(router.state.location.pathname).toBe('/shopping');
    expect(screen.getByText('shopping page')).toBeTruthy();
    expect(screen.queryByText('pantry page')).toBeNull();
  });

  it('X7: a maintenance route redirects when maintenance is off, and shows the page when it is on', async () => {
    const off = await renderShell([true, true, false], '/maintenance');
    expect(off.state.location.pathname).toBe('/shopping');
    cleanup();
    localStorage.clear();
    const on = await renderShell([true, true, true], '/maintenance');
    expect(on.state.location.pathname).toBe('/maintenance');
    expect(screen.getByText('maintenance page')).toBeTruthy();
  });

  it('X7: AC3: with every module off the only tabs are Home and Profile and no module route opens', async () => {
    const router = await renderShell([false, false, false], '/shopping');
    expect(tabLabels()).toEqual(['Home', 'Profile']);
    expect(router.state.location.pathname).toBe('/home');
  });

  it('X7: AC4: the Pantry tab returns when the flag flips on', async () => {
    await renderShell([true, false, false], '/home');
    expect(tabLabels()).toEqual(['Shopping', 'Home', 'Profile']);
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'turn pantry on' }));
    });
    expect(tabLabels()).toEqual(['Shopping', 'Pantry', 'Home', 'Profile']);
  });
});
