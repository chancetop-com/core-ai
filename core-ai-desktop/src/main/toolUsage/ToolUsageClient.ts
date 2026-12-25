// Main-process side of the tool usage worker: starts it on demand and matches answers to requests.
import type { ToolUsageReport } from '../../shared/toolUsage';
import type { WorkerMessage, WorkerRequest } from './worker';

export interface WorkerHandle {
  postMessage(message: WorkerRequest): void;
  onMessage(listener: (message: WorkerMessage) => void): void;
  onExit(listener: () => void): void;
  kill(): void;
}

export class ToolUsageClient {
  private worker: WorkerHandle | null = null;
  private nextId = 1;
  private readonly waiting = new Map<number, { resolve: (report: ToolUsageReport) => void; reject: (error: Error) => void }>();

  constructor(private readonly start: () => WorkerHandle, private readonly onUpdated: () => void) {}

  report(since: number | null): Promise<ToolUsageReport> {
    return new Promise((resolve, reject) => {
      const id = this.nextId++;
      this.waiting.set(id, { resolve, reject });
      this.running().postMessage({ id, since });
    });
  }

  close(): void {
    this.worker?.kill();
  }

  private running(): WorkerHandle {
    if (this.worker) return this.worker;
    const worker = this.start();
    this.worker = worker;
    worker.onMessage((message) => {
      if ('updated' in message) {
        this.onUpdated();
        return;
      }
      this.waiting.get(message.id)?.resolve(message.report);
      this.waiting.delete(message.id);
    });
    worker.onExit(() => {
      if (this.worker !== worker) return;
      this.worker = null;
      for (const { reject } of this.waiting.values()) reject(new Error('the usage reader stopped'));
      this.waiting.clear();
    });
    return worker;
  }
}
