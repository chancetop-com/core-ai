import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import ChatImagePreview, { COMPACT_IMAGE_CLASS, INLINE_IMAGE_CLASS, THUMBNAIL_IMAGE_CLASS } from './ChatImagePreview';

describe('ChatImagePreview', () => {
  it('applies inline, compact, and thumbnail sizing variants', () => {
    const { rerender } = render(<ChatImagePreview src="https://example.test/a.png" alt="Inline" />);
    expect(screen.getByAltText('Inline').className).toBe(INLINE_IMAGE_CLASS);

    rerender(<ChatImagePreview src="https://example.test/b.png" alt="Compact" variant="compact" />);
    expect(screen.getByAltText('Compact').className).toBe(COMPACT_IMAGE_CLASS);

    rerender(<ChatImagePreview src="https://example.test/c.png" alt="Thumb" variant="thumbnail" />);
    expect(screen.getByAltText('Thumb').className).toBe(THUMBNAIL_IMAGE_CLASS);
  });

  it('opens the lightbox via native button trigger and restores focus when closed', () => {
    render(<ChatImagePreview src="https://example.test/chart.png" alt="Chart" />);

    const trigger = screen.getByRole('button', { name: 'Enlarge image: Chart' });
    const focusSpy = vi.spyOn(trigger, 'focus');

    fireEvent.click(trigger);
    expect(screen.getByRole('dialog', { name: 'Chart' })).toBeTruthy();

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(focusSpy).toHaveBeenCalledWith({ preventScroll: true });
  });

  it('shows an error fallback with retry when image loading fails', () => {
    render(<ChatImagePreview src="https://example.test/broken.png" alt="Broken chart" />);

    fireEvent.error(screen.getByAltText('Broken chart'));
    expect(screen.getByText(/Failed to load image \(Broken chart\)/)).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
    expect(screen.getByAltText('Broken chart')).toBeTruthy();
  });

  it('hides floating edit button on tiny icon images', () => {
    render(<ChatImagePreview src="https://example.test/icon.png" alt="Tiny icon" onEdit={vi.fn()} />);

    const img = screen.getByAltText('Tiny icon');
    Object.defineProperty(img, 'naturalWidth', { value: 32, configurable: true });
    Object.defineProperty(img, 'naturalHeight', { value: 32, configurable: true });
    fireEvent.load(img);

    expect(screen.queryByTitle('圈选编辑')).toBeNull();
  });
});
