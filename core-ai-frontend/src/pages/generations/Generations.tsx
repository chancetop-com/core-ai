import { memo, useEffect, useRef, useState } from 'react';
import { ChevronLeft, ChevronRight, Film, Image as ImageIcon, LayoutGrid, RefreshCw } from 'lucide-react';
import { api, type MediaJob } from '../../api/client';
import TabbedPage from '../../components/TabbedPage';
import { formatCostUsd } from '../traces/traceViewModel';
import GenerationDetails from './GenerationDetails';
import { JobStatus, MediaThumbnail } from './MediaThumbnail';
import { formatTime, inputThumbnail, isVideo, outputThumbnail, sources, unitsLabel } from './media';
import './generations.css';

const PAGE_SIZE = 20;
const types = [
  { key: '', label: 'All', icon: LayoutGrid },
  { key: 'image', label: 'Images', icon: ImageIcon },
  { key: 'video', label: 'Videos', icon: Film },
] as const;

const GenerationRow = memo(function GenerationRow({ job, index, open }: {
  job: MediaJob;
  index: number;
  open: (index: number) => void;
}) {
  const row = useRef<HTMLTableRowElement>(null);
  const [visible, setVisible] = useState(() => typeof IntersectionObserver === 'undefined');
  useEffect(() => {
    if (visible || !row.current) return;
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) {
        setVisible(true);
        observer.disconnect();
      }
    }, { rootMargin: '120px 0px' });
    observer.observe(row.current);
    return () => observer.disconnect();
  }, [visible]);

  const video = isVideo(job);
  const first = job.inputs?.[0];
  const count = job.inputs?.length ?? 0;
  const thumb = outputThumbnail(job);
  const model = job.requestedModel || job.resolvedModel;
  const source = job.costSource ?? 'unavailable';
  const summary = job.prompt?.trim().split('\n', 1)[0] || job.fileName || (video ? 'Video generation' : 'Image generation');
  return (
    <tr ref={row} className="gen-row" onClick={() => open(index)}>
      <td className="gen-subject">
        <button aria-haspopup="dialog" className="gen-open" type="button">
          <MediaThumbnail key={thumb} src={visible ? thumb : undefined} video={video} />
          <span>
            <strong>{summary.slice(0, 180)}</strong>
            <span className="gen-caption">
              {video ? <Film size={13} /> : <ImageIcon size={13} />}
              {video ? 'Video' : 'Image'}
              {job.requestedSize && <span>{job.requestedSize.replace(/(\d)x(\d)/, '$1 × $2')}</span>}
              {video && (job.durationSeconds ?? job.requestedSeconds) != null &&
                <span>{job.durationSeconds ?? job.requestedSeconds}s</span>}
              {count > 0 && <span className="gen-small-inputs">{count} input{count > 1 && 's'}</span>}
            </span>
          </span>
        </button>
      </td>
      <td className="gen-inputs">
        {first ? (
          <span className="flex items-center gap-2" title={`${count} input${count > 1 ? 's' : ''}`}>
            <MediaThumbnail key={inputThumbnail(first)} src={visible ? inputThumbnail(first) : undefined}
              video={first.modality === 'video'} audio={first.modality === 'audio'} linked={first.kind === 'url'} deferred />
            {count > 1 && <span>+{count - 1}</span>}
          </span>
        ) : '—'}
      </td>
      <td className="gen-model">
        <strong title={model}>{model || '—'}</strong>
        <span className="gen-caption">{unitsLabel(job)}</span>
      </td>
      <td className="gen-owner">
        <span className="block truncate" title={job.userId}>{job.userName || job.userId || '—'}</span>
        <time className="gen-caption">{formatTime(job.createdAt)}</time>
      </td>
      <td className="gen-status">
        <JobStatus job={job} />
        {job.error && <span className="gen-caption truncate" title={job.error}>{job.error}</span>}
      </td>
      <td className="gen-cost">
        <strong>{formatCostUsd(job.costUsd)}</strong>
        <span className="gen-caption" title={job.pricingModelId}>{sources[source] ?? source}</span>
      </td>
    </tr>
  );
});

interface Result {
  key: string;
  jobs: MediaJob[];
  total: number;
  error?: string;
}

