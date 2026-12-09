export interface KnowledgeCitationRef {
  raw: string;
  kbId: string;
  docId: string;
  version: number;
  startLine?: number;
  endLine?: number;
}

export interface KnowledgeProposalRef {
  raw: string;
  kbId: string;
  proposalId: string;
}

const CITATION_EXACT = /^kb:([^:\s]+):([^@\s]+)@v(\d+)(?:#L(\d+)(?:-L(\d+))?)?$/;
const CITATION_INLINE = /(`)?\b(kb:[A-Za-z0-9._-]+:[A-Za-z0-9._-]+@v\d+(?:#L\d+(?:-L\d+)?)?)\1/g;
const PROPOSAL_REF_PATTERN = /\bkb_proposal:([A-Za-z0-9._-]+):([A-Za-z0-9._-]+)\b/g;

export function extractKnowledgeProposalRefsFromText(text?: string | null): KnowledgeProposalRef[] {
  if (!text || !text.includes('kb_proposal:')) return [];
  const seen = new Set<string>();
  const refs: KnowledgeProposalRef[] = [];
  PROPOSAL_REF_PATTERN.lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = PROPOSAL_REF_PATTERN.exec(text)) !== null) {
    const key = `${match[1]}:${match[2]}`;
    if (seen.has(key)) continue;
    seen.add(key);
    refs.push({ raw: match[0], kbId: match[1], proposalId: match[2] });
  }
  return refs;
}

export function extractKnowledgeProposalRefs(
  tools?: Array<{ name?: string; result?: string | null }>,
  text?: string | null,
): KnowledgeProposalRef[] {
  const seen = new Set<string>();
  const refs: KnowledgeProposalRef[] = [];
  const addAll = (items: KnowledgeProposalRef[]) => {
    for (const item of items) {
      const key = `${item.kbId}:${item.proposalId}`;
      if (seen.has(key)) continue;
      seen.add(key);
      refs.push(item);
    }
  };
  if (tools) {
    for (const tool of tools) {
      if (tool.name === 'knowledge_propose' && tool.result) {
        addAll(extractKnowledgeProposalRefsFromText(tool.result));
      }
    }
  }
  addAll(extractKnowledgeProposalRefsFromText(text));
  return refs;
}

export function parseKnowledgeCitation(raw: string): KnowledgeCitationRef | null {
  const m = CITATION_EXACT.exec(raw.trim());
  if (!m) return null;
  const startLine = m[4] ? Number(m[4]) : undefined;
  const endLine = m[5] ? Number(m[5]) : startLine;
  return {
    raw: m[0],
    kbId: m[1],
    docId: m[2],
    version: Number(m[3]),
    startLine,
    endLine,
  };
}

export function buildKnowledgeCitationHref(ref: KnowledgeCitationRef): string {
  const qs = new URLSearchParams();
  qs.set('doc', ref.docId);
  qs.set('version', String(ref.version));
  if (ref.startLine !== undefined) qs.set('start', String(ref.startLine));
  if (ref.endLine !== undefined) qs.set('end', String(ref.endLine));
  return `/knowledge/${encodeURIComponent(ref.kbId)}?${qs.toString()}`;
}

export function parseKnowledgeCitationHref(href: string): KnowledgeCitationRef | null {
  if (!href.startsWith('/knowledge/')) return null;
  try {
    const url = new URL(href, 'http://local');
    const kbId = decodeURIComponent(url.pathname.slice('/knowledge/'.length));
    const docId = url.searchParams.get('doc');
    const versionStr = url.searchParams.get('version');
    if (!kbId || !docId || !versionStr) return null;
    const version = Number(versionStr);
    if (!Number.isFinite(version) || version < 1) return null;
    const startStr = url.searchParams.get('start');
    const endStr = url.searchParams.get('end');
    const startLine = startStr ? Number(startStr) : undefined;
    const endLine = endStr ? Number(endStr) : startLine;
    const suffix = startLine !== undefined
      ? (endLine !== undefined && endLine !== startLine ? `#L${startLine}-L${endLine}` : `#L${startLine}`)
      : '';
    return {
      raw: `kb:${kbId}:${docId}@v${version}${suffix}`,
      kbId,
      docId,
      version,
      startLine,
      endLine,
    };
  } catch {
    return null;
  }
}

/**
 * Turns bare or backticked `kb:<kbId>:<docId>@v<ver>#L<start>-L<end>` references outside fenced code blocks into
 * relative `/knowledge/...` links so `rehype-sanitize` preserves them and Chat can open the slide-over reader drawer.
 */
export function linkifyKnowledgeCitations(markdown: string): string {
  if (!markdown || !markdown.includes('kb:')) return markdown;
  const lines = markdown.split('\n');
  let inFence = false;
  let fenceMarker = '';
  const result = lines.map(line => {
    const trimmed = line.trimStart();
    if (trimmed.startsWith('```') || trimmed.startsWith('~~~')) {
      const marker = trimmed.slice(0, 3);
      if (!inFence) {
        inFence = true;
        fenceMarker = marker;
      } else if (marker === fenceMarker) {
        inFence = false;
        fenceMarker = '';
      }
      return line;
    }
    if (inFence || !line.includes('kb:')) return line;
    return line.replace(CITATION_INLINE, (full, _tick, token: string, offset: number, src: string) => {
      // Skip citations already inside a Markdown link target like `](kb:...)`
      if (offset > 0 && src[offset - 1] === '(') return full;
      const parsed = parseKnowledgeCitation(token);
      if (!parsed) return full;
      const label = parsed.startLine !== undefined
        ? (parsed.endLine && parsed.endLine !== parsed.startLine
          ? `v${parsed.version} L${parsed.startLine}-${parsed.endLine}`
          : `v${parsed.version} L${parsed.startLine}`)
        : `v${parsed.version}`;
      return `[kb · ${label}](${buildKnowledgeCitationHref(parsed)})`;
    });
  });
  return result.join('\n');
}
