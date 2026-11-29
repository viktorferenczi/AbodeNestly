import { quantityLabel } from './Items.ts';
import styles from './Pantry.module.css';

type Props = {
  name: string;
  quantity: number;
  unit: string | null;
  onMinus: () => void;
  onPlus: () => void;
};

// DESIGN D1 row stepper: a compact − quantity + inside the row, not a text field (that is the D2 Stepper's job).
export function PantryQuantityStepper({ name, quantity, unit, onMinus, onPlus }: Props) {
  return (
    <div className={styles.rowStepper}>
      <button type="button" aria-label={`Use one ${name}`} disabled={quantity <= 0} onClick={onMinus}>
        −
      </button>
      {/* The server does not clamp (#571), so a negative quantity is shown as 0. */}
      <span aria-live="polite" className={styles.rowQty}>
        {quantityLabel(Math.max(0, quantity), unit)}
      </span>
      <button type="button" aria-label={`Add one ${name}`} onClick={onPlus}>
        +
      </button>
    </div>
  );
}
