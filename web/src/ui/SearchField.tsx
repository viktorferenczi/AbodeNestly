import type { KeyboardEvent } from 'react';
import styles from './SearchField.module.css';

// DESIGN A-table: the field only holds the typed text; the screen debounces it (150 ms) and filters local rows.
export function SearchField({
  value,
  onChange,
  label = 'Search',
  placeholder,
}: {
  value: string;
  onChange: (value: string) => void;
  label?: string;
  placeholder?: string;
}) {
  const onKey = (e: KeyboardEvent) => {
    if (e.key === 'Escape' && value) {
      e.preventDefault();
      onChange('');
    }
  };
  return (
    <div className={styles.wrap}>
      <input
        className={styles.field}
        type="search"
        aria-label={label}
        placeholder={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        onKeyDown={onKey}
      />
      {value ? (
        <button type="button" className={styles.clear} aria-label="Clear search" onClick={() => onChange('')}>
          ×
        </button>
      ) : null}
    </div>
  );
}
