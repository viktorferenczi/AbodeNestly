import qrcode from 'qrcode-generator';
import type { Asset } from '@abodenestly/contract';

/** SPEC §4 MAINT-14 does not say what the code holds; the proposed default is the asset id, which the app resolves on its own device. */
export const qrPayload = (asset: Pick<Asset, 'id'>): string => asset.id;

const UUID = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;

/** The asset id a scan names: the bare id, or a link whose path ends in `/maintenance/assets/<id>`. Anything else is null. */
export function assetIdFromScan(raw: string): string | null {
  const text = raw.trim();
  if (UUID.test(text) && text.length === 36) return text.toLowerCase();
  const m = /\/maintenance\/assets\/([0-9a-f-]{36})\/?(?:[?#].*)?$/i.exec(text);
  return m?.[1] && UUID.test(m[1]) ? m[1].toLowerCase() : null;
}

/** The QR modules for a payload, `true` where dark. Pure JS, so it works offline. */
export function qrMatrix(payload: string): boolean[][] {
  const qr = qrcode(0, 'M');
  qr.addData(payload);
  qr.make();
  const n = qr.getModuleCount();
  return Array.from({ length: n }, (_, r) => Array.from({ length: n }, (_, c) => qr.isDark(r, c)));
}

/** One SVG path covering every dark module, so the code is a single element. */
export function qrPath(matrix: boolean[][], margin = 4): { d: string; size: number } {
  let d = '';
  matrix.forEach((row, r) =>
    row.forEach((dark, c) => {
      if (dark) d += `M${c + margin} ${r + margin}h1v1h-1z`;
    }),
  );
  return { d, size: matrix.length + margin * 2 };
}

const esc = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

/** The label as a standalone SVG (code above the asset name), for saving as an image. */
export function labelSvg(payload: string, name: string): string {
  const { d, size } = qrPath(qrMatrix(payload));
  const w = 400;
  const scale = w / size;
  const h = w + 70;
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">` +
    `<rect width="${w}" height="${h}" fill="#fff"/>` +
    `<g transform="scale(${scale})"><path d="${d}" fill="#000"/></g>` +
    `<text x="${w / 2}" y="${w + 40}" text-anchor="middle" font-family="sans-serif" font-size="28" fill="#000">${esc(name)}</text>` +
    `</svg>`
  );
}

export const labelFileName = (name: string): string => `${name.trim().replace(/[^\p{L}\p{N}]+/gu, '-').replace(/^-|-$/g, '') || 'asset'}-qr.png`;

/** Draws the SVG on a canvas and downloads it as a PNG. Rejects when the browser cannot render it. */
export async function saveLabelPng(svg: string, fileName: string): Promise<void> {
  const url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml' }));
  try {
    const img = new Image();
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve();
      img.onerror = () => reject(new Error('label image failed'));
      img.src = url;
    });
    const canvas = document.createElement('canvas');
    canvas.width = img.naturalWidth || 400;
    canvas.height = img.naturalHeight || 470;
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('no canvas');
    ctx.drawImage(img, 0, 0);
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'));
    if (!blob) throw new Error('no image');
    const pngUrl = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = pngUrl;
    a.download = fileName;
    a.click();
    setTimeout(() => URL.revokeObjectURL(pngUrl), 0);
  } finally {
    URL.revokeObjectURL(url);
  }
}
