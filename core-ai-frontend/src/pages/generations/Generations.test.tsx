import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type MediaJob } from '../../api/client';
import { usePermission } from '../../api/permissions';
import Generations from './Generations';

vi.mock('../../api/client', () => ({ api: { mediaJobs: { list: vi.fn() } } }));
vi.mock('../../api/permissions', () => ({ usePermission: vi.fn() }));
vi.mock('../../components/ImageCanvasEditor', () => ({
  default: () => <div>Region editor</div>,
}));
vi.mock('../../components/VideoPlayer', () => ({
  default: ({ job }: { job: MediaJob }) => <div data-testid="player">{job.id}</div>,
}));

const jobs: MediaJob[] = [
  { id: 'one', mediaType: 'image', fileId: 'f1', state: 'completed', prompt: 'Sunlit ridge',
    inputs: [{ kind: 'media', modality: 'video', jobId: 'ref' }] },
  { id: 'two', mediaType: 'image', fileId: 'f2', state: 'completed', prompt: 'Winter lake',
    inputs: [{ kind: 'media', modality: 'audio', fileId: 'sound' }] },
  { id: 'three', mediaType: 'image', state: 'failed', prompt: 'Dark sky', error: 'Invalid dimensions' },
  { id: 'four', mediaType: 'video', state: 'completed', prompt: 'Flowing river', posterFileId: 'poster' },
];

const dialogPrototype = HTMLDialogElement.prototype;
const needsDialogMock = !dialogPrototype.showModal;
beforeAll(() => {
  if (!needsDialogMock) return;
  dialogPrototype.showModal = function () { this.open = true; };
  dialogPrototype.close = function () {
    this.open = false;
    this.dispatchEvent(new Event('close'));
  };
});

afterAll(() => {
  if (!needsDialogMock) return;
  Reflect.deleteProperty(dialogPrototype, 'showModal');
  Reflect.deleteProperty(dialogPrototype, 'close');
});

beforeEach(() => {
  vi.mocked(api.mediaJobs.list).mockClear().mockResolvedValue({ jobs, total: jobs.length });
  vi.mocked(usePermission).mockReturnValue(false);
});

function details() {
  return screen.getByRole('dialog', { name: 'Generation details' });
}

async function open(prompt = 'Sunlit ridge') {
  render(<Generations />);
  fireEvent.click(await screen.findByText(prompt));
  return details();
}

function original(fileId = 'f1') {
  const image = details().querySelector<HTMLImageElement>(`img[src="/api/files/${fileId}/content"]`);
  if (!image) throw new Error(`Missing original for ${fileId}`);
  return image;
}

function loadUntilDecode(image: HTMLImageElement) {
  let finish!: () => void;
  const pending = new Promise<void>(resolve => { finish = resolve; });
  image.decode = vi.fn(() => pending);
  fireEvent.load(image);
  expect(image.decode).toHaveBeenCalled();
  return () => act(async () => { finish(); await pending; });
}

const thumbnail = 'img[src="/api/files/f1/thumbnail"]';
const ready = '[data-ready="true"]';

