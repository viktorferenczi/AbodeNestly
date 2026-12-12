// A minimal text-only PDF writer (PDF 1.4, built-in Helvetica), enough for a printable list. It exists so the export
// needs no PDF dependency (AGENTS.md §2). Text is Latin-1: a character outside it prints as "?".

const PAGE_W = 595;
const PAGE_H = 842;
const MARGIN = 50;
const LINE = 14;
const SIZE = 10;
const TITLE_SIZE = 16;
// Helvetica 10pt averages about 5pt a character, so this fits the 495pt text width with room to spare.
export const MAX_COLS = 92;
const LINES_PER_PAGE = Math.floor((PAGE_H - 2 * MARGIN) / LINE);

export type PdfLine = { text: string; bold?: boolean; title?: boolean };

// One printable line: control characters become spaces, anything beyond Latin-1 becomes "?", and the PDF string
// specials are escaped.
export function escapePdfText(s: string): string {
  let out = '';
  for (const ch of s) {
    const c = ch.codePointAt(0) ?? 63;
    if (c < 32 || c === 127) out += ' ';
    else if (c > 255) out += '?';
    else if (ch === '\\' || ch === '(' || ch === ')') out += `\\${ch}`;
    else out += ch;
  }
  return out;
}

// Breaks a long line at spaces (or hard at the limit when a word is longer), keeping an indent on continuation lines.
export function wrap(text: string, max = MAX_COLS, indent = '    '): string[] {
  const out: string[] = [];
  let rest = text.replace(/\s+/g, ' ').trim();
  let prefix = '';
  while (prefix.length + rest.length > max) {
    const room = max - prefix.length;
    let cut = rest.lastIndexOf(' ', room);
    if (cut <= 0) cut = room;
    out.push(prefix + rest.slice(0, cut).trimEnd());
    rest = rest.slice(cut).trimStart();
    prefix = indent;
  }
  out.push(prefix + rest);
  return out;
}

export function buildPdf(lines: PdfLine[]): Buffer {
  const pages: PdfLine[][] = [];
  for (let i = 0; i < lines.length; i += LINES_PER_PAGE) pages.push(lines.slice(i, i + LINES_PER_PAGE));
  if (pages.length === 0) pages.push([]);

  // Object numbers: 1 catalog, 2 page tree, 3 regular font, 4 bold font, then a page and its content stream per page.
  const objects: string[] = [];
  const pageObj = (i: number) => 5 + i * 2;
  objects[1] = '<< /Type /Catalog /Pages 2 0 R >>';
  objects[2] = `<< /Type /Pages /Kids [${pages.map((_, i) => `${pageObj(i)} 0 R`).join(' ')}] /Count ${pages.length} >>`;
  objects[3] = '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>';
  objects[4] = '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>';
  pages.forEach((page, i) => {
    let y = PAGE_H - MARGIN - SIZE;
    const ops = page.map((l) => {
      const size = l.title ? TITLE_SIZE : SIZE;
      const op = `BT /${l.bold || l.title ? 'F2' : 'F1'} ${size} Tf ${MARGIN} ${y} Td (${escapePdfText(l.text)}) Tj ET`;
      y -= l.title ? LINE + 6 : LINE;
      return op;
    });
    const stream = ops.join('\n');
    objects[pageObj(i)] =
      `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${PAGE_W} ${PAGE_H}] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents ${pageObj(i) + 1} 0 R >>`;
    objects[pageObj(i) + 1] = `<< /Length ${Buffer.byteLength(stream, 'latin1')} >>\nstream\n${stream}\nendstream`;
  });

  let body = '%PDF-1.4\n';
  const offsets: number[] = [];
  for (let n = 1; n < objects.length; n++) {
    offsets[n] = Buffer.byteLength(body, 'latin1');
    body += `${n} 0 obj\n${objects[n]}\nendobj\n`;
  }
  const xref = Buffer.byteLength(body, 'latin1');
  body += `xref\n0 ${objects.length}\n0000000000 65535 f \n`;
  for (let n = 1; n < objects.length; n++) body += `${String(offsets[n]).padStart(10, '0')} 00000 n \n`;
  body += `trailer\n<< /Size ${objects.length} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
  return Buffer.from(body, 'latin1');
}
