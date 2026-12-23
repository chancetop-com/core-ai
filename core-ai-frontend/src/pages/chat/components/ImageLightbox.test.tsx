import { createRef } from 'react';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import ImageLightbox from './ImageLightbox';

describe('ImageLightbox', () => {
  it('supports fit zoom, fit-width and actual-size scrollable modes, and keyboard shortcuts', () => {
    const onClose = vi.fn();
    render(
      <ImageLightbox
        src="https://example.test/long-menu.png"
        alt="Long menu"
        naturalSize={{ width: 1080, height: 6000 }}
        onClose={onClose}
      />,
    );

    const dialog = screen.getByRole('dialog', { name: 'Long menu' });
    expect(within(dialog).getByText('1080 × 6000')).toBeTruthy();
    expect(document.body.style.overflow).toBe('hidden');

    const img = within(dialog).getByAltText('Long menu');
    expect(img.getAttribute('data-view-mode')).toBe('fit');
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('100%');

    fireEvent.click(within(dialog).getByRole('button', { name: 'Zoom in' }));
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('125%');

    fireEvent.doubleClick(img);
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('100%');

    fireEvent.doubleClick(img);
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('200%');

    fireEvent.click(within(dialog).getByRole('button', { name: 'Fit to width' }));
    expect(within(dialog).getByAltText('Long menu').getAttribute('data-view-mode')).toBe('fit-width');

    fireEvent.click(within(dialog).getByRole('button', { name: 'Actual size' }));
    expect(within(dialog).getByAltText('Long menu').getAttribute('data-view-mode')).toBe('actual');

    fireEvent.keyDown(window, { key: '0' });
    expect(within(dialog).getByAltText('Long menu').getAttribute('data-view-mode')).toBe('fit');
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('100%');

    fireEvent.keyDown(window, { key: '1' });
    expect(within(dialog).getByAltText('Long menu').getAttribute('data-view-mode')).toBe('actual');

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('closes lightbox before triggering edit, hides edit when omitted, and restores focus and body overflow on unmount', () => {
    const triggerRef = createRef<HTMLButtonElement>();
    const onClose = vi.fn();
    const onEdit = vi.fn();

    const { rerender } = render(
      <>
        <button ref={triggerRef} type="button">Trigger</button>
        <ImageLightbox
          src="blob:preview"
          alt="Preview"
          returnFocusTo={triggerRef}
          onClose={onClose}
        />
      </>,
    );

    expect(screen.queryByRole('button', { name: /圈选编辑/ })).toBeNull();

    rerender(
      <>
        <button ref={triggerRef} type="button">Trigger</button>
        <ImageLightbox
          src="blob:preview"
          alt="Preview"
          returnFocusTo={triggerRef}
          onEdit={onEdit}
          onClose={onClose}
        />
      </>,
    );

    fireEvent.click(screen.getByRole('button', { name: /圈选编辑/ }));
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(onEdit).toHaveBeenCalledTimes(1);

    const triggerEl = triggerRef.current!;
    const focusSpy = vi.spyOn(triggerEl, 'focus');
    rerender(<button ref={triggerRef} type="button">Trigger</button>);
    expect(focusSpy).toHaveBeenCalledWith({ preventScroll: true });
    expect(document.body.style.overflow).toBe('');
  });
});
