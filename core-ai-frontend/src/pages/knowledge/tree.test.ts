import { describe, expect, it } from 'vitest';
import type { KnowledgeDocumentSummaryView } from '../../api/knowledge';
import {
  buildKnowledgeTree,
  buildLineDiffPreview,
  computeSpaceHealth,
  extractHandbookRegistryRef,
  formatCitationRef,
  normalizeDocPath,
  slugifyTitleToPath,
  stripLeadingMatchingH1,
} from './tree';

function makeDoc(overrides: Partial<KnowledgeDocumentSummaryView>): KnowledgeDocumentSummaryView {
  return {
    id: 'doc-1',
    path: '/processes/refund.md',
    title: 'Refund Process',
    doc_type: 'Process',
    managed_by: 'NATIVE',
    status: 'PUBLISHED',
    version: 1,
    pinned: false,
    pinned_priority: 100,
    stale: false,
    char_count: 500,
    read_count: 0,
    updated_by: 'alice',
    updated_at: '2026-12-01T00:00:00Z',
    ...overrides,
  };
}

describe('knowledge tree utilities', () => {
  it('builds nested folder tree and sorts pinned files first within a folder', () => {
    const tree = buildKnowledgeTree([
      makeDoc({ id: 'd2', path: '/processes/z-last.md', pinned: false }),
      makeDoc({ id: 'd1', path: '/processes/a-pinned.md', pinned: true, stale: true }),
      makeDoc({ id: 'd3', path: '/agents/refund-assistant.md' }),
    ]);

    expect(tree.map(n => n.name)).toEqual(['agents', 'processes']);
    const processes = tree[1];
    expect(processes.kind).toBe('folder');
    if (processes.kind === 'folder') {
      expect(processes.docCount).toBe(2);
      expect(processes.staleCount).toBe(1);
      expect(processes.children.map(c => c.kind === 'file' ? c.doc.id : c.name)).toEqual(['d1', 'd2']);
    }
  });

  it('slugifies English and Chinese titles into normalized markdown paths', () => {
    expect(slugifyTitleToPath('Order Refund Flow', '/processes/')).toBe('/processes/Order-Refund-Flow.md');
    expect(slugifyTitleToPath('订单 退款/流程', '/processes')).toBe('/processes/订单-退款-流程.md');
    expect(normalizeDocPath('agents\\refund-assistant')).toBe('/agents/refund-assistant.md');
  });

  it('extracts Agent and Skill registry references from handbook headers or conventional paths', () => {
    expect(extractHandbookRegistryRef('/notes/custom.md', '# Guide\n- agent: refund-assistant\n')).toEqual({
      kind: 'agent',
      name: 'refund-assistant',
    });
    expect(extractHandbookRegistryRef('/notes/custom.md', '# Guide\n- skill: refund-policy-check\n')).toEqual({
      kind: 'skill',
      name: 'refund-policy-check',
    });
    expect(extractHandbookRegistryRef('/agents/order-sync.md', '# Order Sync')).toEqual({
      kind: 'agent',
      name: 'order-sync',
    });
    expect(extractHandbookRegistryRef('/processes/refund.md', '# Refund')).toBeNull();
  });

  it('computes space health metrics accurately for stale, zombie, pinned and top-read docs', () => {
    const now = Date.parse('2026-12-09T00:00:00Z');
    const health = computeSpaceHealth([
      makeDoc({ id: 'pinned', path: '/rules/brand.md', pinned: true, char_count: 1200, read_count: 45, last_read_at: '2026-12-08T00:00:00Z' }),
      makeDoc({ id: 'stale', path: '/processes/invoice.md', stale: true, stale_after: '2026-11-20', read_count: 12, last_read_at: '2026-12-07T00:00:00Z' }),
      makeDoc({ id: 'zombie', path: '/old/2024.md', read_count: 0, updated_at: '2026-10-01T00:00:00Z' }),
      makeDoc({ id: 'draft', path: '/drafts/wip.md', status: 'DRAFT', managed_by: 'NATIVE', read_count: 0 }),
      makeDoc({ id: 'ext', path: '/eng/api.md', managed_by: 'EXTERNAL', read_count: 8, last_read_at: '2026-12-08T00:00:00Z' }),
    ], now);

    expect(health.totalDocs).toBe(5);
    expect(health.publishedDocs).toBe(4);
    expect(health.draftDocs).toBe(1);
    expect(health.externalDocs).toBe(1);
    expect(health.pinnedChars).toBe(1200);
    expect(health.staleDocs.map(d => d.id)).toEqual(['stale']);
    expect(health.zombieDocs.map(d => d.id)).toEqual(['zombie']);
    expect(health.topReadDocs.map(d => d.id)).toEqual(['pinned', 'stale', 'ext']);
    expect(health.totalReads).toBe(65);
    expect(formatCitationRef('kb1', 'doc1', 3)).toBe('kb:kb1:doc1@v3');
  });

  it('builds a simple conflict line diff preview', () => {
    const diff = buildLineDiffPreview('line1\nserver line', 'line1\nlocal line');
    expect(diff).toEqual([
      { kind: 'same', text: 'line1' },
      { kind: 'server', text: 'server line' },
      { kind: 'yours', text: 'local line' },
    ]);
  });

  it('strips a redundant leading H1 only when it matches the document title', () => {
    expect(stripLeadingMatchingH1('Refund Guide', '# Refund Guide\n\nBody text')).toBe('Body text');
    expect(stripLeadingMatchingH1('Refund Guide', '# Different Heading\n\nBody text')).toBe('# Different Heading\n\nBody text');
  });
});
