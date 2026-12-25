// Local usage ledger: one row per agent turn with counts only — never prompts, answers or titles.
// It outlives the transcripts it was read from, because deleting a session does not refund its tokens.
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import type { TurnRecord } from './transcriptUsage';

export interface UsageSource {
  /** Directory name under ~/.core-ai/sessions: one per workspace. */
  dir: string;
  sessionId: string;
}

export interface SourceProgress {
  offset: number;
  size: number;
}

export interface StoredTurn {
  dir: string;
  sessionId: string;
  turnId: string;
  startedAt: number;
  model: string | null;
  connection: string | null;
  automatic: boolean;
  /** Null until the turn reports a result. */
  status: 'completed' | 'failed' | 'cancelled' | null;
  /** The session went on to a later turn, so a missing result will never arrive. */
  superseded: boolean;
  durationMs: number | null;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
}

export type ConnectionResolver = (model: string | null, startedAt: number) => string | null;

type Row = Record<string, unknown>;

export class UsageStore {
  static open(file: string): UsageStore {
    mkdirSync(path.dirname(file), { recursive: true });
    const db = new DatabaseSync(file);
    db.exec('PRAGMA journal_mode = WAL');
    db.exec('PRAGMA synchronous = NORMAL');
    db.exec(`
      CREATE TABLE IF NOT EXISTS usage_sources (
        dir TEXT NOT NULL,
        session_id TEXT NOT NULL,
        read_offset INTEGER NOT NULL,
        seen_size INTEGER NOT NULL,
        PRIMARY KEY (dir, session_id)
      );
      CREATE TABLE IF NOT EXISTS usage_turns (
        dir TEXT NOT NULL,
        session_id TEXT NOT NULL,
        turn_id TEXT NOT NULL,
        started_at INTEGER NOT NULL,
        model TEXT,
        connection TEXT,
        automatic INTEGER NOT NULL DEFAULT 0,
        status TEXT,
        duration_ms INTEGER,
        input_tokens INTEGER NOT NULL DEFAULT 0,
        output_tokens INTEGER NOT NULL DEFAULT 0,
        cached_tokens INTEGER NOT NULL DEFAULT 0,
        cost_usd REAL NOT NULL DEFAULT 0,
        PRIMARY KEY (dir, session_id, turn_id)
      );
      CREATE INDEX IF NOT EXISTS usage_turns_started ON usage_turns(started_at);
      CREATE TABLE IF NOT EXISTS usage_projects (
        dir TEXT PRIMARY KEY,
        workspace TEXT NOT NULL
      );
    `);
    return new UsageStore(db);
  }

  private closed = false;

  private constructor(private readonly db: DatabaseSync) {}

  progress(source: UsageSource): SourceProgress | null {
    const row = this.db.prepare('SELECT read_offset, seen_size FROM usage_sources WHERE dir = ? AND session_id = ?')
      .get(source.dir, source.sessionId) as Row | undefined;
    return row ? { offset: Number(row.read_offset), size: Number(row.seen_size) } : null;
  }

