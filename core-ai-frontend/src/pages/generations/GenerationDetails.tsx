import { lazy, Suspense, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { SyntheticEvent } from 'react';
import {
  Check, ChevronLeft, ChevronRight, Copy, ExternalLink, FlaskConical, ImageOff, Lasso, Loader2,
  RefreshCw, X,
} from 'lucide-react';
import type { MediaJob } from '../../api/client';
import { usePermission } from '../../api/permissions';
import VideoPlayer from '../../components/VideoPlayer';
import { formatCostUsd } from '../traces/traceViewModel';
import { JobStatus, MediaThumbnail } from './MediaThumbnail';
import {
  formatTime, inputContent, inputLabel, inputThumbnail, isVideo, outputContent, outputThumbnail, sources, unitsLabel,
} from './media';

const ImageCanvasEditor = lazy(() => import('../../components/ImageCanvasEditor'));
const ModelCompareModal = lazy(() => import('./ModelCompareModal'));

function ProgressiveImage({ src, thumbnail, alt, hidden }: {
  src: string; thumbnail?: string; alt: string; hidden?: boolean;
}) {
  const [status, setStatus] = useState<'loading' | 'ready' | 'failed'>('loading');
  const [attempt, setAttempt] = useState(0);
  const [missingThumb, setMissingThumb] = useState(false);

  async function reveal(event: SyntheticEvent<HTMLImageElement>) {
    const image = event.currentTarget;
    try {
      await image.decode?.();
    } catch {
      if (!image.naturalWidth) {
        if (image.isConnected) setStatus('failed');
        return;
      }
    }
    if (image.isConnected) setStatus('ready');
  }

  return (
    <div className="gen-image" hidden={hidden} aria-busy={status === 'loading'}>
      {thumbnail && !missingThumb && status !== 'ready' && (
        <img src={thumbnail} decoding="async" alt="" onError={() => setMissingThumb(true)} />
      )}
      <img key={attempt} src={src} alt={alt} decoding="async" fetchPriority="high"
        data-ready={status === 'ready'} onLoad={reveal} onError={() => setStatus('failed')} />
      {status === 'loading' && (
        <span role="status" className="gen-image-message">
          <Loader2 size={15} className="motion-safe:animate-spin" /> Loading full image
        </span>
      )}
      {status === 'failed' && (
        <div className="gen-image-message" role="alert">
          Full image unavailable
          <button onClick={() => { setStatus('loading'); setAttempt(value => value + 1); }}>
            <RefreshCw size={13} /> Retry
          </button>
        </div>
      )}
    </div>
  );
}

function Preview({ job }: { job: MediaJob }) {
  const [selection, setSelection] = useState(-1);
  const inputs = job.inputs ?? [];
  const input = inputs[selection];
  const output = outputContent(job);
  const content = input ? inputContent(input) : output;
  const thumbnail = outputThumbnail(job);
  const label = input ? inputLabel(input, selection) : 'Output';

  return (
    <section className="gen-stage" aria-label="Media preview">
      <div className="gen-tools">
        <span className="truncate">{label}</span>
        {content && (
          <a href={content} target="_blank" rel="noreferrer">
            Open original <ExternalLink size={14} />
          </a>
        )}
      </div>
      <div className="gen-canvas">
        {!isVideo(job) && output && (
          <ProgressiveImage src={output} thumbnail={thumbnail} alt={job.fileName || 'Generated image'} hidden={!!input} />
        )}
        {!input && isVideo(job) && <VideoPlayer job={{ ...job, posterUrl: thumbnail }} className="gen-video" />}
        {!input && !isVideo(job) && !output && (
          <div className="gen-unavailable">
            <ImageOff size={30} />
            {job.error || job.artifactError || (job.state === 'completed' ? 'No preview available' : 'No output yet')}
          </div>
        )}
        {input && content && input.modality === 'video' && <video key={selection} src={content} preload="none" controls playsInline />}
        {input && content && input.modality === 'audio' && <audio key={selection} src={content} preload="none" controls className="max-w-full" />}
        {input && content && input.modality !== 'video' && input.modality !== 'audio' &&
          <ProgressiveImage key={selection} src={content} thumbnail={inputThumbnail(input)} alt={label} />}
      </div>
      {inputs.length > 0 && (
        <div className="gen-strip" role="group" aria-label="Output and inputs">
          <button type="button" aria-pressed={!input} onClick={() => setSelection(-1)}>
            <MediaThumbnail src={thumbnail} video={isVideo(job)} /> Output
          </button>
          <span>Inputs</span>
          {inputs.map((asset, index) => {
            const title = inputLabel(asset, index);
            const src = inputContent(asset);
            const tile = <MediaThumbnail src={inputThumbnail(asset)} deferred video={asset.modality === 'video'}
              audio={asset.modality === 'audio'} linked={!!asset.url} />;
            if (asset.url && !asset.jobId && !asset.fileId && src) {
              return <a key={index} title={title} aria-label={`Open ${title}`} href={src} target="_blank" rel="noreferrer">
                {tile}<ExternalLink size={12} />
              </a>;
            }
            return (
              <button key={index} type="button" title={title} aria-label={title}
                aria-pressed={selection === index} disabled={!src} onClick={() => setSelection(index)}>
                {tile}
              </button>
            );
          })}
        </div>
      )}
    </section>
  );
}

function Prompt({ text }: { text: string }) {
  const [expanded, setExpanded] = useState(false);
  const [copyState, setCopyState] = useState('Copy');
  const long = text.length > 270 || text.split('\n').length > 6;
  useEffect(() => {
    if (copyState === 'Copy') return;
    const timer = setTimeout(() => setCopyState('Copy'), 2000);
    return () => clearTimeout(timer);
  }, [copyState]);
  async function copy() {
    try {
      await navigator.clipboard.writeText(text);
      setCopyState('Copied');
    } catch {
      setCopyState('Copy failed');
    }
  }
  return (
    <section className="gen-prompt">
      <div className="flex items-center justify-between">
        <h3>Prompt</h3>
        <button className="gen-link" onClick={copy} aria-label="Copy prompt" aria-live="polite">
          {copyState === 'Copied' ? <Check size={14} /> : <Copy size={14} />} {copyState}
        </button>
      </div>
      <p className={long && !expanded ? 'line-clamp-7' : ''}>{text}</p>
      {long && <button className="gen-link mt-2" aria-expanded={expanded} onClick={() => setExpanded(!expanded)}>
        {expanded ? 'Show less' : 'Show full prompt'}
      </button>}
    </section>
  );
}

function JobInfo({ job }: { job: MediaJob }) {
  const metadata = [
    ['Model', job.requestedModel || job.resolvedModel],
    ['Resolved model', job.requestedModel !== job.resolvedModel && job.requestedModel ? job.resolvedModel : null],
    ['Created by', job.userName || job.userId],
    ['Created', formatTime(job.createdAt)],
    ['Size', job.requestedSize?.replace(/(\d)x(\d)/, '$1 × $2')],
    ['Quality', job.requestedQuality],
    ['Format', job.outputFormat?.toUpperCase()],
    ['Compression', job.outputCompression],
    ['Background', job.background],
    ['Requested images', job.mediaUnitType === 'image' && job.requestedCount === job.mediaUnits ? null : job.requestedCount],
    ['Requested duration', job.requestedSeconds != null && job.requestedSeconds !== job.durationSeconds ? `${job.requestedSeconds}s` : null],
    ['Duration', job.durationSeconds != null ? `${job.durationSeconds}s` : null],
    ['Usage', job.mediaUnitType === 'second' && job.mediaUnits === job.durationSeconds ? null : unitsLabel(job)],
    ['Cost source', sources[job.costSource ?? ''] ?? job.costSource],
    ['Pricing model', job.pricingModelId],
  ];
  return (
    <div className="gen-info">
      {job.prompt && <Prompt text={job.prompt} />}
      <section>
        <div className="flex items-center justify-between">
          <h3>Generation</h3>
          <span className="font-semibold tabular-nums" title="Cost">{formatCostUsd(job.costUsd)}</span>
        </div>
        <dl>
          {metadata.map(([name, value]) => value != null && value !== '' && (
            <div key={name}><dt>{name}</dt><dd>{value}</dd></div>
          ))}
        </dl>
      </section>
    </div>
  );
}

interface DetailsProps {
  jobs: MediaJob[];
  index: number;
  onChange: (index: number) => void;
  onClose: () => void;
}

export default function GenerationDetails({ jobs, index, onChange, onClose }: DetailsProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const trigger = useRef<HTMLButtonElement | null>(null);
  const [compare, setCompare] = useState(false);
  const [editTarget, setEditTarget] = useState<HTMLDialogElement | null>(null);
  const canCompare = usePermission('media.compare');
  const nested = compare || !!editTarget;
  const job = jobs[index];
  const video = isVideo(job);

  useLayoutEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);

  useLayoutEffect(() => {
    if (!nested) {
      trigger.current?.focus({ preventScroll: true });
      trigger.current = null;
      return;
    }
    ref.current?.focus();
    function closeOverlay(event: KeyboardEvent) {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      event.stopPropagation();
      setCompare(false);
      setEditTarget(null);
    }
    window.addEventListener('keydown', closeOverlay, true);
    return () => window.removeEventListener('keydown', closeOverlay, true);
  }, [nested]);

  function step(delta: number) {
    const next = index + delta;
    if (next < 0 || next >= jobs.length) return;
    ref.current?.focus({ preventScroll: true });
    onChange(next);
  }

  return (
    <dialog ref={ref} className="gen-dialog" aria-label="Generation details"
      onClick={event => { if (event.target === event.currentTarget && !nested) onClose(); }}
      onCancel={event => { event.preventDefault(); if (!nested) onClose(); }}
      onKeyDown={event => {
        if (nested) return;
        if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.target instanceof HTMLMediaElement) return;
        if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
          event.preventDefault();
          step(event.key === 'ArrowLeft' ? -1 : 1);
        }
      }}>
      <div className="gen-window" inert={nested}>
        <header className="gen-bar">
          <div className="gen-title" aria-live="polite">
            <h2>{video ? 'Video' : 'Image'} details</h2><JobStatus job={job} />
          </div>
          <div className="gen-navigation">
            <button aria-label="Previous generation" title="Previous generation (←)" disabled={index === 0}
              onClick={() => step(-1)}><ChevronLeft size={18} /></button>
            <span aria-live="polite">{index + 1} / {jobs.length}</span>
            <button aria-label="Next generation" title="Next generation (→)" disabled={index === jobs.length - 1}
              onClick={() => step(1)}><ChevronRight size={18} /></button>
            <button aria-label="Close" title="Close (Esc)" onClick={onClose}><X size={19} /></button>
          </div>
        </header>
        <Preview job={job} key={job.id} />
        <aside className="gen-aside">
          <JobInfo job={job} key={job.id} />
          {!video && (job.fileId || job.prompt) && (
            <footer className="gen-actions">
              {job.fileId && <button className="gen-button" title="圈选编辑" onClick={event => {
                trigger.current = event.currentTarget;
                setEditTarget(ref.current);
              }}>
                <Lasso size={15} /> Edit region
              </button>}
              {job.prompt && <button className="gen-button gen-primary" disabled={!canCompare}
                title={canCompare ? 'Compare this prompt across image models' : 'Missing media.compare permission'}
                onClick={event => {
                  trigger.current = event.currentTarget;
                  setCompare(true);
                }}>
                <FlaskConical size={15} /> Compare models
              </button>}
            </footer>
          )}
        </aside>
      </div>
      {nested && <Suspense fallback={<div className="gen-opening" role="status">Loading…</div>}>
        {compare && <ModelCompareModal job={job} onClose={() => setCompare(false)} />}
        {editTarget && job.fileId && (
          <ImageCanvasEditor portalTarget={editTarget} fileId={job.fileId} src={`/api/files/${job.fileId}/content`}
            onClose={() => setEditTarget(null)} />
        )}
      </Suspense>}
    </dialog>
  );
}
