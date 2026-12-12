import { describe, expect, it, vi } from 'vitest';
import { FakeApiClient } from '../core/api/FakeApiClient.ts';
import { exportLog, pdfFileName, savePdf, yearRange } from './ExportPdf.ts';

const pdf = () => new Blob(['%PDF-1.4 x'], { type: 'application/pdf' });

describe('MAINT-13: export the log as a PDF', () => {
  it('AC3 offline does not call the endpoint', async () => {
    const api = new FakeApiClient();
    const save = vi.fn();
    expect(await exportLog({ api, online: () => false, save }, 'h1')).toEqual({ status: 'offline' });
    expect(api.exportPdfCalls).toEqual([]);
    expect(save).not.toHaveBeenCalled();
  });

  it('AC1 online the file is requested for the range and handed to the platform', async () => {
    const api = new FakeApiClient();
    api.exportPdfResult = { ok: true, value: pdf() };
    const save = vi.fn(() => Promise.resolve());
    expect(await exportLog({ api, online: () => true, save }, 'h1', yearRange(2026))).toEqual({ status: 'saved' });
    expect(api.exportPdfCalls).toEqual([{ householdId: 'h1', range: { from: '2026-01-01', to: '2026-12-31' } }]);
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ size: 10 }), 'maintenance-2026.pdf');
  });

  it('AC4 a failed request is an error, saves nothing and can be repeated', async () => {
    const api = new FakeApiClient();
    const save = vi.fn();
    expect(await exportLog({ api, online: () => true, save }, 'h1')).toEqual({ status: 'error', code: 'network' });
    api.exportPdfResult = { ok: false, error: { code: 'validation' } };
    expect(await exportLog({ api, online: () => true, save }, 'h1')).toEqual({ status: 'error', code: 'unknown' });
    expect(save).not.toHaveBeenCalled();
    api.exportPdfResult = { ok: true, value: pdf() };
    expect(await exportLog({ api, online: () => true, save: () => Promise.resolve() }, 'h1')).toEqual({ status: 'saved' });
    expect(api.exportPdfCalls).toHaveLength(3);
  });

  it('a file the platform cannot save is an error', async () => {
    const api = new FakeApiClient();
    api.exportPdfResult = { ok: true, value: pdf() };
    expect(await exportLog({ api, online: () => true, save: () => Promise.reject(new Error('x')) }, 'h1')).toEqual({ status: 'error', code: 'unknown' });
  });

  it('names the file after the year, or the whole log', () => {
    expect(yearRange(null)).toEqual({});
    expect(pdfFileName(yearRange(2025))).toBe('maintenance-2025.pdf');
    expect(pdfFileName({})).toBe('maintenance-log.pdf');
  });

  it('AC1 shares the file where the browser can, and downloads it otherwise', async () => {
    const share = vi.fn(() => Promise.resolve());
    Object.defineProperty(navigator, 'canShare', { value: () => true, configurable: true });
    Object.defineProperty(navigator, 'share', { value: share, configurable: true });
    await savePdf(pdf(), 'a.pdf');
    expect(share).toHaveBeenCalledTimes(1);

    Object.defineProperty(navigator, 'canShare', { value: () => false, configurable: true });
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    await savePdf(pdf(), 'a.pdf');
    expect(click).toHaveBeenCalledTimes(1);
    click.mockRestore();
    delete (navigator as unknown as Record<string, unknown>).canShare;
    delete (navigator as unknown as Record<string, unknown>).share;
  });
});
