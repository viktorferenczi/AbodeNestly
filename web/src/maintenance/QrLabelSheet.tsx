import { useState } from 'react';
import type { Asset } from '@abodenestly/contract';
import { Sheet } from '../ui/Sheet.tsx';
import { labelFileName, labelSvg, qrMatrix, qrPath, qrPayload, saveLabelPng } from './QrLabel.ts';
import './QrLabel.css';
import styles from './Assets.module.css';

type Props = {
  asset: Asset;
  onClose: () => void;
  /** Tests pass fakes; the app prints with the platform sheet and saves a PNG. */
  print?: () => void;
  save?: (svg: string, fileName: string) => Promise<void>;
};

function printLabel() {
  const body = document.body;
  body.classList.add('printing-label');
  window.addEventListener('afterprint', () => body.classList.remove('printing-label'), { once: true });
  window.print();
}

// DESIGN E10: the code large, the asset name, Print and Save image. Drawn on the device, so it works offline.
export function QrLabelSheet({ asset, onClose, print = printLabel, save = saveLabelPng }: Props) {
  const payload = qrPayload(asset);
  const { d, size } = qrPath(qrMatrix(payload));
  const [state, setState] = useState<'idle' | 'saving' | 'saved' | 'failed'>('idle');

  const saveImage = async () => {
    setState('saving');
    try {
      await save(labelSvg(payload, asset.name), labelFileName(asset.name));
      setState('saved');
    } catch {
      setState('failed');
    }
  };

  return (
    <Sheet title="QR label" onClose={onClose}>
      <div className={styles.label} data-print-label data-testid="qr-label">
        <svg className={styles.qr} viewBox={`0 0 ${size} ${size}`} role="img" aria-label={`QR code for ${asset.name}`} data-testid="qr-code" shapeRendering="crispEdges">
          <rect width={size} height={size} fill="#fff" />
          <path d={d} fill="#000" />
        </svg>
        <p className={styles.labelName}>{asset.name}</p>
      </div>
      <div className={styles.labelActions}>
        <button type="button" className={styles.primary} onClick={print}>
          Print
        </button>
        <button type="button" className={styles.secondary} onClick={() => void saveImage()} disabled={state === 'saving'}>
          Save image
        </button>
      </div>
      <p aria-live="polite" data-testid="qr-status">
        {state === 'saved' ? 'Image saved.' : state === 'failed' ? 'Could not save the image. Try Print instead.' : ''}
      </p>
    </Sheet>
  );
}