export default function Generations() {
  const [result, setResult] = useState<Result>({ key: '', jobs: [], total: 0 });
  const [offset, setOffset] = useState(0);
  const [mediaType, setMediaType] = useState('');
  const [costSource, setCostSource] = useState('');
  const [revision, setRevision] = useState(0);
  const [selected, setSelected] = useState<number | null>(null);
  const top = useRef<HTMLDivElement>(null);
  const requestKey = JSON.stringify({ offset, mediaType, costSource, revision });
  const loading = result.key !== requestKey;
  const { jobs, total, error } = result;

  useEffect(() => {
    const controller = new AbortController();
    api.mediaJobs.list(offset, PAGE_SIZE, {
      mediaType: mediaType || undefined, costSource: costSource || undefined,
    }, controller.signal).then(response => {
      if (!controller.signal.aborted) setResult({ key: requestKey, ...response });
    }).catch(e => {
      if (!controller.signal.aborted) setResult({ key: requestKey, jobs: [], total: 0, error: e.message });
    });
    return () => controller.abort();
  }, [offset, mediaType, costSource, requestKey]);

  const pageCost = jobs.reduce((sum, job) => sum + (job.costUsd ?? 0), 0);
  const range = `${jobs.length ? offset + 1 : 0}–${offset + jobs.length} of ${total.toLocaleString()}`;
  function changePage(nextOffset: number) {
    setOffset(nextOffset);
    top.current?.scrollIntoView?.({ block: 'start' });
  }
  function pager() {
    return (
      <div className="gen-pager">
        <button aria-label="Previous page" disabled={loading || offset === 0}
          onClick={() => changePage(Math.max(0, offset - PAGE_SIZE))}><ChevronLeft size={16} /></button>
        <button aria-label="Next page" disabled={loading || offset + jobs.length >= total}
          onClick={() => changePage(offset + PAGE_SIZE)}><ChevronRight size={16} /></button>
      </div>
    );
  }

  return (
    <div className="generations" ref={top}>
      <TabbedPage id="generations" title="Generations" tabs={types} value={mediaType}
        onChange={type => { setMediaType(type); setOffset(0); }}
        action={<div className="gen-filters">
          <select value={costSource} aria-label="Cost source"
            onChange={event => { setCostSource(event.target.value); setOffset(0); }}>
            <option value="">All sources</option>
            {Object.entries(sources).map(([key, value]) => <option key={key} value={key}>{value}</option>)}
          </select>
          <button type="button" className="gen-button" aria-label="Refresh" title="Refresh" disabled={loading}
            onClick={() => setRevision(value => value + 1)}>
            <RefreshCw size={15} className={loading ? 'motion-safe:animate-spin' : ''} />
            <span>Refresh</span>
          </button>
        </div>}>
        <div className="gen-summary">
          <div aria-live="polite">
            {loading ? 'Loading generations…' : error ? 'Unable to load generations' : <>
              <strong>{total.toLocaleString()}</strong> generation{total !== 1 && 's'}
              {jobs.length > 0 && <span><strong>{formatCostUsd(pageCost)}</strong> on this page</span>}
            </>}
          </div>
          <div className="flex items-center gap-3">
            {!loading && !error && jobs.length > 0 && <span className="gen-range">{range}</span>}
            {pager()}
          </div>
        </div>
        <div className="gen-list" aria-busy={loading}>
          <table className="w-full table-fixed text-left text-sm" aria-label="Generations">
            <thead>
              <tr>
                <th>Output &amp; prompt</th><th className="gen-inputs">Inputs</th>
                <th className="gen-model">Model &amp; usage</th><th className="gen-owner">Created by</th>
                <th className="gen-status">Status</th><th className="gen-cost">Cost</th>
              </tr>
            </thead>
            <tbody>
              {loading
                ? Array.from({ length: 6 }, (_, i) => (
                  <tr key={i} aria-hidden="true"><td colSpan={6}><div className="gen-skeleton" /></td></tr>
                ))
                : jobs.map((job, index) => <GenerationRow key={job.id} job={job} index={index} open={setSelected} />)}
            </tbody>
          </table>
          {!loading && !jobs.length && <div className="gen-empty" role={error ? 'alert' : 'status'}>
            {error || 'No generations match the current filters.'}
            {error && <button className="gen-button" onClick={() => setRevision(value => value + 1)}>Retry</button>}
          </div>}
        </div>
        {total > PAGE_SIZE && !loading && <div className="gen-summary"><span>{range}</span>{pager()}</div>}
      </TabbedPage>
      {selected !== null && jobs[selected] && (
        <GenerationDetails jobs={jobs} index={selected} onChange={setSelected} onClose={() => setSelected(null)} />
      )}
    </div>
  );
}
