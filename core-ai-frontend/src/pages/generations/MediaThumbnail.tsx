import { useState } from 'react';
import { Film, Image as ImageIcon, ImageOff, Link2, Music, Play } from 'lucide-react';
import type { MediaJob } from '../../api/client';

export function JobStatus({ job }: { job: MediaJob }) {
  const state = job.artifactState === 'expired' ? 'expired' : job.state;
  return (
    <span className="gen-state" data-state={state} title={job.error || job.artifactError}>
      {state ? state[0].toUpperCase() + state.slice(1) : 'Unknown'}
      {state === 'processing' && job.progress != null && ` ${job.progress}%`}
    </span>
  );
}

export function MediaThumbnail({ src, video, audio, linked, deferred }: {
  src?: string;
  video?: boolean;
  audio?: boolean;
  linked?: boolean;
  deferred?: boolean;
}) {
  const [status, setStatus] = useState<'loading' | 'loaded' | 'failed'>('loading');
  const Icon = status === 'failed' ? ImageOff : video ? Film : audio ? Music : linked ? Link2 : ImageIcon;

  return (
    <span className="gen-tile" aria-hidden="true">
      {status !== 'loaded' && <Icon size={17} />}
      {src && status !== 'failed' && (
        <img src={src} alt="" loading={deferred ? 'lazy' : 'eager'} decoding="async"
          fetchPriority={deferred ? 'low' : 'auto'} data-ready={status === 'loaded'}
          onLoad={() => setStatus('loaded')} onError={() => setStatus('failed')} />
      )}
      {video && src && <span className="gen-play"><Play size={12} fill="currentColor" /></span>}
    </span>
  );
}
