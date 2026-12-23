import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import AuthedImage, { DEFAULT_INLINE_IMAGE_CLASS } from './AuthedImage';

describe('shared images', () => {
  it('fetches a shared image anonymously and never offers editing', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('image', { headers: { 'Content-Type': 'image/png' } })));
    const create = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:shared-image');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {});
    render(<AuthedImage src="/api/public/session-shares/token/files/image/content" alt="Shared image" readOnly />);
    await waitFor(() => expect(create).toHaveBeenCalled());
    expect(await screen.findByAltText('Shared image')).toBeTruthy();
    expect(fetch).toHaveBeenCalledWith('/api/public/session-shares/token/files/image/content', {
      credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer',
    });
    expect(screen.queryByTitle('圈选编辑')).toBeNull();
  });

  it('does not fetch a private or external image from shared content', async () => {
    const fetcher = vi.fn();
    vi.stubGlobal('fetch', fetcher);
    render(<AuthedImage src="/api/files/private/content" alt="Private" readOnly />);
    expect(await screen.findByText(/Image is not included in this share/)).toBeTruthy();
    expect(fetcher).not.toHaveBeenCalled();
  });
});

describe('inline preview and click-to-enlarge lightbox', () => {
  it('constrains inline chat images to a viewport-aware compact preview box by default', () => {
    render(<AuthedImage src="https://example.test/chart.png" alt="Sales chart" />);
    const image = screen.getByAltText('Sales chart');
    expect(image.className).toBe(DEFAULT_INLINE_IMAGE_CLASS);
    expect(image.className).toContain('max-w-[min(100%,360px)]');
    expect(image.className).toContain('max-h-[min(240px,32dvh)]');
    expect(image.className).toContain('cursor-zoom-in');
  });

  it('opens the lightbox on click and resets zoom state on reopen', () => {
    render(<AuthedImage src="https://example.test/diagram.png" alt="Architecture diagram" />);
    const inlineImage = screen.getByAltText('Architecture diagram');

    fireEvent.click(inlineImage);
    const dialog = screen.getByRole('dialog');
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('100%');

    fireEvent.click(within(dialog).getByRole('button', { name: 'Zoom in' }));
    expect(within(dialog).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('125%');

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog')).toBeNull();

    fireEvent.click(inlineImage);
    const reopened = screen.getByRole('dialog');
    expect(within(reopened).getByRole('button', { name: 'Reset zoom' }).textContent).toBe('100%');
  });

  it('offers retry when an authenticated image fetch fails', async () => {
    vi.stubGlobal('localStorage', { getItem: () => 'test-api-key' });
    const fetcher = vi.fn()
      .mockResolvedValueOnce(new Response('fail', { status: 500, statusText: 'Internal Server Error' }))
      .mockResolvedValueOnce(new Response('ok', { headers: { 'Content-Type': 'image/png' } }));
    vi.stubGlobal('fetch', fetcher);
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:retried');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {});

    render(<AuthedImage src="/api/files/f-1/content" alt="Chart" />);
    expect(await screen.findByText(/Failed to load image/)).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
    expect(await screen.findByAltText('Chart')).toBeTruthy();
    expect(fetcher).toHaveBeenCalledTimes(2);
  });
});
