// Ledger of the model calls Claude Code, Codex and Antigravity recorded on this computer. Holds ids,
// times, model names and token counts; the conversations themselves are read past, never stored.
import { mkdirSync } from 'node:fs';
import { readdir, stat } from 'node:fs/promises';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import type { PlanId } from '../../shared/planQuota';
import type { ToolModelUsage } from '../../shared/toolUsage';
import { readLines } from '../io/jsonLines';
import { antigravityCalls } from './antigravityCalls';
import { claudeParser, codexParser, type ModelCall } from './calls';

export interface ToolRoots {
  /** Directories holding each tool's records; missing ones are skipped. */
  claude: string[];
  codex: string[];
  antigravity: string[];
}

export interface ScanResult {
  changed: boolean;
  unreadable: PlanId[];
}

interface SourceFile {
  tool: PlanId;
  file: string;
  /** Changes whenever the content may have. */
  stamp: string;
  modifiedAt: number;
}

interface Batch {
  calls: ModelCall[];
  /** Byte offset or generation index to continue from. */
  position: number;
  /** Model in force at that position, for formats that name it only when it changes. */
  model: string | null;
}

type Resume = Pick<Batch, 'position' | 'model'>;

const FLUSH_CALLS = 5_000;

export function defaultRoots(home: string, env: NodeJS.ProcessEnv): ToolRoots {
  const claude = env.CLAUDE_CONFIG_DIR || path.join(home, '.claude');
  const codex = env.CODEX_HOME || path.join(home, '.codex');
  return {
    claude: [path.join(claude, 'projects')],
    codex: [path.join(codex, 'sessions'), path.join(codex, 'archived_sessions')],
    antigravity: ['antigravity', 'antigravity-cli', 'antigravity-ide'].map((dir) => path.join(home, '.gemini', dir, 'conversations')),
  };
}

export class ToolUsageLedger {
  static open(file: string): ToolUsageLedger {
    mkdirSync(path.dirname(file), { recursive: true });
    const db = new DatabaseSync(file);
    db.exec('PRAGMA journal_mode = WAL');
    db.exec('PRAGMA synchronous = NORMAL');
    db.exec(`
      CREATE TABLE IF NOT EXISTS tool_files (
        file TEXT PRIMARY KEY,
        stamp TEXT NOT NULL,
        position INTEGER NOT NULL,
        model TEXT
      );
      CREATE TABLE IF NOT EXISTS tool_calls (
        tool TEXT NOT NULL,
        call_id TEXT NOT NULL,
        at INTEGER NOT NULL,
        model TEXT NOT NULL,
        input_tokens INTEGER NOT NULL,
        output_tokens INTEGER NOT NULL,
        cached_tokens INTEGER NOT NULL,
        PRIMARY KEY (tool, call_id)
      ) WITHOUT ROWID;
      CREATE INDEX IF NOT EXISTS tool_calls_at ON tool_calls(at);
    `);
    return new ToolUsageLedger(db);
  }

  private constructor(private readonly db: DatabaseSync) {}

  /** Reads everything new, latest files first so recent periods are complete soonest. */
  async scan(roots: ToolRoots, onProgress: () => void = () => undefined): Promise<ScanResult> {
    const files = (await Promise.all([
      listFiles('claude', roots.claude, '.jsonl'),
      listFiles('codex', roots.codex, '.jsonl'),
      listFiles('antigravity', roots.antigravity, '.db'),
    ])).flat().sort((a, b) => b.modifiedAt - a.modifiedAt);
    const unreadable = new Set<PlanId>();
    let changed = false;
    for (const source of files) {
      const seen = this.db.prepare('SELECT stamp, position, model FROM tool_files WHERE file = ?').get(source.file) as (Resume & { stamp: string }) | undefined;
      if (seen?.stamp === source.stamp) continue;
      try {
        await this.read(source, seen ?? { position: 0, model: null }, (batch, complete) => {
          this.commit(source, batch, complete);
          if (batch.calls.length === 0) return;
          changed = true;
          onProgress();
        });
      } catch (error) {
        // Deleted since it was listed; anything else means this tool's numbers cannot be complete.
        if ((error as NodeJS.ErrnoException).code !== 'ENOENT') unreadable.add(source.tool);
      }
    }
    return { changed, unreadable: [...unreadable] };
  }

