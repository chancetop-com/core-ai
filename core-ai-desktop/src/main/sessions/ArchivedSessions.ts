// Conversations the user put away. Only the sidebar hides them: their files stay where the engine keeps
// them, and a session that starts working again leaves the archive by itself. Entries go by session id
// alone, so renaming or moving a project folder does not bring its archived conversations back.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import path from 'node:path';

export interface ArchivedSession {
  sessionId: string;
  /** The title when it was archived; reading it from every transcript would slow down each listing. */
  title: string | null;
  archivedAt: number;
}

export interface ArchivedSessionsOptions {
  file: string;
  now?: () => number;
  log?: (line: string) => void;
}

const FILE_VERSION = 1;

export class ArchivedSessions {
  private readonly entries = new Map<string, ArchivedSession>();

  constructor(private readonly options: ArchivedSessionsOptions) {
    this.load();
  }

  has(sessionId: string): boolean {
    return this.entries.has(sessionId);
  }

  /** False when the change could not be written: it would silently come undone at the next start. */
  add(sessionId: string, title: string | null): boolean {
    if (this.entries.has(sessionId)) return true;
    this.entries.set(sessionId, { sessionId, title, archivedAt: (this.options.now ?? Date.now)() });
    if (this.save()) return true;
    this.entries.delete(sessionId);
    return false;
  }

  /** A rename that was still on its way to the disk when the session was archived. */
  retitle(sessionId: string, title: string): void {
    const entry = this.entries.get(sessionId);
    if (!entry || entry.title === title) return;
    entry.title = title;
    this.save();
  }

  /** The user takes a session out of the archive. False when that could not be written; it stays archived then. */
  restore(sessionId: string): boolean {
    const entry = this.entries.get(sessionId);
    if (!entry) return true;
    this.entries.delete(sessionId);
    if (this.save()) return true;
    this.entries.set(sessionId, entry);
    return false;
  }

  /** The session was deleted or works again, so it leaves the archive in any case. True when it was archived. */
  remove(sessionId: string): boolean {
    if (!this.entries.delete(sessionId)) return false;
    this.save();
    return true;
  }

  /** Splits the sessions of one workspace; the archived ones come most recently archived first. */
  split<T extends { id: string }>(sessions: T[]): { listed: T[]; archived: ArchivedSession[] } {
    const archived = sessions.flatMap((session) => this.entries.get(session.id) ?? []);
    return {
      listed: sessions.filter((session) => !this.entries.has(session.id)),
      archived: archived.sort((a, b) => b.archivedAt - a.archivedAt).map((entry) => ({ ...entry })),
    };
  }

  private load(): void {
    let parsed: { version?: unknown; sessions?: unknown };
    try {
      parsed = JSON.parse(readFileSync(this.options.file, 'utf8')) as typeof parsed;
    } catch {
      return; // nothing archived yet, or a file that cannot be read
    }
    if (parsed?.version !== FILE_VERSION || !Array.isArray(parsed.sessions)) return;
    for (const value of parsed.sessions as Array<Partial<ArchivedSession> | null>) {
      if (!value || typeof value.sessionId !== 'string' || !value.sessionId) continue;
      this.entries.set(value.sessionId, {
        sessionId: value.sessionId,
        title: typeof value.title === 'string' ? value.title : null,
        archivedAt: Number.isFinite(value.archivedAt) ? Number(value.archivedAt) : 0,
      });
    }
  }

  private save(): boolean {
    try {
      mkdirSync(path.dirname(this.options.file), { recursive: true });
      const temporary = `${this.options.file}.tmp`;
      writeFileSync(temporary, JSON.stringify({ version: FILE_VERSION, sessions: [...this.entries.values()] }, null, 2), 'utf8');
      renameSync(temporary, this.options.file);
      return true;
    } catch (error) {
      this.options.log?.(`could not write ${this.options.file}: ${error instanceof Error ? error.message : String(error)}`);
      return false;
    }
  }
}
