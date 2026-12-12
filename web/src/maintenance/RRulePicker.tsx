import { PRESETS, UNITS, formRule, shortDay, stepDate, type Freq, type PresetKey, type TaskForm } from './Tasks.ts';
import styles from './Tasks.module.css';

type Value = Pick<TaskForm, 'preset' | 'interval' | 'unit' | 'nextDue'>;

/** DESIGN A6 RRulePicker: the presets and Custom (interval + unit), with "Next: 12 Mar 2027" beneath. */
export function RRulePicker({ value, today, onChange }: { value: Value; today: string; onChange: (patch: Partial<Value>) => void }) {
  const rule = formRule(value);
  // The first due date follows the schedule until the person types their own: one period ahead of today is the default.
  const change = (patch: Partial<Value>) => {
    const next = formRule({ ...value, ...patch });
    const untouched = rule != null && value.nextDue === stepDate(today, rule);
    onChange({ ...patch, ...(untouched && next ? { nextDue: stepDate(today, next) } : {}) });
  };
  return (
    <fieldset className={styles.picker}>
      <legend>Repeats</legend>
      <div className={styles.chips} role="radiogroup" aria-label="Repeats">
        {([...(Object.keys(PRESETS) as (keyof typeof PRESETS)[]), 'custom', 'oneoff'] as PresetKey[]).map((key) => (
          <label key={key} className={value.preset === key ? styles.chipOn : styles.chip}>
            <input
              type="radio"
              name="preset"
              className={styles.radio}
              checked={value.preset === key}
              onChange={() => change({ preset: key })}
            />
            {key === 'custom' ? 'Custom' : key === 'oneoff' ? 'One-off' : PRESETS[key].label}
          </label>
        ))}
      </div>
      {value.preset === 'custom' ? (
        <div className={styles.custom}>
          <label className={styles.field}>
            Every
            <input value={value.interval} onChange={(e) => change({ interval: e.target.value })} inputMode="numeric" autoComplete="off" />
          </label>
          <label className={styles.field}>
            Unit
            <select value={value.unit} onChange={(e) => change({ unit: e.target.value as Freq })}>
              {UNITS.map((u) => (
                <option key={u.freq} value={u.freq}>
                  {u.label}
                </option>
              ))}
            </select>
          </label>
        </div>
      ) : null}
      {rule && value.nextDue ? <p className={styles.fact}>Next: {shortDay(value.nextDue, today)}</p> : null}
    </fieldset>
  );
}
