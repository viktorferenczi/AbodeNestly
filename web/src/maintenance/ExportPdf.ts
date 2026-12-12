import type { ApiClient } from '../core/api/apiClient.ts';

export type ExportRange = { from?: string; to?: string };

export type ExportOutcome =
  | { status: 'saved' }
  /** No network: the endpoint is never called (DESIGN E6). */
  | { status: 'offline' }
  | { status: 'error'; code: 'network' | 'forbidden' | 'module_disabled' | 'unknown' };

export type ExportDeps = {
  api: Pick<ApiClient, 'exportMaintenancePdf'>;
  online: () => boolean;
  /** Hands the file to the platform: the share sheet where there is one, a download otherwise. */
  save: (file: Blob, fileName: string) => Promise<void>;
};

/** The year of a log filter as the `from`/`to` of the export; no year means the whole log. */
export const yearRange = (year: number | null): ExportRange => (year == null ? {} : { from: `${year}-01-01`, to: `${year}-12-31` });

export const pdfFileName = (range: ExportRange): string => (range.from && range.from.slice(0, 4) === range.to?.slice(0, 4) ? `maintenance-${range.from.slice(0, 4)}.pdf` : 'maintenance-log.pdf');

/** A shared file where the browser can share files, otherwise a plain download. */
export async function savePdf(file: Blob, fileName: string): Promise<void> {
  const pdf = new File([file], fileName, { type: 'application/pdf' });
  if (typeof navigator.canShare === 'function' && navigator.canShare({ files: [pdf] })) {
    try {
      await navigator.share({ files: [pdf], title: fileName });
      return;
    } catch (e) {
      // A cancelled share sheet is not a failure; anything else falls through to a download.
      if (e instanceof DOMException && e.name === 'AbortError') return;
    }
  }
  const url = URL.createObjectURL(pdf);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}

/** AC1 to AC4: request the PDF and save it, or say why not. Nothing local changes either way. */
export async function exportLog(deps: ExportDeps, householdId: string, range: ExportRange = {}): Promise<ExportOutcome> {
  if (!deps.online()) return { status: 'offline' };
  const result = await deps.api.exportMaintenancePdf(householdId, range);
  if (!result.ok) {
    const code = result.error.code;
    return { status: 'error', code: code === 'network' || code === 'forbidden' || code === 'module_disabled' ? code : 'unknown' };
  }
  try {
    await deps.save(result.value, pdfFileName(range));
  } catch {
    return { status: 'error', code: 'unknown' };
  }
  return { status: 'saved' };
}
