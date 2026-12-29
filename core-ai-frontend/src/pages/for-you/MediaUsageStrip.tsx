import { useState } from 'react';
import { AlertCircle, ChevronDown, ChevronUp, Film, Image as ImageIcon } from 'lucide-react';
import type { ForYouMediaModelUsage, ForYouMediaUsage } from '../../api/client';

export function hasMediaActivity(media?: ForYouMediaUsage | null): boolean {
  if (!media || media.available === false) return false;
  return (media.image_jobs ?? 0) > 0 || (media.video_jobs ?? 0) > 0;
}

export function formatMediaCost(costUsd: number, jobs: number, unpricedJobs: number): string {
  if (jobs > 0 && unpricedJobs >= jobs) return 'Unpriced';
  const base = costUsd <= 0 ? '$0.00' : costUsd < 0.01 ? '< $0.01' : `$${costUsd.toFixed(2)}`;
  if (unpricedJobs > 0) {
    return `${base} · ${unpricedJobs} unpriced ${unpricedJobs === 1 ? 'job' : 'jobs'}`;
  }
  return base;
}

export function formatMediaSeconds(seconds: number, unknownJobs: number): string | null {
  if (seconds <= 0) return null;
  const rounded = Number.isInteger(seconds) ? String(seconds) : seconds.toFixed(1).replace(/\.0$/, '');
  return unknownJobs > 0 ? `${rounded}s+ est.` : `${rounded}s est.`;
}

export function formatImageUsage(jobs: number, count: number): string {
  const images = `${count} ${count === 1 ? 'image' : 'images'}`;
  return count !== jobs ? `${images} (${jobs} ${jobs === 1 ? 'job' : 'jobs'})` : images;
}

export function formatVideoUsage(jobs: number, seconds: number, unknownJobs: number): string {
  const base = `${jobs} ${jobs === 1 ? 'video' : 'videos'}`;
  const duration = formatMediaSeconds(seconds, unknownJobs);
  return duration ? `${base} · ${duration}` : base;
}

export default function MediaUsageStrip({ media }: { media?: ForYouMediaUsage | null }) {
  const [expanded, setExpanded] = useState(false);

  if (!media) return null;

  if (media.available === false) {
    return (
      <div
        role="status"
        className="mb-4 rounded-lg border px-3.5 py-2 text-xs flex items-center gap-2"
        style={{
          background: 'var(--color-bg-secondary)',
          borderColor: 'var(--color-border)',
          color: 'var(--color-text-secondary)',
        }}
      >
        <AlertCircle size={14} className="shrink-0" style={{ color: '#d97706' }} />
        <span>Image &amp; video generation usage is temporarily unavailable.</span>
      </div>
    );
  }

  if (!hasMediaActivity(media)) return null;

  const hasImages = media.image_jobs > 0;
  const hasVideos = media.video_jobs > 0;
  const models = media.models ?? [];
  const hasKnownCost = media.total_cost_usd > 0
    || (hasImages && media.image_unpriced_jobs < media.image_jobs)
    || (hasVideos && media.video_unpriced_jobs < media.video_jobs);

  return (
    <div
      className="mb-4 rounded-lg border px-4 py-2.5"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
    >
      <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
        <div className="flex flex-wrap items-center gap-x-5 gap-y-1.5 text-sm">
          <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>
            Images &amp; Videos
          </span>

          {hasImages && (
            <span className="inline-flex items-center gap-1.5">
              <ImageIcon size={14} className="shrink-0" style={{ color: '#0d9488' }} aria-hidden="true" />
              <span className="font-semibold" style={{ color: 'var(--color-text)' }}>
                {formatImageUsage(media.image_jobs, media.image_count)}
              </span>
              <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                · {formatMediaCost(media.image_cost_usd, media.image_jobs, media.image_unpriced_jobs)}
              </span>
            </span>
          )}

          {hasVideos && (
            <span
              className="inline-flex items-center gap-1.5"
              title={media.video_unknown_duration_jobs > 0
                ? `${media.video_unknown_duration_jobs} video ${media.video_unknown_duration_jobs === 1 ? 'job has' : 'jobs have'} unknown duration`
                : undefined}
            >
              <Film size={14} className="shrink-0" style={{ color: '#e11d48' }} aria-hidden="true" />
              <span className="font-semibold" style={{ color: 'var(--color-text)' }}>
                {formatVideoUsage(media.video_jobs, media.video_seconds, media.video_unknown_duration_jobs)}
              </span>
              <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                · {formatMediaCost(media.video_cost_usd, media.video_jobs, media.video_unpriced_jobs)}
              </span>
            </span>
          )}
        </div>

        {models.length > 0 && (
          <button
            type="button"
            onClick={() => setExpanded(prev => !prev)}
            aria-expanded={expanded}
            className="inline-flex items-center gap-1 text-xs font-medium cursor-pointer transition-colors hover:opacity-80"
            style={{ color: 'var(--color-text-secondary)' }}
          >
            <span>Details</span>
            {expanded ? <ChevronUp size={14} /> : <ChevronDown size={14} />}
          </button>
        )}
      </div>

      {hasKnownCost && (
        <div className="mt-1 text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>
          Settled image &amp; video costs are already included in Cost above (async videos may lag daily totals).
        </div>
      )}

      {expanded && models.length > 0 && (
        <div className="mt-2.5 pt-2.5 border-t overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
          <table className="w-full text-left text-xs">
            <thead>
              <tr style={{ color: 'var(--color-text-secondary)' }}>
                <th className="pb-1.5 font-medium">Model</th>
                <th className="pb-1.5 font-medium">Type</th>
                <th className="pb-1.5 font-medium">Usage</th>
                <th className="pb-1.5 font-medium text-right">Cost</th>
              </tr>
            </thead>
            <tbody>
              {models.map(item => (
                <MediaModelRow key={`${item.media_type}:${item.model}`} item={item} />
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

function MediaModelRow({ item }: { item: ForYouMediaModelUsage }) {
  const isImage = item.media_type === 'image';
  const usageText = isImage
    ? formatImageUsage(item.job_count, item.image_count)
    : item.video_seconds > 0
      ? formatVideoUsage(item.job_count, item.video_seconds, item.unknown_duration_jobs)
      : `${item.job_count} ${item.job_count === 1 ? 'video' : 'videos'} · duration unknown`;

  return (
    <tr className="border-t" style={{ borderColor: 'var(--color-border)' }}>
      <td className="py-1.5 pr-3 font-medium" style={{ color: 'var(--color-text)' }}>
        {item.model}
      </td>
      <td className="py-1.5 pr-3">
        <span
          className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[11px] font-medium"
          style={{
            background: isImage ? '#0d948818' : '#e11d4818',
            color: isImage ? '#0d9488' : '#e11d48',
          }}
        >
          {isImage ? 'Image' : 'Video'}
        </span>
      </td>
      <td className="py-1.5 pr-3 tabular-nums" style={{ color: 'var(--color-text-secondary)' }}>
        {usageText}
      </td>
      <td className="py-1.5 text-right tabular-nums" style={{ color: 'var(--color-text)' }}>
        {formatMediaCost(item.cost_usd, item.job_count, item.unpriced_jobs)}
      </td>
    </tr>
  );
}
