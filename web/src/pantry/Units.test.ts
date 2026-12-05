import type { UnitConversion } from '@abodenestly/contract';
import { describe, expect, it } from 'vitest';
import { conversionLabel, conversionRows, convertedFigures, figureLabel, formatFactor, parseFactor, validateConversion } from './Units.ts';

const row = (from_unit: string, to_unit: string, factor: number): UnitConversion => ({ household_id: 'h1', from_unit, to_unit, factor });
const KG_G = row('kg', 'g', 1000);

describe('PANT-13: unit conversions', () => {
  it('AC2 a row reads "1 kg = 1000 g", with no thousands separator and no float noise', () => {
    expect(conversionLabel(KG_G)).toBe('1 kg = 1000 g');
    expect(conversionLabel(row('g', 'kg', 0.001))).toBe('1 g = 0.001 kg');
    expect(formatFactor(0.1 + 0.2)).toBe('0.3');
  });

  it('AC3 an item stored in g also renders 1 kg when kg = 1000 g exists', () => {
    expect(convertedFigures(1000, 'g', [KG_G])).toEqual([{ quantity: 1, unit: 'kg' }]);
    expect(figureLabel({ quantity: 1, unit: 'kg' })).toBe('= 1 kg');
  });

  it('AC3 the other direction multiplies, and units match ignoring case and space', () => {
    expect(convertedFigures(1.5, ' KG ', [KG_G])).toEqual([{ quantity: 1500, unit: 'g' }]);
  });

  it('AC1 with no conversions, or an item with no unit, nothing is added to the quantity', () => {
    expect(convertedFigures(1000, 'g', [])).toEqual([]);
    expect(convertedFigures(1000, null, [KG_G])).toEqual([]);
    expect(convertedFigures(1000, 'ml', [KG_G])).toEqual([]);
  });

  it('shows one figure per other unit, the first row in list order winning', () => {
    const rows = [row('g', 'oz', 0.035), row('kg', 'g', 1000), row('lb', 'g', 453.6), row('g', 'kg', 0.001)];
    expect(convertedFigures(100, 'g', rows).map((f) => f.unit)).toEqual(['kg', 'oz', 'lb']);
  });

  it('lists conversions by from-unit then to-unit, ignoring case', () => {
    expect(conversionRows([row('l', 'ml', 1000), row('G', 'kg', 0.001), row('g', 'oz', 0.035)]).map((r) => r.label)).toEqual([
      '1 G = 0.001 kg',
      '1 g = 0.035 oz',
      '1 l = 1000 ml',
    ]);
  });

  it('parses a factor: comma decimal accepted, zero, negative, NaN and text rejected', () => {
    expect(parseFactor('1000')).toBe(1000);
    expect(parseFactor(' 0,001 ')).toBe(0.001);
    expect(parseFactor('')).toBe('empty');
    for (const bad of ['0', '-1', 'NaN', 'abc', '1e3', '1.2.3', 'Infinity']) expect(parseFactor(bad)).toBe('invalid');
  });

  it('validates the pair: blank units, the same unit twice (ignoring case) and a bad factor', () => {
    expect(validateConversion('kg', 'g', 1000)).toBeNull();
    expect(validateConversion(' ', 'g', 1000)).toBe('from');
    expect(validateConversion('kg', '', 1000)).toBe('to');
    expect(validateConversion('kg', 'KG', 1000)).toBe('same');
    expect(validateConversion('kg', 'g', 'invalid')).toBe('factor');
    expect(validateConversion('kg', 'g', 'empty')).toBe('factor');
  });
});
