import { useRef, useState, type PointerEvent, type ReactNode } from 'react';
import styles from './ListRow.module.css';

/** Horizontal drag, in px, that counts as a swipe. */
export const SWIPE_THRESHOLD = 80;

type ListRowProps = {
  title: string;
  subtitle?: string;
  /** Small secondary line, e.g. the last price. */
  caption?: string;
  /** Colours the caption (PANT-02 expiry); the text must still say it, colour alone is not enough. */
  captionTone?: 'warn' | 'danger';
  /** Small chip next to the title (e.g. the store). */
  chip?: string;
  /** Right-aligned text such as a quantity. */
  trailing?: string;
  /** Greyed out, e.g. a checked item. */
  muted?: boolean;
  onOpen: () => void;
  /** A checkbox before the title. A separate control, because a button cannot nest inside the open button. */
  check?: { checked: boolean; onToggle: () => void; label: string };
  /** Fired by a swipe left past the threshold. Keyboard users get the same action from `actions`. */
  onSwipeLeft?: () => void;
  /** Fired by a swipe right past the threshold. Like swipe left, it must also exist as a button in `actions`. */
  onSwipeRight?: () => void;
  /** Always-reachable buttons (DESIGN A6): the swipe action must also exist as a button. */
  actions?: ReactNode;
};

// DESIGN A6 ListRow. Swipe uses plain pointer events; no gesture library.
export function ListRow({ title, subtitle, caption, captionTone, chip, trailing, muted, onOpen, check, onSwipeLeft, onSwipeRight, actions }: ListRowProps) {
  const swipeable = Boolean(onSwipeLeft || onSwipeRight);
  const [dx, setDx] = useState(0);
  // The latest delta lives in a ref: pointerup can run before React commits the last pointermove's state.
  const latest = useRef(0);
  const start = useRef<number | null>(null);
  const dragged = useRef(false);

  const onDown = (e: PointerEvent) => {
    // A press on an action button (the quantity stepper) is a tap, not the start of a swipe.
    if ((e.target as HTMLElement).closest?.('[data-row-actions]')) return;
    start.current = e.clientX;
    latest.current = 0;
    dragged.current = false;
  };
  const onMove = (e: PointerEvent) => {
    if (start.current == null) return;
    const raw = e.clientX - start.current;
    // Only a direction that has a handler follows the finger.
    const delta = raw < 0 ? (onSwipeLeft ? raw : 0) : onSwipeRight ? raw : 0;
    if (Math.abs(delta) > 4 && !dragged.current) {
      dragged.current = true;
      // Capture only once it is a drag: capturing on pointerdown retargets the click to the row,
      // so a plain mouse click never reached the open button.
      e.currentTarget.setPointerCapture?.(e.pointerId);
    }
    latest.current = delta;
    setDx(delta);
  };
  const end = () => {
    if (start.current == null) return;
    start.current = null;
    const moved = latest.current;
    latest.current = 0;
    setDx(0);
    if (moved <= -SWIPE_THRESHOLD) onSwipeLeft?.();
    else if (moved >= SWIPE_THRESHOLD) onSwipeRight?.();
  };

  return (
    <li className={styles.row}>
      <div
        className={styles.surface}
        style={dx ? { transform: `translateX(${dx}px)` } : undefined}
        onPointerDown={swipeable ? onDown : undefined}
        onPointerMove={swipeable ? onMove : undefined}
        onPointerUp={end}
        onPointerCancel={end}
      >
        {check ? (
          <input type="checkbox" className={styles.check} checked={check.checked} aria-label={check.label} onChange={check.onToggle} />
        ) : null}
        <button
          type="button"
          className={[styles.main, muted ? styles.muted : '', check?.checked ? styles.struck : ''].filter(Boolean).join(' ')}
          onClick={() => {
            // A drag that ends over the button is not a tap.
            if (!dragged.current) onOpen();
            dragged.current = false;
          }}
        >
          <span className={styles.title}>{title}</span>
          {chip ? <span className={styles.chip}>{chip}</span> : null}
          {trailing ? <span className={styles.trailing}>{trailing}</span> : null}
          {subtitle ? <span className={styles.subtitle}>{subtitle}</span> : null}
          {caption ? <span className={[styles.subtitle, captionTone ? styles[captionTone] : ''].filter(Boolean).join(' ')}>{caption}</span> : null}
        </button>
        {actions ? <div className={styles.actions} data-row-actions>{actions}</div> : null}
      </div>
    </li>
  );
}
