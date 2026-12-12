import { useState } from 'react';
import { useApi } from '../core/api/ApiProvider.tsx';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { useOnline } from '../ui/useOnline.ts';
import { exportLog, savePdf, type ExportOutcome, type ExportRange } from './ExportPdf.ts';
import styles from './Tasks.module.css';

const MESSAGES: Record<Extract<ExportOutcome, { status: 'error' }>['code'], string> = {
  network: 'Could not reach the server. Try again.',
  forbidden: 'You can not export this household.',
  module_disabled: 'Maintenance is turned off for this household.',
  unknown: 'Could not export the PDF. Try again.',
};

type Props = { range: ExportRange; save?: (file: Blob, fileName: string) => Promise<void> };

// DESIGN E6 and E15: "Export PDF" needs the network, so it is disabled offline and says so; the list or report is never touched.
export function ExportPdfButton({ range, save = savePdf }: Props) {
  const api = useApi();
  const online = useOnline();
  const { household } = useHousehold();
  const [state, setState] = useState<{ kind: 'idle' } | { kind: 'exporting' } | { kind: 'saved' } | { kind: 'error'; code: keyof typeof MESSAGES }>({ kind: 'idle' });
  const noteId = 'export-offline-note';

  if (!household) return null;
  const run = async () => {
    setState({ kind: 'exporting' });
    try {
      const out = await exportLog({ api, online: () => navigator.onLine, save }, household.id, range);
      setState(out.status === 'saved' ? { kind: 'saved' } : out.status === 'error' ? { kind: 'error', code: out.code } : { kind: 'idle' });
    } catch {
      setState({ kind: 'error', code: 'unknown' });
    }
  };

  return (
    <div className={styles.exportBox} data-testid="export-pdf" data-state={state.kind}>
      <button type="button" className={styles.secondary} disabled={!online || state.kind === 'exporting'} aria-describedby={!online ? noteId : undefined} onClick={() => void run()}>
        {state.kind === 'exporting' ? 'Exporting…' : 'Export PDF'}
      </button>
      {!online ? (
        <p id={noteId} className={styles.note}>
          Connect to the internet to export.
        </p>
      ) : null}
      <p aria-live="polite" className={styles.note}>
        {state.kind === 'saved' ? 'PDF ready.' : ''}
      </p>
      {state.kind === 'error' ? <p role="alert">{MESSAGES[state.code]}</p> : null}
    </div>
  );
}
