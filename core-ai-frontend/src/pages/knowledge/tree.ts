import type { KnowledgeDocumentSummaryView, KnowledgeRole } from '../../api/knowledge';

export interface KnowledgeTreeFolder {
  kind: 'folder';
  name: string;
  path: string;
  children: KnowledgeTreeNode[];
  docCount: number;
  staleCount: number;
}

export interface KnowledgeTreeFile {
  kind: 'file';
  name: string;
  doc: KnowledgeDocumentSummaryView;
}

export type KnowledgeTreeNode = KnowledgeTreeFolder | KnowledgeTreeFile;

export function buildKnowledgeTree(docs: KnowledgeDocumentSummaryView[]): KnowledgeTreeNode[] {
  interface MutableFolder {
    name: string;
    path: string;
    folders: Map<string, MutableFolder>;
    files: KnowledgeTreeFile[];
  }

  const root: MutableFolder = { name: '', path: '/', folders: new Map(), files: [] };

  for (const doc of docs) {
    const cleaned = doc.path.replace(/^\/+/, '');
    const parts = cleaned.split('/').filter(Boolean);
    if (parts.length === 0) continue;

    let current = root;
    for (let i = 0; i < parts.length - 1; i++) {
      const seg = parts[i];
      let child = current.folders.get(seg);
      if (!child) {
        const folderPath = `${current.path === '/' ? '' : current.path}/${seg}/`;
        child = { name: seg, path: folderPath, folders: new Map(), files: [] };
        current.folders.set(seg, child);
      }
      current = child;
    }
    current.files.push({
      kind: 'file',
      name: parts[parts.length - 1],
      doc,
    });
  }

  function finalize(folder: MutableFolder): KnowledgeTreeNode[] {
    const folderNodes: KnowledgeTreeFolder[] = Array.from(folder.folders.values())
      .sort((a, b) => a.name.localeCompare(b.name))
      .map(sub => {
        const children = finalize(sub);
        let docCount = 0;
        let staleCount = 0;
        for (const child of children) {
          if (child.kind === 'folder') {
            docCount += child.docCount;
            staleCount += child.staleCount;
          } else {
            docCount += 1;
            if (child.doc.stale) staleCount += 1;
          }
        }
        return {
          kind: 'folder',
          name: sub.name,
          path: sub.path,
          children,
          docCount,
          staleCount,
        };
      });

    const fileNodes = [...folder.files].sort((a, b) => {
      if (a.doc.pinned !== b.doc.pinned) return a.doc.pinned ? -1 : 1;
      return a.doc.path.localeCompare(b.doc.path);
    });

    return [...folderNodes, ...fileNodes];
  }

  return finalize(root);
}

