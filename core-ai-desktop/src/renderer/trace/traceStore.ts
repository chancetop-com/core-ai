// The record log of the session on screen, kept in step with the engine.
//
// The trace does not reuse the chat's records: a session created in this window never loads any, and
// engines up to 2.0.114 push `session/record` with its position (seq, kind) but without its content. A
// push is therefore treated as "the log now reaches seq N", and the missing tail is fetched by position.
import type { TranscriptPage, TranscriptRecord } from '../transcript/records';

export interface TraceSource {
  /** `session/records`; rejects when the engine cannot answer. */
  page(params: { turns: number; maxRecords: number; beforeSeq?: number }): Promise<TranscriptPage>;
}

export type TracePhase = 'loading' | 'ready' | 'failed';

const PAGE_TURNS = 30;
const PAGE_RECORDS = 1000;
/** Long enough to fold the burst a parallel tool batch writes into one request. */
const SYNC_DELAY_MS = 200;
/** Records the engine writes but never lists (session_start, rewind) still consume positions. */
const TAIL_MARGIN = 8;

export class TraceStore {
  phase: TracePhase = 'loading';
  error: string | null = null;
  records: TranscriptRecord[] = [];
  /** Oldest loaded position when earlier turns exist, for "Load earlier". */
  earlierBefore: number | null = null;
  loadingEarlier = false;

  /** Every record up to here was delivered, or is known to be one the engine never lists. */
  private syncedThrough = 0;
  private announced = 0;
  /** The whole loaded range has to be read again, because records in it may be gone. */
  private stale = true;
  private active = false;
  private disposed = false;
  private timer: ReturnType<typeof setTimeout> | null = null;
  /** The request in flight; reload, tail sync and earlier pages never overlap. */
  private current: Promise<void> | null = null;

  constructor(private readonly source: TraceSource, private readonly onChange: () => void) {}

  /** The log is known to hold records that are not loaded yet, so what is shown is not the final word. */
  get behind(): boolean {
    return this.error === null && this.announced > this.syncedThrough;
  }

  /** Only a trace on screen talks to the engine; a hidden one just remembers that it is behind. */
  setActive(active: boolean): void {
    if (active === this.active) return;
    this.active = active;
    if (active) this.schedule(0);
    else this.cancelTimer();
  }

  /** A record was written; content is fetched, never read from the notification. */
  announce(seq: number, kind: string): void {
    this.announced = Math.max(this.announced, seq);
    // An undo removes whole turns, and the engine then leaves them out of every page.
    if (kind === 'rewind') this.stale = true;
    this.schedule(SYNC_DELAY_MS);
  }

  /** The engine behind this session was replaced; anything it wrote unseen has to be read again. */
  invalidate(): void {
    this.stale = true;
    this.schedule(0);
  }

  retry(): void {
    this.phase = 'loading';
    this.onChange();
    this.invalidate();
  }

  async loadEarlier(): Promise<void> {
    if (this.earlierBefore === null || this.loadingEarlier) return;
    this.loadingEarlier = true;
    this.onChange();
    while (this.current) await this.current;
    if (this.disposed) return;
    this.cancelTimer();
    await this.exclusive(async () => {
      try {
        if (this.earlierBefore === null) return;
        const page = await this.source.page({ turns: PAGE_TURNS, maxRecords: PAGE_RECORDS, beforeSeq: this.earlierBefore });
        this.merge(page.records);
        this.earlierBefore = olderThan(page);
      } catch {
        // The button stays, so the request can simply be repeated.
      } finally {
        this.loadingEarlier = false;
      }
    });
  }

  dispose(): void {
    this.disposed = true;
    this.cancelTimer();
  }

  private schedule(delay: number): void {
    if (this.disposed || !this.active || this.current || this.timer !== null) return;
    if (!this.stale && this.announced <= this.syncedThrough) return;
    this.timer = setTimeout(() => {
      this.timer = null;
      void this.exclusive(() => this.sync());
    }, delay);
  }

  private cancelTimer(): void {
    if (this.timer !== null) clearTimeout(this.timer);
    this.timer = null;
  }

  private async exclusive(task: () => Promise<void>): Promise<void> {
    this.current = task();
    await this.current;
    this.current = null;
    if (this.disposed) return;
    this.onChange();
    // A failure waits for the next push, a retry or the tab being reopened instead of looping.
    if (this.error === null) this.schedule(SYNC_DELAY_MS);
  }

  private async sync(): Promise<void> {
    const target = this.announced;
    const reloading = this.stale;
    this.stale = false;
    try {
      if (reloading) await this.reload();
      else await this.fetchTail();
      this.phase = 'ready';
      this.error = null;
      // An announced record is on disk before its push, so a page that lacks it means it is never listed.
      this.syncedThrough = Math.max(this.syncedThrough, target);
    } catch (error) {
      // Loaded steps stay on screen, and only an interrupted reload has to start over.
      this.stale ||= reloading;
      this.error = error instanceof Error ? error.message : String(error);
      if (!this.records.length) this.phase = 'failed';
    }
  }

  /** Reads back as far as the reader had already loaded, so earlier pages survive an engine restart. */
  private async reload(): Promise<void> {
    const oldest = this.records[0]?.seq ?? Infinity;
    let page = await this.source.page({ turns: PAGE_TURNS, maxRecords: PAGE_RECORDS });
    const reached = lastSeq(page) ?? 0;
    const fetched = [...page.records];
    let before = olderThan(page);
    while (before !== null && before > oldest) {
      page = await this.source.page({ turns: PAGE_TURNS, maxRecords: PAGE_RECORDS, beforeSeq: before });
      fetched.push(...page.records);
      before = olderThan(page);
    }
    this.records = [];
    this.merge(fetched);
    this.earlierBefore = before;
    this.syncedThrough = reached;
  }

  private async fetchTail(): Promise<void> {
    const known = this.syncedThrough;
    let page = await this.source.page({ turns: PAGE_TURNS, maxRecords: Math.min(PAGE_RECORDS, this.announced - known + TAIL_MARGIN) });
    // `max_seq` is read after the page is cut and can be ahead of it; only delivered records count.
    const reached = lastSeq(page) ?? known;
    const fetched = [...page.records];
    // The engine pages backwards from the end, so a tail longer than one page is walked down until
    // it meets what is already loaded.
    let before = olderThan(page);
    while (before !== null && before > known + 1) {
      page = await this.source.page({ turns: PAGE_TURNS, maxRecords: PAGE_RECORDS, beforeSeq: before });
      fetched.push(...page.records);
      before = olderThan(page);
    }
    this.merge(fetched);
    this.syncedThrough = Math.max(known, reached);
  }

  private merge(records: TranscriptRecord[]): void {
    const bySeq = new Map(this.records.map((record) => [record.seq, record]));
    // A record never changes once written; keeping the loaded object keeps what is cached on it.
    for (const record of records) if (!bySeq.has(record.seq)) bySeq.set(record.seq, record);
    this.records = [...bySeq.values()].sort((left, right) => left.seq - right.seq);
  }
}

function lastSeq(page: TranscriptPage): number | undefined {
  return page.records[page.records.length - 1]?.seq;
}

/**
 * Where the next older page ends, or null at the start of the log. The engine omits the pointer when a
 * page of the first turn happens to begin with a record that has no turn id; but only the opening
 * record of a turn can be the very first one, so any other first record has something before it.
 */
function olderThan(page: TranscriptPage): number | null {
  const first = page.records[0];
  if (page.next_before_seq != null) return page.next_before_seq;
  return first && first.kind !== 'turn_start' ? first.seq : null;
}
