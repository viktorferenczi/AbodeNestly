// Quantity text <-> number, shared by the Stepper and the item sheets.

export type QtyParse = { ok: true; value: number | null } | { ok: false };

/** Blank is "no quantity". Otherwise a number above 0 with at most 3 decimals; a comma works as the decimal mark. */
export function parseQuantity(text: string): QtyParse {
  const t = text.trim();
  if (t === '') return { ok: true, value: null };
  if (!/^\d+([.,]\d{1,3})?$/.test(t)) return { ok: false };
  const value = Number(t.replace(',', '.'));
  return value > 0 ? { ok: true, value } : { ok: false };
}

/** Quantities carry at most 3 decimals; rounding after arithmetic keeps float drift (1.3 - 1 = 0.30000000000000004) out of storage. */
export const round3 = (n: number): number => Math.round(n * 1000) / 1000;

/** The text a quantity is shown as in the field (no float noise, no trailing zeros). */
export const quantityText = (q: number | null): string => (q == null ? '' : String(round3(q)));

/** Stepper arithmetic on the field text: + on empty gives 1, − below 1 clears. Unparseable text stays as it is.
 *  `allowZero` (the low-stock threshold) treats "0" as a value: + gives "1", − from "1" gives "0", − from "0" clears. */
export function stepQuantity(text: string, dir: 1 | -1, opts: { allowZero?: boolean } = {}): string {
  const t = text.trim();
  const zero = opts.allowZero && /^0+([.,]0{1,3})?$/.test(t);
  const parsed = zero ? ({ ok: true, value: 0 } as const) : parseQuantity(text);
  if (!parsed.ok) return text;
  const current = parsed.value;
  if (dir === 1) return quantityText((current ?? 0) + 1);
  if (current == null) return '';
  // With zero allowed (a stored threshold of 0 is real), − walks down to "0" and only a second − clears.
  if (opts.allowZero) return current === 0 ? '' : quantityText(Math.max(current - 1, 0));
  return current - 1 <= 0 ? '' : quantityText(current - 1);
}
