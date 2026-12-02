import type { Attachment } from '@abodenestly/contract';
import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { FakeAuthClient } from '../core/auth/FakeAuthClient.ts';
import { drainAttachmentOutbox, isAllowedFile, pickAttachment, removeAttachment, type AttachmentDeps } from '../core/AttachmentPicker.ts';
import { openHouseholdDb, type HouseholdDb } from '../sync/db.ts';

// PANT-10: the CORE-11 control on a pantry item. The control's own rules are in core/AttachmentPicker.test.*.

const photo = () => new File(['x'], 'milk.jpg', { type: 'image/jpeg' });
const stamp = new Date('2026-12-02T08:00:00Z');

let db: HouseholdDb;
let api: FakeApiClient;
let puts: string[];
let online: boolean;
const deps = (): AttachmentDeps => ({
  db,
  api,
  upload: (url) => {
    puts.push(url);
    return Promise.resolve({ ok: true, value: null });
  },
  online: () => online,
  userId: 'u1',
  newId: () => 'q1',
  now: () => stamp,
});
const input = { householdId: 'h1', entity: 'pantry_item', entityId: 'e1', file: photo() } as const;

beforeEach(async () => {
  await Dexie.delete('abodenestly-h1');
  db = await openHouseholdDb('h1');
  api = new FakeApiClient();
  puts = [];
  online = true;
});

afterEach(() => db.close());

describe('PANT-10: photo of a pantry item', () => {
  it('PANT-10: AC3 offline the pick is queued for this item, sign is not called and nothing is recorded yet', async () => {
    online = false;

    const outcome = await pickAttachment(deps(), input);

    expect(outcome).toEqual({ status: 'queued' });
    expect(api.signAttachmentCalls).toEqual([]);
    expect(puts).toEqual([]);
    expect(await db.attachment.count()).toBe(0);
    const queued = await db.attachment_outbox.toArray();
    expect(queued).toHaveLength(1);
    expect(queued[0]).toMatchObject({ household_id: 'h1', entity: 'pantry_item', entity_id: 'e1', filename: 'milk.jpg', mime: 'image/jpeg' });
  });

  it('PANT-10: AC1 online the pick signs for this pantry item, uploads, and records the photo on it', async () => {
    const outcome = await pickAttachment(deps(), input);

    expect(outcome.status).toBe('uploaded');
    expect(api.signAttachmentCalls).toEqual([
      { household_id: 'h1', entity: 'pantry_item', entity_id: 'e1', filename: 'milk.jpg', mime: 'image/jpeg', size: 1 },
    ]);
    expect(puts).toEqual(['https://upload.test/a1']);
    expect(await db.attachment.where('[entity+entity_id]').equals(['pantry_item', 'e1']).toArray()).toHaveLength(1);
  });

  it('PANT-10: AC4 removing a photo soft-deletes the server row first, then marks the local row', async () => {
    const auth = new FakeAuthClient({ user: { id: 'u1' } });
    await pickAttachment(deps(), input);

    const result = await removeAttachment(deps(), auth, 'a1');

    expect(result).toEqual({ ok: true });
    expect(auth.deleteAttachmentCalls).toEqual([{ id: 'a1', deletedAt: stamp.toISOString() }]);
    const row = (await db.attachment.get('a1')) as Attachment;
    expect(row.deleted_at).toBe(stamp.toISOString());
  });

  it('PANT-10: a remove the server refuses leaves the local photo showing', async () => {
    const auth = new FakeAuthClient({ user: { id: 'u1' } });
    auth.deleteAttachmentError = { code: 'network' };
    await pickAttachment(deps(), input);

    const result = await removeAttachment(deps(), auth, 'a1');

    expect(result).toEqual({ ok: false });
    expect(((await db.attachment.get('a1')) as Attachment).deleted_at).toBeNull();
  });

  it('PANT-10: a pick for an item that has not reached the server yet is queued, not signed, and goes out once the item is pushed', async () => {
    let pending = true;
    const waiting: AttachmentDeps = { ...deps(), entityPending: () => Promise.resolve(pending) };

    expect(await pickAttachment(waiting, input)).toEqual({ status: 'queued' });
    expect(api.signAttachmentCalls).toEqual([]);

    // Back online but the item is still in the sync outbox: the drain leaves the pick alone, with no error.
    expect(await drainAttachmentOutbox(waiting)).toEqual({ status: 'done', uploaded: 0 });
    expect(api.signAttachmentCalls).toEqual([]);
    expect(await db.attachment_outbox.count()).toBe(1);

    pending = false;
    expect(await drainAttachmentOutbox(waiting)).toEqual({ status: 'done', uploaded: 1 });
    expect(api.signAttachmentCalls).toHaveLength(1);
    expect(await db.attachment_outbox.count()).toBe(0);
  });

  it('PANT-10: a photo-only control refuses a PDF and anything that is not an image', () => {
    const pdf = { type: 'application/pdf', size: 10 };
    expect(isAllowedFile(pdf)).toBe(true);
    expect(isAllowedFile(pdf, true)).toBe(false);
    expect(isAllowedFile({ type: 'image/png', size: 10 }, true)).toBe(true);
    expect(isAllowedFile({ type: 'image/gif', size: 10 }, true)).toBe(false);
  });
});