export function slugifyTitleToPath(title: string, folderPrefix = '/'): string {
  const cleanPrefix = folderPrefix.startsWith('/') ? folderPrefix : `/${folderPrefix}`;
  const dir = cleanPrefix.endsWith('/') ? cleanPrefix : `${cleanPrefix}/`;
  const normalized = title
    .trim()
    .normalize('NFC')
    .replace(/\.md$/i, '')
    .replace(/[\\/:*?"<>|#%?]+/g, '-')
    .replace(/\s+/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-+|-+$/g, '');
  const slug = normalized || 'untitled';
  return `${dir}${slug}.md`;
}

export function normalizeDocPath(rawPath: string): string {
  let value = rawPath.trim().normalize('NFC').replace(/\\/g, '/');
  if (!value.startsWith('/')) value = `/${value}`;
  value = value.replace(/\/+/g, '/');
  if (!value.toLowerCase().endsWith('.md')) value = `${value}.md`;
  return value;
}

export interface HandbookRegistryRef {
  kind: 'agent' | 'skill';
  name: string;
}

export function extractHandbookRegistryRef(path: string, content: string): HandbookRegistryRef | null {
  const head = content.split(/\r?\n/).slice(0, 15).join('\n');
  const agentMatch = head.match(/(?:^|[\s\-*•])agent\s*[:：]\s*`?([A-Za-z0-9._:/-]+)`?/im);
  if (agentMatch) return { kind: 'agent', name: agentMatch[1] };

  const skillMatch = head.match(/(?:^|[\s\-*•])skill\s*[:：]\s*`?([A-Za-z0-9._:/-]+)`?/im);
  if (skillMatch) return { kind: 'skill', name: skillMatch[1] };

  const lowerPath = path.toLowerCase();
  if (lowerPath.startsWith('/agents/')) {
    const file = path.slice('/agents/'.length).replace(/\.md$/i, '');
    if (file && !file.includes('/')) return { kind: 'agent', name: file };
  }
  if (lowerPath.startsWith('/skills/')) {
    const file = path.slice('/skills/'.length).replace(/\.md$/i, '');
    if (file && !file.includes('/')) return { kind: 'skill', name: file };
  }
  return null;
}

export function canEditKnowledge(role?: KnowledgeRole, isPlatformAdmin = false): boolean {
  return isPlatformAdmin || role === 'OWNER' || role === 'ADMIN' || role === 'EDITOR';
}

export function canAdminKnowledge(role?: KnowledgeRole, isPlatformAdmin = false): boolean {
  return isPlatformAdmin || role === 'OWNER' || role === 'ADMIN';
}

export function formatCitationRef(kbId: string, docId: string, version: number): string {
  return `kb:${kbId}:${docId}@v${version}`;
}

export function stripLeadingMatchingH1(title: string, content: string): string {
  const match = content.match(/^\s*#\s+([^\r\n]+)(?:\r?\n|$)/);
  if (!match) return content;
  if (match[1].trim().toLowerCase() !== title.trim().toLowerCase()) return content;
  return content.slice(match[0].length).replace(/^\r?\n/, '');
}

export interface SpaceHealthSummary {
  totalDocs: number;
  publishedDocs: number;
  draftDocs: number;
  externalDocs: number;
  pinnedDocs: KnowledgeDocumentSummaryView[];
  pinnedChars: number;
  staleDocs: KnowledgeDocumentSummaryView[];
  zombieDocs: KnowledgeDocumentSummaryView[];
  topReadDocs: KnowledgeDocumentSummaryView[];
  totalReads: number;
}

const THIRTY_DAYS_MS = 30 * 24 * 60 * 60 * 1000;

export function computeSpaceHealth(docs: KnowledgeDocumentSummaryView[], nowMs = Date.now()): SpaceHealthSummary {
  const active = docs.filter(d => d.status !== 'ARCHIVED');
  const published = active.filter(d => d.status === 'PUBLISHED');
  const draftDocs = active.filter(d => d.status === 'DRAFT').length;
  const externalDocs = active.filter(d => d.managed_by === 'EXTERNAL').length;
  const pinnedDocs = published
    .filter(d => d.pinned)
    .sort((a, b) => a.pinned_priority - b.pinned_priority || a.path.localeCompare(b.path));
  const pinnedChars = pinnedDocs.reduce((sum, d) => sum + (d.char_count || 0), 0);
  const staleDocs = active
    .filter(d => d.stale)
    .sort((a, b) => (b.read_count || 0) - (a.read_count || 0));

  const zombieDocs = published
    .filter(d => {
      if ((d.read_count || 0) === 0) {
        const updatedMs = Date.parse(d.updated_at);
        return Number.isNaN(updatedMs) || nowMs - updatedMs >= THIRTY_DAYS_MS;
      }
      if (!d.last_read_at) return false;
      const lastMs = Date.parse(d.last_read_at);
      return !Number.isNaN(lastMs) && nowMs - lastMs >= THIRTY_DAYS_MS;
    })
    .sort((a, b) => Date.parse(a.last_read_at || a.updated_at) - Date.parse(b.last_read_at || b.updated_at));

  const topReadDocs = [...published]
    .filter(d => (d.read_count || 0) > 0)
    .sort((a, b) => (b.read_count || 0) - (a.read_count || 0))
    .slice(0, 10);

  const totalReads = active.reduce((sum, d) => sum + (d.read_count || 0), 0);

  return {
    totalDocs: active.length,
    publishedDocs: published.length,
    draftDocs,
    externalDocs,
    pinnedDocs,
    pinnedChars,
    staleDocs,
    zombieDocs,
    topReadDocs,
    totalReads,
  };
}

export interface ConflictLine {
  kind: 'same' | 'yours' | 'server';
  text: string;
}

export function buildLineDiffPreview(serverText: string, localText: string): ConflictLine[] {
  const sLines = serverText.split(/\r?\n/);
  const lLines = localText.split(/\r?\n/);
  const result: ConflictLine[] = [];
  const max = Math.max(sLines.length, lLines.length);
  for (let i = 0; i < max; i++) {
    const s = sLines[i];
    const l = lLines[i];
    if (s === l) {
      if (s !== undefined) result.push({ kind: 'same', text: s });
    } else {
      if (s !== undefined) result.push({ kind: 'server', text: s });
      if (l !== undefined) result.push({ kind: 'yours', text: l });
    }
  }
  return result;
}
