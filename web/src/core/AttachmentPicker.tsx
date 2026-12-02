import type { Attachment, AttachmentEntity } from '@abodenestly/contract';
import { useCallback, useEffect, useId, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { useOnline } from '../ui/useOnline.ts';
import { useLiveQuery } from '../ui/useLiveQuery.ts';
import { useApi } from './api/ApiProvider.tsx';
import { uploadToSignedUrl, type UploadFn } from './api/apiClient.ts';
import { useAuth } from './auth/AuthProvider.tsx';
import { useHousehold } from './household/HouseholdProvider.tsx';
import { drainAttachmentOutbox, isAllowedFile, pickAttachment, removeAttachment, type AttachmentDeps, type PickOutcome } from './AttachmentPicker.ts';
import styles from './AttachmentPicker.module.css';

type Props = {
  householdId: string;
  entity: AttachmentEntity;
  entityId: string;
  /** The entity's module flag; off renders nothing (SPEC §9 X7). */
  enabled: boolean;
  /** Injectable for tests; the real PUT by default. */
  upload?: UploadFn;
  /** Photos only (PANT-10): no "Add PDF". */
  photoOnly?: boolean;
  /** Each uploaded file gets a "Remove photo" button that asks first (PANT-10). */
  removable?: boolean;
};

type Retry = { kind: 'pick'; file: File } | { kind: 'drain' };

const isImage = (mime: string) => mime.startsWith('image/');

function Thumb({ attachment }: { attachment: Attachment }) {
  const { client } = useAuth();
  const [url, setUrl] = useState<string | null>(null);
  useEffect(() => {
    if (!isImage(attachment.mime)) return;
    let active = true;
    void client.attachmentUrl(attachment.storage_path).then((u) => active && setUrl(u));
    return () => {
      active = false;
    };
  }, [client, attachment.storage_path, attachment.mime]);
  const name = attachment.storage_path.split('/').pop() ?? attachment.storage_path;
  if (isImage(attachment.mime) && url) return <img src={url} alt={name} className={styles.thumb} />;
  return <span className={styles.file}>{name}</span>;
}

function QueuedThumb({ bytes, filename, mime }: { bytes: ArrayBuffer; filename: string; mime: string }) {
  // The local preview of a pick that has not uploaded yet.
  const url = useMemo(() => (isImage(mime) && typeof URL.createObjectURL === 'function' ? URL.createObjectURL(new Blob([bytes], { type: mime })) : null), [bytes, mime]);
  useEffect(() => () => void (url && URL.revokeObjectURL?.(url)), [url]);
  return url ? <img src={url} alt={filename} className={styles.thumb} /> : <span className={styles.file}>{filename}</span>;
}

// CORE-11: the shared attachment control that pantry items, assets and log entries host.
export function AttachmentPicker({ householdId, entity, entityId, enabled, upload = uploadToSignedUrl, photoOnly = false, removable = false }: Props) {
  const online = useOnline();
  const api = useApi();
  const { session, client } = useAuth();
  const { db } = useHousehold();
  const photoInput = useRef<HTMLInputElement>(null);
  const pdfInput = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [retry, setRetry] = useState<Retry | null>(null);
  // PANT-10: the attachment waiting for the remove confirmation, and a failed remove.
  const [confirming, setConfirming] = useState<string | null>(null);
  const [removeFailed, setRemoveFailed] = useState(false);
  const [removing, setRemoving] = useState(false);
  const offlineNoteId = useId();
  const draining = useRef(false);
  const onlineRef = useRef(online);
  onlineRef.current = online;
  const userId = session?.user.id ?? null;

  const attachments = useLiveQuery(
    () => (db ? db.attachment.where('[entity+entity_id]').equals([entity, entityId]).toArray() : []),
    [db, entity, entityId],
  );
  const queued = useLiveQuery(
    () => (db ? db.attachment_outbox.filter((r) => r.entity === entity && r.entity_id === entityId).toArray() : []),
    [db, entity, entityId],
  );

  // The entity's own create or edit is still queued for /sync: signing now would be refused (the server has no such row yet).
  const entityWaiting = useLiveQuery(
    () => (db ? db.outbox.filter((r) => (r.payload as { row_id?: string } | null)?.row_id === entityId).count().then((n) => n > 0) : false),
    [db, entityId],
  );

  const deps = useCallback(
    (): AttachmentDeps | null =>
      db
        ? {
            db, api, upload, online: () => onlineRef.current, userId, newId: () => crypto.randomUUID(),
            entityPending: async (_entity, id) => (await db.outbox.filter((r) => (r.payload as { row_id?: string } | null)?.row_id === id).count()) > 0,
          }
        : null,
    [db, api, upload, userId],
  );

  const finish = useCallback((outcome: PickOutcome | { status: 'drained'; error?: string }, again: Retry) => {
    if (outcome.status === 'error') {
      setError(outcome.code === 'module_disabled' ? 'Attachments are turned off for this household.' : 'Could not attach the file.');
      setRetry(again);
    } else {
      setError(null);
      setRetry(null);
    }
  }, []);

  const drain = useCallback(async () => {
    const d = deps();
    if (!d || draining.current) return;
    draining.current = true;
    let showedBusy = false;
    try {
      // Mount and reconnect always call this; an empty queue must not flash "uploading".
      if ((await d.db.attachment_outbox.count()) === 0) return;
      setBusy(true);
      showedBusy = true;
      const result = await drainAttachmentOutbox(d);
      if (result.status === 'error') finish({ status: 'error', code: result.code }, { kind: 'drain' });
      else finish({ status: 'drained' }, { kind: 'drain' });
    } finally {
      draining.current = false;
      // An empty pass never raised the flag; clearing it would cancel the "uploading" of a pick that started meanwhile.
      if (showedBusy) setBusy(false);
    }
  }, [deps, finish]);

  // On mount and whenever the device comes back online (step 4).
  // Also once the entity's own row has been pushed (`entityWaiting` goes false), so a pick queued behind it goes out.
  useEffect(() => {
    if (enabled && online && db && entityWaiting === false) void drain();
  }, [enabled, online, db, drain, entityWaiting]);

  const pick = useCallback(
    async (file: File) => {
      const d = deps();
      if (!d) return;
      // Offline goes straight to the queue; "uploading" would flash for nothing.
      setBusy(onlineRef.current);
      setError(null);
      try {
        finish(await pickAttachment(d, { householdId, entity, entityId, file }), { kind: 'pick', file });
      } finally {
        setBusy(false);
      }
    },
    [deps, householdId, entity, entityId, finish],
  );

  async function remove(id: string) {
    const d = deps();
    if (!d || removing) return;
    setRemoving(true);
    setRemoveFailed(false);
    try {
      const result = await removeAttachment(d, client, id);
      if (result.ok) setConfirming((cur) => (cur === id ? null : cur));
      else setRemoveFailed(true);
    } catch {
      // The local write can throw (e.g. the household database closed on a switch); the photo stays.
      setRemoveFailed(true);
    } finally {
      setRemoving(false);
    }
  }

  function onFile(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    if (!isAllowedFile(file, photoOnly)) {
      setError(photoOnly ? 'Choose a photo up to 25 MB.' : 'Choose a photo or a PDF up to 25 MB.');
      setRetry(null);
      return;
    }
    void pick(file);
  }

  if (!enabled) return null;

  const live = (attachments ?? []).filter((a) => a.deleted_at === null);
  const waiting = queued ?? [];
  const state = busy ? 'uploading' : error ? 'error' : waiting.length > 0 ? 'queued' : 'idle';

  return (
    <section className={styles.root} aria-label="Attachments" data-testid={`attachments.${state}`}>
      <div className={styles.actions}>
        <button type="button" className={styles.button} onClick={() => photoInput.current?.click()} disabled={busy || !db}>
          Add photo
        </button>
        {photoOnly ? null : (
          <button type="button" className={styles.button} onClick={() => pdfInput.current?.click()} disabled={busy || !db}>
            Add PDF
          </button>
        )}
      </div>
      <input ref={photoInput} type="file" accept="image/*" hidden data-testid="attachments.photo" onChange={onFile} />
      {photoOnly ? null : <input ref={pdfInput} type="file" accept="application/pdf" hidden data-testid="attachments.pdf" onChange={onFile} />}

      <p aria-live="polite" className={styles.note}>
        {state === 'uploading' ? 'Uploading…' : state === 'queued' ? "Will upload when you're online" : ''}
      </p>
      {state === 'error' ? (
        <div role="alert" className={styles.error}>
          <span>{error}</span>
          {retry ? (
            <button
              type="button"
              className={styles.button}
              data-testid="attachments.retry"
              onClick={() => (retry.kind === 'pick' ? void pick(retry.file) : void drain())}
            >
              Retry
            </button>
          ) : null}
        </div>
      ) : null}

      {removable && !online && live.length > 0 ? <p id={offlineNoteId} className={styles.note}>Connect to remove this photo</p> : null}
      {removeFailed ? (
        <p role="alert" className={styles.error}>
          Could not remove the photo.
        </p>
      ) : null}

      <ul className={styles.list}>
        {live.map((a) => (
          <li key={a.id} data-testid="attachments.item">
            <Thumb attachment={a} />
            {removable ? (
              confirming === a.id ? (
                <div role="group" aria-label="Remove photo" className={styles.confirm}>
                  <span>Remove this photo?</span>
                  <button type="button" className={styles.button} disabled={removing || !online} aria-describedby={!online ? offlineNoteId : undefined} onClick={() => void remove(a.id)} data-testid="attachments.removeConfirm">
                    Remove
                  </button>
                  <button type="button" className={styles.button} disabled={removing} onClick={() => { setConfirming(null); setRemoveFailed(false); }}>
                    Keep
                  </button>
                </div>
              ) : (
                <button type="button" className={styles.button} disabled={!online} aria-describedby={!online ? offlineNoteId : undefined} onClick={() => { setConfirming(a.id); setRemoveFailed(false); }} data-testid="attachments.remove">
                  Remove photo
                </button>
              )
            ) : null}
          </li>
        ))}
        {waiting.map((q) => (
          <li key={q.id} data-testid="attachments.queuedItem">
            <QueuedThumb bytes={q.bytes} filename={q.filename} mime={q.mime} />
          </li>
        ))}
      </ul>
    </section>
  );
}
