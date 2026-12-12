import { describe, expect, it } from 'vitest';
import { assetIdFromScan, labelFileName, labelSvg, qrMatrix, qrPath, qrPayload } from './QrLabel.ts';

const ID = '3f2b8c1e-5a47-4d0e-9b6a-1c2d3e4f5a6b';

describe('MAINT-14: QR labels', () => {
  it('AC4 the payload of the code resolves to the asset id', () => {
    expect(qrPayload({ id: ID })).toBe(ID);
    expect(assetIdFromScan(qrPayload({ id: ID }))).toBe(ID);
  });

  it('AC4 a link to the asset resolves too, and anything else does not', () => {
    expect(assetIdFromScan(`https://app.example/maintenance/assets/${ID}`)).toBe(ID);
    expect(assetIdFromScan(`  ${ID.toUpperCase()}  `)).toBe(ID);
    expect(assetIdFromScan('https://example.com/other')).toBeNull();
    expect(assetIdFromScan('12345678')).toBeNull();
    expect(assetIdFromScan('')).toBeNull();
  });

  it('draws a square code with dark modules, the same every time', () => {
    const a = qrMatrix(ID);
    expect(a.length).toBeGreaterThanOrEqual(21);
    expect(a.every((row) => row.length === a.length)).toBe(true);
    expect(a.flat().some(Boolean)).toBe(true);
    expect(qrMatrix(ID)).toEqual(a);
    expect(qrMatrix('other')).not.toEqual(a);
    const { d, size } = qrPath(a);
    expect(size).toBe(a.length + 8);
    expect(d.startsWith('M')).toBe(true);
  });

  it('the saved label carries the asset name, escaped', () => {
    const svg = labelSvg(ID, 'Boiler <1> & "Co"');
    expect(svg).toContain('Boiler &lt;1&gt; &amp; &quot;Co&quot;');
    expect(svg.startsWith('<svg')).toBe(true);
    expect(labelFileName('Boiler (cellar)')).toBe('Boiler-cellar-qr.png');
    expect(labelFileName('???')).toBe('asset-qr.png');
  });
});
