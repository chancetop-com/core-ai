// Utility process entry: the first scan reads gigabytes of session records, which would freeze the
// window if it ran in the main process. Started with the ledger file as its only argument.
import os from 'node:os';
import type { ToolUsageReport } from '../../shared/toolUsage';
import { defaultRoots, ToolUsageLedger } from './ToolUsageLedger';

export type WorkerRequest = { id: number; since: number | null };
export type WorkerMessage = { id: number; report: ToolUsageReport } | { updated: true };

const RESCAN_MS = 60_000;
const PROGRESS_MS = 3_000;
const IDLE_EXIT_MS = 2 * 60_000;

const port = (process as unknown as { parentPort: {
  on(event: 'message', listener: (message: { data: WorkerRequest }) => void): void;
  postMessage(message: WorkerMessage): void;
} }).parentPort;
const ledger = ToolUsageLedger.open(process.argv[2]);
const roots = defaultRoots(os.homedir(), process.env);
let unreadable: ToolUsageReport['unreadable'] = [];
let scanning = false;
let scannedAt = 0;
let idle = setTimeout(() => process.exit(0), IDLE_EXIT_MS);

try {
  os.setPriority(os.constants.priority.PRIORITY_BELOW_NORMAL);
} catch {
  // Not permitted everywhere; the scan is then merely less polite.
}

port.on('message', ({ data }) => {
  if (!scanning && Date.now() - scannedAt > RESCAN_MS) void scan();
  else rest();
  port.postMessage({ id: data.id, report: { rows: ledger.models(data.since), scanning, unreadable } });
});

async function scan(): Promise<void> {
  scanning = true;
  clearTimeout(idle);
  let reportedAt = Date.now();
  try {
    ({ unreadable } = await ledger.scan(roots, () => {
      if (Date.now() - reportedAt < PROGRESS_MS) return;
      reportedAt = Date.now();
      port.postMessage({ updated: true });
    }));
  } finally {
    scanning = false;
    scannedAt = Date.now();
    port.postMessage({ updated: true });
    rest();
  }
}

/** The ledger is on disk, so an unused process has nothing to keep. */
function rest(): void {
  if (scanning) return;
  clearTimeout(idle);
  idle = setTimeout(() => process.exit(0), IDLE_EXIT_MS);
}
