import type { UnitConversion } from '@abodenestly/contract';
import type { AuthClient, Result } from '../core/auth/authClient.ts';
import type { HouseholdDb } from '../sync/db.ts';

export type ConversionRowModel = { key: string; from: string; to: string; factor: number; label: string };
export type ConversionProblem = 'from' | 'to' | 'same' | 'factor';
export type Figure = { quantity: number; unit: string };

/** Units match ignoring case and surrounding space, so "KG" and "kg " are one unit. */
export const unitKey = (unit: string) => unit.trim().toLocaleLowerCase();

const plain = new Intl.NumberFormat('en-US', { maximumFractionDigits: 6, useGrouping: false });
export const formatFactor = (n: number) => plain.format(n);

/** "1 kg = 1000 g" */
export const conversionLabel = (c: Pick<UnitConversion, 'from_unit' | 'to_unit' | 'factor'>) =>
  `1 ${c.from_unit} = ${formatFactor(c.factor)} ${c.to_unit}`;

/** Conversions by from-unit then to-unit, ignoring case. */
export function conversionRows(rows: readonly UnitConversion[]): ConversionRowModel[] {
  const cmp = (a: string, b: string) => a.localeCompare(b, undefined, { sensitivity: 'base' });
  return [...rows]
    .sort((a, b) => cmp(a.from_unit, b.from_unit) || cmp(a.to_unit, b.to_unit))
    .map((c) => ({ key: `${c.from_unit}\u0000${c.to_unit}`, from: c.from_unit, to: c.to_unit, factor: c.factor, label: conversionLabel(c) }));
}

/** DESIGN D4 `defaults-only`: no conversion has been added, so the screen hints at adding one. */
export const isDefaultsOnly = (rows: readonly UnitConversion[]) => rows.length === 0;

/** A positive, finite number; a comma is accepted as the decimal mark. Empty is `'empty'`, anything else bad is `'invalid'`. */
export function parseFactor(text: string): number | 'empty' | 'invalid' {
  const t = text.trim().replace(',', '.');
  if (t === '') return 'empty';
  if (!/^(\d+\.?\d*|\.\d+)$/.test(t)) return 'invalid';
  const n = Number(t);
  return Number.isFinite(n) && n > 0 ? n : 'invalid';
}

export function validateConversion(from: string, to: string, factor: number | 'empty' | 'invalid'): ConversionProblem | null {
  if (unitKey(from) === '') return 'from';
  if (unitKey(to) === '') return 'to';
  if (unitKey(from) === unitKey(to)) return 'same';
  return typeof factor === 'number' ? null : 'factor';
}

/**
 * The same amount in the other units the household knows (PANT-13 AC3). A row "1 kg = 1000 g" turns kg into g by its
 * factor and g into kg by its inverse. One figure per unit, the first row wins; the item's own unit is never repeated.
 */
export function convertedFigures(quantity: number, unit: string | null, rows: readonly UnitConversion[]): Figure[] {
  if (unit == null || unitKey(unit) === '') return [];
  const own = unitKey(unit);
  const seen = new Set<string>([own]);
  const out: Figure[] = [];
  for (const c of conversionRows(rows)) {
    const direct = unitKey(c.from) === own;
    const reverse = unitKey(c.to) === own;
    if (!direct && !reverse) continue;
    const other = direct ? c.to : c.from;
    if (seen.has(unitKey(other))) continue;
    seen.add(unitKey(other));
    out.push({ quantity: direct ? quantity * c.factor : quantity / c.factor, unit: other });
  }
  return out;
}

/** "= 1.5 kg" */
export const figureLabel = (f: Figure) => `= ${new Intl.NumberFormat(undefined, { maximumFractionDigits: 3 }).format(f.quantity)} ${f.unit}`;

/**
 * Writes one conversion straight to the server (SPEC §7: the table has no id, so /sync cannot carry it) and, once
 * that succeeds, to the local table so the screen updates at once. A failure writes nothing locally.
 */
export async function saveConversion(
  db: HouseholdDb,
  client: Pick<AuthClient, 'upsertUnitConversion'>,
  input: { householdId: string; from: string; to: string; factor: number },
): Promise<Result<void>> {
  const row: UnitConversion = { household_id: input.householdId, from_unit: input.from.trim(), to_unit: input.to.trim(), factor: input.factor };
  const res = await client.upsertUnitConversion(row);
  if (res.ok) await db.unit_conversion.put(row);
  return res;
}
