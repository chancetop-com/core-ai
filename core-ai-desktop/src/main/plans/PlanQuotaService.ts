// Serves plan readings to the Usage page. A reading starts a vendor CLI and asks that vendor's server,
// so it happens only when someone looks at the page, and a recent answer is reused.
import type { PlanId, PlanInfo, PlanQuota, PlanReading } from '../../shared/planQuota';
import type { CliRunner } from './cliSession';
import type { PlanReader } from './planReaders';

export interface PlanQuotaOptions {
  readers: readonly PlanReader[];
  resolve: (executable: string) => string | null;
  run: CliRunner;
  now?: () => number;
}

const FRESH_MS = 5 * 60 * 1000;
const RETRY_MS = 60 * 1000;
/** How long the last good reading stands in for a failed refresh. */
const KEEP_MS = 60 * 60 * 1000;

export class PlanQuotaService {
  private readonly now: () => number;
  private readonly latest = new Map<PlanId, { quota: PlanQuota; triedAt: number }>();
  private readonly inFlight = new Map<PlanId, Promise<PlanQuota>>();

  constructor(private readonly options: PlanQuotaOptions) {
    this.now = options.now ?? Date.now;
  }

  installed(): PlanInfo[] {
    return this.options.readers
      .filter((reader) => this.options.resolve(reader.executable) !== null)
      .map(({ id, name, signIn }) => ({ id, name, signIn }));
  }

  async read(id: unknown, force: boolean): Promise<PlanQuota | null> {
    const reader = this.options.readers.find((entry) => entry.id === id);
    if (!reader) return null;
    const running = this.inFlight.get(reader.id);
    if (running) return running;
    const cached = this.latest.get(reader.id);
    if (!force && cached && this.isFresh(cached.quota, cached.triedAt)) return cached.quota;
    const pass = this.fetch(reader).finally(() => this.inFlight.delete(reader.id));
    this.inFlight.set(reader.id, pass);
    return pass;
  }

  private async fetch(reader: PlanReader): Promise<PlanQuota> {
    const file = this.options.resolve(reader.executable);
    let reading: PlanReading;
    try {
      reading = file ? await reader.read(file, this.options.run) : { state: 'error', message: `${reader.executable} is no longer installed` };
    } catch (error) {
      reading = { state: 'error', message: error instanceof Error ? error.message : String(error) };
    }
    const now = this.now();
    const previous = this.latest.get(reader.id)?.quota;
    const quota: PlanQuota = reading.state === 'error' && previous?.reading.state === 'ok' && now - previous.fetchedAt < KEEP_MS
      ? { ...previous, refreshError: reading.message }
      : { id: reader.id, reading, fetchedAt: now, refreshError: null };
    this.latest.set(reader.id, { quota, triedAt: now });
    return quota;
  }

  private isFresh(quota: PlanQuota, triedAt: number): boolean {
    const { reading } = quota;
    const age = this.now() - triedAt;
    if (reading.state !== 'ok' || quota.refreshError) return age < RETRY_MS;
    // A window that has reset since makes the whole reading wrong, however recent it is.
    const reset = reading.groups.some((group) => group.windows.some((window) => window.resetsAt !== null && window.resetsAt <= this.now()));
    return !reset && age < FRESH_MS;
  }
}