describe('Generations', () => {
  it('defers thumbnail requests until the corresponding row approaches the viewport', async () => {
    const callbacks: ((entries: { isIntersecting: boolean }[]) => void)[] = [];
    vi.stubGlobal('IntersectionObserver', class {
      constructor(callback: typeof callbacks[number]) { callbacks.push(callback); }
      observe() {}
      disconnect() {}
    });
    const { container } = render(<Generations />);
    await screen.findByText('Sunlit ridge');
    await waitFor(() => expect(callbacks).toHaveLength(jobs.length));
    expect(container.querySelector('img[src]')).toBeNull();
    act(() => callbacks[0]([{ isIntersecting: true }]));
    expect(container.querySelector(thumbnail)).toBeTruthy();
    expect(container.querySelector('img[src="/api/files/f2/thumbnail"]')).toBeNull();
  });

  it('lists thumbnails only and keeps the preview while the selected original decodes', async () => {
    const { container } = render(<Generations />);
    const prompt = await screen.findByText('Sunlit ridge');
    expect(container.querySelector(thumbnail)).toBeTruthy();
    expect(container.querySelector('video, [src$="/content"]')).toBeNull();
    fireEvent.click(prompt);

    const dialog = details();
    expect(dialog.querySelector('video, [src="/api/media-jobs/ref/content"]')).toBeNull();
    const image = original();
    expect(image.getAttribute('fetchpriority')).toBe('high');
    const finish = loadUntilDecode(image);
    expect(image.closest(ready)).toBeNull();
    expect(dialog.querySelector(thumbnail)).toBeTruthy();
    await finish();
    expect(original().closest(ready)).toBeTruthy();
  });

  it('keeps the thumbnail on error and lets the user retry the original', async () => {
    const dialog = await open();
    fireEvent.error(original());
    expect(dialog.querySelector(thumbnail)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Retry' }));
    const finish = loadUntilDecode(original());
    await finish();
    expect(original().closest(ready)).toBeTruthy();
    expect(within(dialog).queryByRole('button', { name: 'Retry' })).toBeNull();
  });

  it('does not start loading a reference video until requested', async () => {
    const dialog = await open();
    const output = original();
    const group = within(dialog).getByRole('group', { name: 'Output and inputs' });
    expect(dialog.querySelector('video')).toBeNull();
    fireEvent.click(within(group).getByRole('button', { name: 'Video 1' }));
    expect(output.parentElement?.hidden).toBe(true);
    const video = dialog.querySelector('video');
    expect(video?.getAttribute('preload')).toBe('none');
    expect(video?.getAttribute('src')).toBe('/api/media-jobs/ref/content');
    fireEvent.click(within(group).getByRole('button', { name: 'Output' }));
    expect(dialog.querySelector('video')).toBeNull();
    expect(original()).toBe(output);
    expect(output.parentElement?.hidden).toBe(false);
  });

  it('does not decode an audio reference as an image or preload it', async () => {
    const dialog = await open('Winter lake');
    expect(document.querySelector('[src*="/files/sound/"]')).toBeNull();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Audio 1' }));
    const audio = dialog.querySelector('audio');
    expect(audio?.getAttribute('preload')).toBe('none');
    expect(audio?.getAttribute('src')).toBe('/api/files/sound/content');
    fireEvent.keyDown(audio!, { key: 'ArrowRight' });
    expect(dialog.querySelector('audio')).toBe(audio);
  });

  it('closes only the editor on Escape even if the underlying controls lose focus', async () => {
    const dialog = await open();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Edit region' }));
    await screen.findByText('Region editor');
    const escape = new KeyboardEvent('keydown', { key: 'Escape', cancelable: true, bubbles: true });
    fireEvent(document.body, escape);
    expect(escape.defaultPrevented).toBe(true);
    expect(screen.queryByText('Region editor')).toBeNull();
    expect(details()).toBe(dialog);
    expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Edit region' }));
  });

  it('cancels the previous list request when filters change', async () => {
    render(<Generations />);
    await screen.findByText('Sunlit ridge');
    const signal = vi.mocked(api.mediaJobs.list).mock.calls[0][3];
    expect(signal?.aborted).toBe(false);
    fireEvent.click(screen.getByRole('tab', { name: 'Videos' }));
    expect(signal?.aborted).toBe(true);
    await screen.findByText('Sunlit ridge');
  });

  it('ignores a late decode after navigation and handles arrow keys and cancel', async () => {
    const dialog = await open();
    const finish = loadUntilDecode(original());
    fireEvent.click(within(dialog).getByRole('button', { name: 'Next generation' }));
    await finish();
    expect(original('f2').closest(ready)).toBeNull();
    expect(details().querySelector('img[src="/api/files/f1/content"]')).toBeNull();
    fireEvent.keyDown(details(), { key: 'ArrowLeft' });
    expect(original()).toBeTruthy();
    fireEvent.keyDown(details(), { key: 'ArrowRight' });
    expect(original('f2')).toBeTruthy();
    fireEvent.click(within(details()).getByRole('button', { name: 'Previous generation' }));
    expect(original()).toBeTruthy();
    fireEvent(details(), new Event('cancel', { cancelable: true }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('shows failed image details without sending the job to the video player', async () => {
    const dialog = await open('Dark sky');
    expect(dialog.textContent).toContain('Invalid dimensions');
    expect(screen.queryByTestId('player')).toBeNull();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Next generation' }));
    expect(screen.getByTestId('player').textContent).toBe('four');
    fireEvent.click(within(details()).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it.each([false, true])('gates comparison on media.compare (%s) and preserves editing', async allowed => {
    vi.mocked(usePermission).mockImplementation(permission => allowed && permission === 'media.compare');
    const dialog = within(await open());
    expect(dialog.getByRole('button', { name: 'Edit region' })).toBeTruthy();
    const compare = dialog.queryByRole<HTMLButtonElement>('button', { name: 'Compare models' });
    expect(compare != null && !compare.disabled).toBe(allowed);
  });

  it('sends both filters to the API and clears only the media type on All', async () => {
    render(<Generations />);
    await screen.findByText('Sunlit ridge');
    fireEvent.change(screen.getByLabelText('Cost source'), { target: { value: 'upstream' } });
    for (const [name, mediaType] of [['Images', 'image'], ['Videos', 'video'], ['All', undefined]] as const) {
      fireEvent.click(screen.getByRole('tab', { name }));
      await screen.findByText('Sunlit ridge');
      expect(vi.mocked(api.mediaJobs.list).mock.calls.at(-1)?.[2]).toEqual({ mediaType, costSource: 'upstream' });
    }
  });
});
