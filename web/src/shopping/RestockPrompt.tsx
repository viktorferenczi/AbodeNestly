import { Sheet } from '../ui/Sheet.tsx';

// SHOP-16 / DESIGN C2: asked when a pantry-sourced item is checked off. Closing the sheet counts as No.
export function RestockPrompt({ name, onAnswer }: { name: string; onAnswer: (answer: 'yes' | 'no') => void }) {
  return (
    <Sheet
      title="Restock pantry?"
      onClose={() => onAnswer('no')}
      footer={
        <>
          <button type="button" onClick={() => onAnswer('no')}>
            No
          </button>
          <button type="button" onClick={() => onAnswer('yes')}>
            Yes
          </button>
        </>
      }
    >
      <p>Add {name} to your pantry stock?</p>
    </Sheet>
  );
}
