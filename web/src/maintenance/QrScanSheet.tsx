import { useEffect, useRef, useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router';
import { qrScannerDevice, type ScannerDevice } from '../core/barcode/ScannerDevice.ts';
import { useHousehold } from '../core/household/HouseholdProvider.tsx';
import { Sheet } from '../ui/Sheet.tsx';
import { assetIdFromScan } from './QrLabel.ts';
import styles from './Assets.module.css';

type Phase = 'scanning' | 'denied' | 'unavailable' | 'unsupported';

// "Scan QR" on E8: read a label with the camera (or paste the code where the browser cannot) and open that asset from the local database.
export function QrScanSheet({ onClose, device = qrScannerDevice }: { onClose: () => void; device?: ScannerDevice }) {
  const { db, household } = useHousehold();
  const navigate = useNavigate();
  const video = useRef<HTMLVideoElement>(null);
  const handled = useRef(false);
  const [phase, setPhase] = useState<Phase>(() => (device.supported() ? 'scanning' : 'unsupported'));
  const [code, setCode] = useState('');
  const [notFound, setNotFound] = useState(false);
  const householdId = household?.id;

  const open = async (raw: string) => {
    const id = assetIdFromScan(raw);
    const asset = id && db ? await db.asset.get(id) : undefined;
    if (!asset || asset.deleted_at != null || asset.household_id !== householdId) {
      setNotFound(true);
      handled.current = false;
      return;
    }
    onClose();
    navigate(`/maintenance/assets/${asset.id}`);
  };

  useEffect(() => {
    if (phase !== 'scanning') return;
    let cancelled = false;
    let stop: (() => void) | null = null;
    device
      .start(video.current!, (raw) => {
        // A read that is not one of our labels is ignored while the camera keeps looking.
        if (cancelled || handled.current || !assetIdFromScan(raw)) return;
        handled.current = true;
        void open(raw);
      })
      .then((s) => {
        if (cancelled) return s.stop();
        stop = () => s.stop();
      })
      .catch((e: unknown) => {
        if (cancelled) return;
        const n = e instanceof Error ? e.name : '';
        setPhase(n === 'NotAllowedError' || n === 'SecurityError' ? 'denied' : n === 'NotSupportedError' ? 'unsupported' : 'unavailable');
      });
    return () => {
      cancelled = true;
      stop?.();
    };
    // `open` only reads values that do not change while the sheet is open.
  }, [phase, device]);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    setNotFound(false);
    void open(code);
  };

  const hint =
    phase === 'denied'
      ? 'Camera access is off. Allow it in the browser, or paste the code below.'
      : phase === 'unavailable'
        ? 'No camera could be started. Paste the code below.'
        : phase === 'unsupported'
          ? 'This browser cannot scan. Paste the code below.'
          : 'Point the camera at the QR label.';

  return (
    <Sheet title="Scan QR" onClose={onClose}>
      <div className={styles.scan} data-testid="qr-scan" data-phase={phase}>
        {phase === 'scanning' ? <video ref={video} className={styles.scanVideo} muted playsInline aria-label="Camera" /> : null}
        <p>{hint}</p>
        <form onSubmit={submit} className={styles.scan}>
          <label className={styles.field}>
            Code
            <input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off" />
          </label>
          <button type="submit" className={styles.secondary}>
            Open
          </button>
        </form>
        {notFound ? <p role="alert">That code is not an asset in this household.</p> : null}
      </div>
    </Sheet>
  );
}
