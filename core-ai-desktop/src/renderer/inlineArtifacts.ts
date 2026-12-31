// Pure helpers for surfacing submitted/generated artifacts directly inside the chat transcript so
// users can see, inspect, zoom and copy generated images even when the right side panel is closed.
import { workspaceRelativePath } from './localPaths';

export interface InlineArtifactRecord {
  path: string;
  name: string;
  kind: string;
  size: number;
  contentType: string | null;
  createdAt: string | null;
  tool: string | null;
}

const IMAGE_EXT_RE = /\.(png|jpe?g|gif|webp|bmp|svg|ico)$/i;
const VIDEO_EXT_RE = /\.(mp4|webm|ogv|mov|m4v)$/i;
const INTERNAL_TASK_ARTIFACT_RE = /^(?:\.core-ai\/)?tasks\/[^/]+\.output$/i;

export function baseNameOfPath(filePath: string): string {
  const parts = filePath.split(/[\\/]/);
  return parts[parts.length - 1] || filePath;
}

export function isInternalTaskArtifactPath(filePath: string): boolean {
  const normalized = filePath.replace(/\\/g, '/').replace(/^\/+/, '');
  return INTERNAL_TASK_ARTIFACT_RE.test(normalized);
}

export function isPreviewableImageArtifact(pathOrName: string, contentType?: string | null): boolean {
  if (contentType && contentType.toLowerCase().startsWith('image/')) return true;
  return IMAGE_EXT_RE.test(pathOrName);
}

export function isPreviewableVideoArtifact(pathOrName: string, contentType?: string | null): boolean {
  if (contentType && contentType.toLowerCase().startsWith('video/')) return true;
  return VIDEO_EXT_RE.test(pathOrName);
}

/** Parses the JSON payload of an `artifact` custom event or transcript record. */
export function parseArtifactCustomData(raw: string | undefined | null): InlineArtifactRecord | null {
  if (!raw || typeof raw !== 'string') return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
  const payload = parsed as Record<string, unknown>;
  const filePath = typeof payload.path === 'string' ? payload.path.trim() : '';
  if (!filePath || isInternalTaskArtifactPath(filePath)) return null;
  const name = typeof payload.name === 'string' && payload.name.trim()
    ? payload.name.trim()
    : baseNameOfPath(filePath);
  const size = Number(payload.size ?? 0);
  return {
    path: filePath,
    name,
    kind: typeof payload.kind === 'string' && payload.kind ? payload.kind : 'file',
    size: Number.isFinite(size) && size >= 0 ? size : 0,
    contentType: typeof payload.contentType === 'string' && payload.contentType ? payload.contentType : null,
    createdAt: typeof payload.createdAt === 'string' && payload.createdAt ? payload.createdAt : null,
    tool: typeof payload.tool === 'string' && payload.tool ? payload.tool : null,
  };
}

/** Keeps the latest record per path while preserving first-seen order so updates refresh in place. */
export function dedupeInlineArtifacts<T extends { path: string }>(entries: T[]): T[] {
  const indexByPath = new Map<string, number>();
  const result: T[] = [];
  for (const entry of entries) {
    const existingIndex = indexByPath.get(entry.path);
    if (existingIndex === undefined) {
      indexByPath.set(entry.path, result.length);
      result.push(entry);
    } else {
      result[existingIndex] = entry;
    }
  }
  return result;
}

/**
 * Resolves an inline code span or markdown link text to a workspace-relative image path candidate
 * (for matching against registered workspace artifacts). Non-image paths, multiline snippets and
 * paths escaping the workspace are ignored.
 */
export function extractImageArtifactCandidate(workspace: string | null, rawText: string | null | undefined): string | null {
  if (!workspace || !rawText) return null;
  const trimmed = rawText.trim();
  if (!trimmed || trimmed.length > 512 || /[\r\n]/.test(trimmed)) return null;
  const relative = workspaceRelativePath(workspace, trimmed);
  if (!relative || !IMAGE_EXT_RE.test(relative)) return null;
  return relative;
}
