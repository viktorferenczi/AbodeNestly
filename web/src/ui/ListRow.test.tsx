import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ListRow } from './ListRow.tsx';

afterEach(cleanup);

function swipe(el: HTMLElement, from: number, to: number) {
  fireEvent.pointerDown(el, { clientX: from });
  fireEvent.pointerMove(el, { clientX: to });
  fireEvent.pointerUp(el, { clientX: to });
}

describe('ListRow', () => {
  it('fires on a swipe past the threshold, not on a short one', () => {
    const onSwipeLeft = vi.fn();
    render(<ul><ListRow title="Groceries" onOpen={() => undefined} onSwipeLeft={onSwipeLeft} /></ul>);
    const surface = screen.getByRole('button', { name: /Groceries/ }).parentElement!;
    swipe(surface, 200, 150);
    expect(onSwipeLeft).not.toHaveBeenCalled();
    swipe(surface, 200, 100);
    expect(onSwipeLeft).toHaveBeenCalledTimes(1);
  });

  it('PANT-03: a swipe right past the threshold fires onSwipeRight, a short one does not, and swipe left is unchanged', () => {
    const onSwipeRight = vi.fn();
    const onSwipeLeft = vi.fn();
    render(<ul><ListRow title="Milk" onOpen={() => undefined} onSwipeLeft={onSwipeLeft} onSwipeRight={onSwipeRight} /></ul>);
    const surface = screen.getByRole('button', { name: /Milk/ }).parentElement!;
    swipe(surface, 100, 150);
    expect(onSwipeRight).not.toHaveBeenCalled();
    swipe(surface, 100, 200);
    expect(onSwipeRight).toHaveBeenCalledTimes(1);
    expect(onSwipeLeft).not.toHaveBeenCalled();
    swipe(surface, 200, 100);
    expect(onSwipeLeft).toHaveBeenCalledTimes(1);
    expect(onSwipeRight).toHaveBeenCalledTimes(1);
  });

  it('PANT-03: without onSwipeRight a swipe right does nothing (shopping rows)', () => {
    const onSwipeLeft = vi.fn();
    render(<ul><ListRow title="Milk" onOpen={() => undefined} onSwipeLeft={onSwipeLeft} /></ul>);
    swipe(screen.getByRole('button', { name: /Milk/ }).parentElement!, 100, 250);
    expect(onSwipeLeft).not.toHaveBeenCalled();
  });

  it('a tap opens, a drag does not', () => {
    const onOpen = vi.fn();
    render(<ul><ListRow title="Groceries" onOpen={onOpen} onSwipeLeft={() => undefined} /></ul>);
    const main = screen.getByRole('button', { name: /Groceries/ });
    fireEvent.click(main);
    expect(onOpen).toHaveBeenCalledTimes(1);
    swipe(main.parentElement!, 200, 190);
    fireEvent.click(main);
    expect(onOpen).toHaveBeenCalledTimes(1);
  });

  it('a mouse press and release on the open button still clicks it (no early pointer capture)', () => {
    render(<ul><ListRow title="Groceries" onOpen={() => undefined} onSwipeLeft={() => undefined} /></ul>);
    const surface = screen.getByRole('button', { name: /Groceries/ }).parentElement!;
    const capture = vi.fn();
    surface.setPointerCapture = capture;
    fireEvent.pointerDown(surface, { clientX: 100, pointerId: 1 });
    expect(capture).not.toHaveBeenCalled();
    fireEvent.pointerMove(surface, { clientX: 50, pointerId: 1 });
    expect(capture).toHaveBeenCalledTimes(1);
  });

  it('renders the action buttons it is given', () => {
    const onClick = vi.fn();
    render(<ul><ListRow title="Groceries" onOpen={() => undefined} actions={<button type="button" aria-label="Archive Groceries" onClick={onClick}>Archive</button>} /></ul>);
    fireEvent.click(screen.getByRole('button', { name: 'Archive Groceries' }));
    expect(onClick).toHaveBeenCalled();
  });

  it('shows trailing text', () => {
    render(<ul><ListRow title="Milk" trailing="2 l" subtitle="lactose free" onOpen={() => undefined} /></ul>);
    expect(screen.getByText('2 l')).toBeTruthy();
    expect(screen.getByText('lactose free')).toBeTruthy();
  });

  it('renders a checkbox that toggles without opening the row', () => {
    const onToggle = vi.fn();
    const onOpen = vi.fn();
    render(<ul><ListRow title="Milk" onOpen={onOpen} check={{ checked: false, onToggle, label: 'Check off Milk' }} /></ul>);
    fireEvent.click(screen.getByRole('checkbox', { name: 'Check off Milk' }));
    expect(onToggle).toHaveBeenCalledTimes(1);
    expect(onOpen).not.toHaveBeenCalled();
  });
});