  models(since: number | null): ToolModelUsage[] {
    const rows = this.db.prepare(`
      SELECT tool, model, COUNT(*) AS requests, SUM(input_tokens) AS input, SUM(output_tokens) AS output, SUM(cached_tokens) AS cached
      FROM tool_calls WHERE at >= ? GROUP BY tool, model
    `).all(since ?? 0) as Array<Record<string, unknown>>;
    return rows.map((row) => ({
      tool: row.tool as PlanId,
      model: String(row.model),
      requests: Number(row.requests),
      inputTokens: Number(row.input),
      outputTokens: Number(row.output),
      cachedTokens: Number(row.cached),
    }));
  }

  close(): void {
    this.db.close();
  }

  private async read(source: SourceFile, seen: Resume, commit: (batch: Batch, complete: boolean) => void): Promise<void> {
    if (source.tool === 'antigravity') {
      const { calls, nextIndex } = antigravityCalls(source.file, path.basename(source.file, '.db'), seen.position);
      commit({ calls, position: nextIndex, model: null }, true);
      return;
    }
    const { size } = await stat(source.file);
    const from: Resume = seen.position <= size ? seen : { position: 0, model: null };
    const parser = source.tool === 'claude' ? claudeParser() : codexParser(from.model);
    let calls: ModelCall[] = [];
    const position = await readLines(source.file, from.position, (line) => {
      const call = parser.parse(line);
      if (call) calls.push(call);
      if (calls.length < FLUSH_CALLS) return;
      // Calls are keyed by id, so rereading them after an interrupted scan changes nothing.
      commit({ ...from, calls }, false);
      calls = [];
    });
    commit({ calls, position, model: parser.model }, true);
  }

  private commit(source: SourceFile, batch: Batch, complete: boolean): void {
    this.db.exec('BEGIN IMMEDIATE');
    try {
      // The usage repeated for one message only grows, so the largest output is the final one.
      const upsert = this.db.prepare(`
        INSERT INTO tool_calls (tool, call_id, at, model, input_tokens, output_tokens, cached_tokens) VALUES (?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (tool, call_id) DO UPDATE SET
          model = excluded.model, input_tokens = excluded.input_tokens,
          output_tokens = excluded.output_tokens, cached_tokens = excluded.cached_tokens
        WHERE excluded.output_tokens >= tool_calls.output_tokens
      `);
      for (const call of batch.calls) {
        upsert.run(call.tool, call.id, Math.round(call.at), call.model, call.inputTokens, call.outputTokens, call.cachedTokens);
      }
      if (complete) {
        this.db.prepare(`
          INSERT INTO tool_files (file, stamp, position, model) VALUES (?, ?, ?, ?)
          ON CONFLICT (file) DO UPDATE SET stamp = excluded.stamp, position = excluded.position, model = excluded.model
        `).run(source.file, source.stamp, batch.position, batch.model);
      }
      this.db.exec('COMMIT');
    } catch (error) {
      this.db.exec('ROLLBACK');
      throw error;
    }
  }
}

async function listFiles(tool: PlanId, roots: string[], suffix: string): Promise<SourceFile[]> {
  const files: SourceFile[] = [];
  const walk = async (dir: string): Promise<void> => {
    const entries = await readdir(dir, { withFileTypes: true }).catch(() => []);
    for (const entry of entries) {
      const file = path.join(dir, entry.name);
      if (entry.isDirectory()) {
        await walk(file);
      } else if (entry.name.endsWith(suffix)) {
        const info = await stat(file).catch(() => null);
        if (!info) continue;
        // While a database is open its newest rows live in the write-ahead log.
        const log = tool === 'antigravity' ? await stat(`${file}-wal`).catch(() => null) : null;
        files.push({
          tool,
          file,
          stamp: [info.size, info.mtimeMs, log?.size ?? 0, log?.mtimeMs ?? 0].join(':'),
          modifiedAt: Math.max(info.mtimeMs, log?.mtimeMs ?? 0),
        });
      }
    }
  };
  for (const root of roots) await walk(root);
  return files;
}