  /** Turns and the offset they were read up to commit together, so a crash can neither skip nor repeat one. */
  apply(source: UsageSource, records: TurnRecord[], progress: SourceProgress, connectionOf: ConnectionResolver): void {
    this.tx(() => {
      const start = this.db.prepare(`
        INSERT INTO usage_turns (dir, session_id, turn_id, started_at, model, connection, automatic)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (dir, session_id, turn_id) DO NOTHING
      `);
      const end = this.db.prepare(`
        INSERT INTO usage_turns (dir, session_id, turn_id, started_at, status, duration_ms,
          input_tokens, output_tokens, cached_tokens, cost_usd)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (dir, session_id, turn_id) DO UPDATE SET
          status = excluded.status,
          duration_ms = COALESCE(excluded.duration_ms, ? - usage_turns.started_at),
          input_tokens = excluded.input_tokens,
          output_tokens = excluded.output_tokens,
          cached_tokens = excluded.cached_tokens,
          cost_usd = excluded.cost_usd
      `);
      for (const record of records) {
        if (record.kind === 'start') {
          start.run(source.dir, source.sessionId, record.turnId, record.at, record.model,
            connectionOf(record.model, record.at), record.automatic ? 1 : 0);
        } else {
          // The start line can be lost to a crash; the turn still spent its tokens.
          end.run(source.dir, source.sessionId, record.turnId, record.at - (record.durationMs ?? 0), record.status,
            record.durationMs, record.inputTokens, record.outputTokens, record.cachedTokens, record.costUsd, record.at);
        }
      }
      this.db.prepare(`
        INSERT INTO usage_sources (dir, session_id, read_offset, seen_size) VALUES (?, ?, ?, ?)
        ON CONFLICT (dir, session_id) DO UPDATE SET read_offset = excluded.read_offset, seen_size = excluded.seen_size
      `).run(source.dir, source.sessionId, progress.offset, progress.size);
    });
  }

  /** Keeps the last known path of every project, so its name survives the workspace's own cleanup. */
  rememberProjects(workspaces: ReadonlyMap<string, string>): void {
    this.tx(() => {
      const upsert = this.db.prepare(`
        INSERT INTO usage_projects (dir, workspace) VALUES (?, ?)
        ON CONFLICT (dir) DO UPDATE SET workspace = excluded.workspace WHERE workspace <> excluded.workspace
      `);
      for (const [dir, workspace] of workspaces) upsert.run(dir, workspace);
    });
  }

  projects(): Array<{ dir: string; workspace: string | null }> {
    const rows = this.db.prepare(`
      SELECT t.dir AS dir, p.workspace AS workspace FROM (SELECT DISTINCT dir FROM usage_turns) t
      LEFT JOIN usage_projects p ON p.dir = t.dir ORDER BY t.dir
    `).all() as Row[];
    return rows.map((row) => ({ dir: String(row.dir), workspace: textOrNull(row.workspace) }));
  }

  firstUsedAt(dir: string | null): number | null {
    const row = this.db.prepare('SELECT MIN(started_at) AS first FROM usage_turns WHERE ?1 IS NULL OR dir = ?1')
      .get(dir) as Row | undefined;
    return typeof row?.first === 'number' ? row.first : null;
  }

  /** Newest first. */
  turns(since: number | null, dir: string | null): StoredTurn[] {
    const rows = this.db.prepare(`
      SELECT *, LEAD(turn_id) OVER (PARTITION BY dir, session_id ORDER BY started_at, rowid) IS NOT NULL AS superseded
      FROM usage_turns WHERE started_at >= ?1 AND (?2 IS NULL OR dir = ?2)
      ORDER BY started_at DESC, rowid DESC
    `).all(since ?? 0, dir) as Row[];
    return rows.map((row) => ({
      dir: String(row.dir),
      sessionId: String(row.session_id),
      turnId: String(row.turn_id),
      startedAt: Number(row.started_at),
      model: textOrNull(row.model),
      connection: textOrNull(row.connection),
      automatic: row.automatic === 1,
      status: textOrNull(row.status) as StoredTurn['status'],
      superseded: row.superseded === 1,
      durationMs: typeof row.duration_ms === 'number' ? row.duration_ms : null,
      inputTokens: Number(row.input_tokens),
      outputTokens: Number(row.output_tokens),
      cachedTokens: Number(row.cached_tokens),
      costUsd: Number(row.cost_usd),
    }));
  }

  get isClosed(): boolean {
    return this.closed;
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.db.close();
  }

  private tx(work: () => void): void {
    this.db.exec('BEGIN IMMEDIATE');
    try {
      work();
      this.db.exec('COMMIT');
    } catch (error) {
      this.db.exec('ROLLBACK');
      throw error;
    }
  }
}

function textOrNull(value: unknown): string | null {
  return typeof value === 'string' && value ? value : null;
}
