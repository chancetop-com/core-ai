// Stages user-picked files into the engine's per-session attachment staging directory and
// classifies each file into the app-server part type (image / pdf / file). The staging root
// (`~/.core-ai/app-server/staging/<sessionId>`) mirrors EngineSessionRegistry.stagingDir();
// session/send reads attachment paths only inside the workspace or that directory. The engine
// deletes the copies of chats that no longer exist when it starts (Housekeeping).
import { copyFile, mkdir, rmdir, unlink, writeFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';

export type AttachmentKind = 'image' | 'file' | 'pdf';

export interface StagedAttachment {
  /** Absolute path of the staged copy handed to the engine as part.path. */
  path: string;
  /** Original file name; the engine labels the attachment with it. */
  name: string;
  kind: AttachmentKind;
  size: number;
  /** The copy was there already; an earlier message of the chat may need it. */
  reused?: boolean;
  /** Data-URL image preview for the composer tile and the sent-message bubble (main process). */
  preview?: string;
}

export interface SkippedAttachment {
  name: string;
  reason: string;
}

export interface StageResult {
  attachments: StagedAttachment[];
  skipped: SkippedAttachment[];
}

/** In-memory bytes handed over by the renderer (clipboard paste) instead of a source path. */
export interface StagedBufferInput {
  name: string;
  data: ArrayBuffer;
}

const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp']);
export const MAX_IMAGE_BYTES = 50 * 1024 * 1024;
export const MAX_PDF_BYTES = 16 * 1024 * 1024;
export const MAX_FILE_BYTES = 100 * 1024 * 1024;

/**
 * Images and PDFs ride along as binary parts the model can see. Every other file is staged and
 * referenced by path: the engine inlines small text but never the bytes, so the agent opens the
 * file itself (spreadsheets, archives, office documents) — its type does not need to be known here.
 */
export function classifyAttachment(fileName: string): AttachmentKind {
  const extension = path.extname(fileName).slice(1).toLowerCase();
  if (IMAGE_EXTENSIONS.has(extension)) return 'image';
  if (extension === 'pdf') return 'pdf';
  return 'file';
}

/** Mirrors EngineSessionRegistry.stagingDir (the engine's user.home is the desktop home). */
export function stagingDirOf(stagingRoot: string, sessionId: string): string {
  return path.join(stagingRoot, sessionId);
}

type Inspected = { name: string; kind: AttachmentKind; size: number } | (SkippedAttachment & { folder?: boolean });

function inspect(source: string): Inspected {
  const name = path.basename(String(source ?? ''));
  if (!name) return { name: String(source ?? ''), reason: 'not a file' };
  const kind = classifyAttachment(name);
  try {
    const info = statSync(source);
    if (!info.isFile()) return { name, reason: 'not a file', folder: info.isDirectory() };
    return info.size > maxBytesOf(kind) ? { name, reason: sizeReasonOf(kind) } : { name, kind, size: info.size };
  } catch (error) {
    return { name, reason: `could not be read (${messageOf(error)})` };
  }
}

/** What stageAttachments would take, without copying: a chat is not started for files that cannot be sent. */
export function checkAttachments(sourcePaths: string[]): { paths: string[]; folders: string[]; skipped: SkippedAttachment[] } {
  const result = { paths: [] as string[], folders: [] as string[], skipped: [] as SkippedAttachment[] };
  for (const source of sourcePaths) {
    const file = inspect(source);
    if (!('reason' in file)) result.paths.push(source);
    else if (file.folder) result.folders.push(source);
    else result.skipped.push(file);
  }
  return result;
}

export async function stageAttachments(stagingRoot: string, sessionId: string, sourcePaths: string[]): Promise<StageResult> {
  const dir = stagingDirOf(stagingRoot, sessionId);
  const attachments: StagedAttachment[] = [];
  const skipped: SkippedAttachment[] = [];
  for (const source of sourcePaths) {
    const file = inspect(source);
    if ('reason' in file) {
      skipped.push({ name: file.name, reason: file.reason });
      continue;
    }
    const { name, kind, size } = file;
    try {
      await mkdir(dir, { recursive: true });
      const target = uniqueTarget(dir, name, size, () => hashFile(source));
      const reused = existsSync(target);
      if (!reused) await copyFile(source, target);
      attachments.push({ path: target, name, kind, size, reused });
    } catch (error) {
      skipped.push({ name, reason: `could not be staged (${messageOf(error)})` });
    }
  }
  return { attachments, skipped };
}

/** Stages pasted bytes under the same name/type/size/reuse rules as picked files. */
export async function stageBuffers(stagingRoot: string, sessionId: string, inputs: StagedBufferInput[]): Promise<StageResult> {
  const dir = stagingDirOf(stagingRoot, sessionId);
  const attachments: StagedAttachment[] = [];
  const skipped: SkippedAttachment[] = [];
  for (const input of inputs) {
    const requested = String(input?.name ?? '').trim();
    const name = path.basename(requested.replace(/\\/g, '/')).replace(/[\u0000-\u001f]/g, '');
    if (!name || name === '.' || name === '..') {
      skipped.push({ name: requested, reason: 'not a file' });
      continue;
    }
    const kind = classifyAttachment(name);
    const data = input?.data;
    if (!(data instanceof ArrayBuffer)) {
      skipped.push({ name, reason: 'could not be staged (missing data)' });
      continue;
    }
    if (data.byteLength > maxBytesOf(kind)) {
      skipped.push({ name, reason: sizeReasonOf(kind) });
      continue;
    }
    try {
      await mkdir(dir, { recursive: true });
      const buf = Buffer.from(data);
      const target = uniqueTarget(dir, name, data.byteLength, () => hashBuffer(buf));
      const reused = existsSync(target);
      if (!reused) await writeFile(target, buf);
      attachments.push({ path: target, name, kind, size: data.byteLength, reused });
    } catch (error) {
      skipped.push({ name, reason: `could not be staged (${messageOf(error)})` });
    }
  }
  return { attachments, skipped };
}

export async function removeStaged(stagingRoot: string, stagedPath: string): Promise<boolean> {
  const root = path.resolve(stagingRoot);
  const target = path.resolve(String(stagedPath ?? ''));
  if (!target.startsWith(root + path.sep)) return false;
  try {
    await unlink(target);
    await rmdir(path.dirname(target)).catch(() => undefined); // refused while other copies are in there
    return true;
  } catch {
    return false;
  }
}

function maxBytesOf(kind: AttachmentKind): number {
  if (kind === 'file') return MAX_FILE_BYTES;
  return kind === 'pdf' ? MAX_PDF_BYTES : MAX_IMAGE_BYTES;
}

function sizeReasonOf(kind: AttachmentKind): string {
  if (kind === 'file') return 'larger than 100 MB';
  return kind === 'pdf' ? 'larger than 16 MB' : 'larger than 50 MB';
}

/** Reuses an identical-content copy from an earlier pick; otherwise appends -2, -3… to the name. */
function uniqueTarget(dir: string, name: string, size: number, getHash: () => string | null): string {
  let sourceHash: string | null | undefined;
  const matchesExisting = (candidate: string): boolean => {
    if (!existsSync(candidate)) return true;
    if (sizeOf(candidate) !== size) return false;
    if (sourceHash === undefined) sourceHash = getHash();
    const existingHash = hashFile(candidate);
    return Boolean(sourceHash && existingHash && sourceHash === existingHash);
  };
  const direct = path.join(dir, name);
  if (matchesExisting(direct)) return direct;
  const parsed = path.parse(name);
  for (let counter = 2; counter < 1000; counter += 1) {
    const candidate = path.join(dir, `${parsed.name}-${counter}${parsed.ext}`);
    if (matchesExisting(candidate)) return candidate;
  }
  return direct;
}

function hashBuffer(data: Buffer): string {
  return createHash('sha256').update(data).digest('hex');
}

function hashFile(file: string): string | null {
  try {
    return hashBuffer(readFileSync(file));
  } catch {
    return null;
  }
}

function sizeOf(file: string): number {
  try {
    return statSync(file).size;
  } catch {
    return -1;
  }
}

function messageOf(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
