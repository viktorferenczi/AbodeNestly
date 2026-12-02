import type { Attachment, Household, Location, PantryItem, Profile } from '@abodenestly/contract';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { RequireModule } from '../app/RequireModule.tsx';
import { Shell } from '../app/Shell.tsx';
import { ApiProvider } from '../core/api/ApiProvider.tsx';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { AuthProvider } from '../core/auth/AuthProvider.tsx';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { writeLastHousehold } from '../core/auth/lastHousehold.ts';
import { FakeSync } from '../sync/FakeSync.ts';
import { openHouseholdDb } from '../sync/db.ts';
import { SyncProvider } from '../sync/SyncEngine.ts';
import { PantryOverview } from './PantryOverview.tsx';

// The control PUTs to a signed URL; tests answer without a network.
let puts: string[];
vi.mock('../core/api/apiClient.ts', async (orig) => ({
  ...(await orig<typeof import('../core/api/apiClient.ts')>()),
  uploadToSignedUrl: (url: string) => {
    puts.push(url);
    return Promise.resolve({ ok: true, value: null });
  },
}));

const house = () => ({ id: 'h1', name: 'Home One', currency: 'EUR', module_shopping: true, module_pantry: true, module_maintenance: true }) as Household;
const loc = (id: string, name: string, kind: Location['kind']) => ({ id, household_id: 'h1', name, kind, deleted_at: null }) as Location;
const milk = () =>
  ({ id: 'e1', household_id: 'h1', name: 'Milk', location_id: 'f', category_id: null, quantity: 1, unit: null, added_at: '2026-11-01', expires_at: null, note: null, low_threshold: null, auto_add: true, deleted_at: null }) as PantryItem;
const existingPhoto = () =>
  ({ id: 'a9', household_id: 'h1', entity: 'pantry_item', entity_id: 'e1', storage_path: 'households/h1/pantry_item/e1/a9.jpg', mime: 'image/jpeg', size_bytes: 1, created_by: 'u1', created_at: '2026-11-30T08:00:00Z', updated_at: '2026-11-30T08:00:00Z', deleted_at: null, sync_seq: 3 }) as Attachment;

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

async function seed(attachments: Attachment[] = []) {
  const db = await openHouseholdDb('h1');
  await db.location.bulkPut([loc('f', 'Fridge', 'fridge'), loc('z', 'Freezer', 'freezer')]);
  await db.pantry_item.bulkPut([milk()]);
  await db.attachment.bulkPut(attachments);
  await db.close();
}

async function renderPantry(prepare?: (api: FakeApiClient) => void) {
  const api = new FakeApiClient();
  prepare?.(api);
  api.fetchHousehold = async () => ({ ok: true, value: { household: house(), role: 'owner' } });
  api.fetchMyHouseholdsResult = { ok: true, value: [{ household: house(), role: 'owner' }] };
  writeLastHousehold('h1');
  const auth = new FakeAuthClient({ user: { id: 'u1' } });
  auth.profile = { id: 'u1', display_name: 'Ada' } as Profile;
  const sync = new FakeSync();
  const router = createMemoryRouter(
    [
      {
        element: <Shell />,
        children: [
          {
            element: <RequireModule module="pantry" />,
            children: [{ path: '/pantry', element: <SyncProvider engine={sync}><PantryOverview /></SyncProvider> }],
          },
        ],
      },
    ],
    { initialEntries: ['/pantry'] },
  );
  render(
    <AuthProvider client={auth}>
      <ApiProvider client={api}>
        <RouterProvider router={router} />
      </ApiProvider>
    </AuthProvider>,
  );
  return { api, auth };
}

async function openMilk() {
  fireEvent.click(await screen.findByRole('button', { name: /^Milk/ }));
  await screen.findByRole('heading', { name: 'Edit item' });
  // The control offers its buttons once the household database is open.
  await waitFor(() => expect((screen.getByRole('button', { name: 'Add photo' }) as HTMLButtonElement).disabled).toBe(false));
}

