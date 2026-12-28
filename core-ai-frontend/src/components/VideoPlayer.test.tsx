import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { MediaJob } from '../api/client';
import VideoPlayer from './VideoPlayer';

const completedVideo: MediaJob = {
  id: 'vid-1',
  mediaType: 'video',
  state: 'completed',
  playable: true,
  posterUrl: '/api/files/poster-1/content',
  contentUrl: '/api/media-jobs/vid-1/content',
};

describe('VideoPlayer', () => {
  it('marks only the poster trigger with data-video-poster so stage styles do not stretch the unmute pill', () => {
    const { container } = render(<VideoPlayer job={completedVideo} className="gen-video" />);

    const posterButton = container.querySelector<HTMLButtonElement>('.gen-video > button[data-video-poster]');
    expect(posterButton).toBeTruthy();

    fireEvent.click(posterButton!);

    const video = container.querySelector('video');
    expect(video).toBeTruthy();
    video!.play = vi.fn().mockResolvedValue(undefined);
    fireEvent.loadedData(video!);

    const unmuteButton = screen.getByRole('button', { name: '开启声音' });
    expect(unmuteButton.getAttribute('type')).toBe('button');
    expect(unmuteButton.hasAttribute('data-video-poster')).toBe(false);
    expect(container.querySelector('.gen-video > button[data-video-poster]')).toBeNull();

    fireEvent.click(unmuteButton);
    expect(screen.queryByRole('button', { name: '开启声音' })).toBeNull();
  });
});
