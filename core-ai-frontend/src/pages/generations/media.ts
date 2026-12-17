import type { MediaJob, MediaJobInput } from '../../api/client';

export const sources: Record<string, string> = {
  gateway_model: 'Gateway model',
  upstream: 'Upstream',
  model_catalog: 'Model catalog',
  unavailable: 'Unavailable',
};

const timeFormat = new Intl.DateTimeFormat(undefined, {
  month: 'short', day: 'numeric', year: 'numeric', hour: '2-digit', minute: '2-digit',
});

export function formatTime(iso?: string) {
  return iso && Number.isFinite(Date.parse(iso)) ? timeFormat.format(new Date(iso)) : '—';
}

export function unitsLabel(job: MediaJob) {
  if (job.mediaUnits == null) return job.creditsConsumed != null ? `${job.creditsConsumed} credits` : '';
  if (job.mediaUnitType === 'second') return `${job.mediaUnits}s`;
  if (job.mediaUnitType === 'image' || job.mediaUnitType === 'token') {
    return `${job.mediaUnits} ${job.mediaUnitType}${job.mediaUnits === 1 ? '' : 's'}`;
  }
  return String(job.mediaUnits);
}

export function isVideo(job: MediaJob) {
  return job.mediaType === 'video';
}

export function outputThumbnail(job: MediaJob) {
  if (!isVideo(job)) return job.fileId ? `/api/files/${job.fileId}/thumbnail` : undefined;
  return job.posterFileId ? `/api/files/${job.posterFileId}/thumbnail` : job.posterUrl;
}

export function outputContent(job: MediaJob) {
  if (job.artifactState === 'expired') return;
  if (job.fileId) return `/api/files/${job.fileId}/content`;
  if (isVideo(job) && job.state === 'completed') return job.contentUrl || `/api/media-jobs/${job.id}/content`;
}

export function inputContent(input: MediaJobInput) {
  if (input.fileId) return `/api/files/${input.fileId}/content`;
  if (input.jobId) return `/api/media-jobs/${input.jobId}/content`;
  if (input.url && /^https?:\/\//i.test(input.url)) return input.url;
}

export function inputThumbnail(input: MediaJobInput) {
  if (input.fileId && input.modality !== 'video' && input.modality !== 'audio') return `/api/files/${input.fileId}/thumbnail`;
}

export function inputLabel(input: MediaJobInput, index: number) {
  if (input.name) return `@${input.name}`;
  const role = input.role?.replaceAll('_', ' ') || input.modality || 'input';
  return `${role[0].toUpperCase()}${role.slice(1)} ${index + 1}`;
}