const choose = (file: File) => fireEvent.change(screen.getByTestId('attachments.photo'), { target: { files: [file] } });
const jpeg = () => new File(['x'], 'milk.jpg', { type: 'image/jpeg' });

beforeEach(async () => {
  setOnline(true);
  puts = [];
  localStorage.clear();
  await Dexie.delete('abodenestly-h1');
});
afterEach(cleanup);

describe('PANT-10: photo on the pantry item sheet (D2)', () => {
  it('PANT-10: edit offers Add photo first in the form, and no PDF button', async () => {
    await seed();
    await renderPantry();
    await openMilk();
    expect(screen.queryByRole('button', { name: 'Add PDF' })).toBeNull();
    const photoArea = screen.getByRole('region', { name: 'Attachments' });
    const name = screen.getByLabelText('Name');
    expect(photoArea.compareDocumentPosition(name) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.getByTestId('attachments.photo').getAttribute('accept')).toBe('image/*');
  });

  it('PANT-10: a PDF chosen on the photo input is refused with a photo-only message and no request', async () => {
    await seed();
    const { api } = await renderPantry();
    await openMilk();
    choose(new File(['y'], 'warranty.pdf', { type: 'application/pdf' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('Choose a photo up to 25 MB.'));
    expect(api.signAttachmentCalls).toEqual([]);
  });

  it('PANT-10: a photo picked for an item still waiting in the sync outbox stays queued until the item is pushed', async () => {
    const db = await openHouseholdDb('h1');
    await db.location.bulkPut([loc('f', 'Fridge', 'fridge')]);
    await db.pantry_item.bulkPut([milk()]);
    await db.outbox.add({ table: 'pantry_item', op: 'upsert', payload: { table: 'pantry_item', op: 'upsert', row_id: 'e1', data: { name: 'Milk' } } });
    await db.close();
    // The push fails, so the item stays in the sync outbox.
    const { api } = await renderPantry((a) => { a.syncPushResults = [{ ok: false, error: { code: 'unknown' } }]; });
    await openMilk();
    choose(jpeg());
    await waitFor(() => expect(screen.getByTestId('attachments.queued')).toBeTruthy());
    expect(api.signAttachmentCalls).toEqual([]);
    expect(screen.queryByRole('alert')).toBeNull();

    // The sync engine pushes the item: the outbox row goes, and the queued photo uploads by itself.
    const open = await openHouseholdDb('h1');
    await open.outbox.clear();
    await open.close();
    await waitFor(() => expect(api.signAttachmentCalls).toHaveLength(1));
    await waitFor(() => expect(screen.getByTestId('attachments.idle')).toBeTruthy());
  });

  it('PANT-10: new has no photo buttons and says to save first', async () => {
    await seed();
    await renderPantry();
    fireEvent.click(await screen.findByRole('button', { name: 'Add item' }));
    await screen.findByRole('heading', { name: 'New item' });
    expect(screen.getByTestId('photo.hint').textContent).toBe('Save the item to add a photo');
    expect(screen.queryByRole('button', { name: 'Add photo' })).toBeNull();
  });

  it('PANT-10: AC1 picking an image signs for this item and uploads it', async () => {
    await seed();
    const { api } = await renderPantry();
    await openMilk();
    choose(jpeg());
    await waitFor(() => expect(puts).toEqual(['https://upload.test/a1']));
    expect(api.signAttachmentCalls).toEqual([
      { household_id: 'h1', entity: 'pantry_item', entity_id: 'e1', filename: 'milk.jpg', mime: 'image/jpeg', size: 1 },
    ]);
  });

  it('PANT-10: AC2 after the upload, reopening the item shows the photo', async () => {
    await seed();
    await renderPantry();
    await openMilk();
    choose(jpeg());
    await waitFor(() => expect(screen.getAllByTestId('attachments.item')).toHaveLength(1));
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Edit item' })).toBeNull());

    await openMilk();

    const shown = await screen.findByTestId('attachments.item');
    await waitFor(() => expect(shown.querySelector('img')?.getAttribute('src')).toBe('https://signed.test/h1/pantry_item/e1/a1.jpg'));
  });

  it('PANT-10: AC3 offline the pick is queued and the sheet shows no error', async () => {
    setOnline(false);
    await seed();
    const { api } = await renderPantry();
    await openMilk();
    choose(jpeg());
    await waitFor(() => expect(screen.getByTestId('attachments.queued')).toBeTruthy());
    expect(screen.getByText("Will upload when you're online")).toBeTruthy();
    expect(screen.getAllByTestId('attachments.queuedItem')).toHaveLength(1);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(api.signAttachmentCalls).toEqual([]);
    // The sheet is still the editable item.
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(false);
  });

  it('PANT-10: AC4 Remove asks first; Keep leaves the photo; Remove soft-deletes it and it disappears', async () => {
    await seed([existingPhoto()]);
    const { auth } = await renderPantry();
    await openMilk();
    await screen.findByTestId('attachments.item');

    fireEvent.click(screen.getByRole('button', { name: 'Remove photo' }));
    const group = screen.getByRole('group', { name: 'Remove photo' });
    expect(within(group).getByText('Remove this photo?')).toBeTruthy();
    fireEvent.click(within(group).getByRole('button', { name: 'Keep' }));
    expect(auth.deleteAttachmentCalls).toEqual([]);
    expect(screen.getAllByTestId('attachments.item')).toHaveLength(1);

    fireEvent.click(screen.getByRole('button', { name: 'Remove photo' }));
    fireEvent.click(within(screen.getByRole('group', { name: 'Remove photo' })).getByRole('button', { name: 'Remove' }));

    await waitFor(() => expect(screen.queryAllByTestId('attachments.item')).toHaveLength(0));
    expect(auth.deleteAttachmentCalls).toHaveLength(1);
    expect(auth.deleteAttachmentCalls[0]!.id).toBe('a9');
    const db = await openHouseholdDb('h1');
    expect((await db.attachment.get('a9'))!.deleted_at).not.toBeNull();
    db.close();
  });

  it('PANT-10: a remove that fails keeps the photo and says so, and Remove tries again', async () => {
    await seed([existingPhoto()]);
    const { auth } = await renderPantry();
    await openMilk();
    await screen.findByTestId('attachments.item');
    auth.deleteAttachmentError = { code: 'unknown' };

    fireEvent.click(screen.getByRole('button', { name: 'Remove photo' }));
    fireEvent.click(within(screen.getByRole('group', { name: 'Remove photo' })).getByRole('button', { name: 'Remove' }));

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('Could not remove the photo.'));
    expect(screen.getAllByTestId('attachments.item')).toHaveLength(1);

    auth.deleteAttachmentError = null;
    fireEvent.click(within(screen.getByRole('group', { name: 'Remove photo' })).getByRole('button', { name: 'Remove' }));
    await waitFor(() => expect(screen.queryAllByTestId('attachments.item')).toHaveLength(0));
  });

  it('PANT-10: offline Remove photo is disabled and says to connect', async () => {
    await seed([existingPhoto()]);
    await renderPantry();
    await openMilk();
    await screen.findByTestId('attachments.item');
    setOnline(false);
    await act(async () => {
      window.dispatchEvent(new Event('offline'));
    });
    await waitFor(() => expect((screen.getByRole('button', { name: 'Remove photo' }) as HTMLButtonElement).disabled).toBe(true));
    const note = screen.getByText('Connect to remove this photo');
    expect(screen.getByRole('button', { name: 'Remove photo' }).getAttribute('aria-describedby')).toBe(note.id);
  });
});
