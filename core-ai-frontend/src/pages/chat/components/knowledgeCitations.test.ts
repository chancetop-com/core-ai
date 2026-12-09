import { describe, expect, it } from 'vitest';
import {
  buildKnowledgeCitationHref,
  extractKnowledgeProposalRefs,
  linkifyKnowledgeCitations,
  parseKnowledgeCitation,
  parseKnowledgeCitationHref,
} from './knowledgeCitations';

describe('knowledgeCitations', () => {
  it('parses versioned citations with and without line ranges', () => {
    expect(parseKnowledgeCitation('kb:kb-1:doc-9@v3#L12-L20')).toEqual({
      raw: 'kb:kb-1:doc-9@v3#L12-L20',
      kbId: 'kb-1',
      docId: 'doc-9',
      version: 3,
      startLine: 12,
      endLine: 20,
    });
    expect(parseKnowledgeCitation('kb:kb-1:doc-9@v2')).toEqual({
      raw: 'kb:kb-1:doc-9@v2',
      kbId: 'kb-1',
      docId: 'doc-9',
      version: 2,
      startLine: undefined,
      endLine: undefined,
    });
    expect(parseKnowledgeCitation('not-a-citation')).toBeNull();
  });

  it('round-trips citation href encoding and decoding', () => {
    const parsed = parseKnowledgeCitation('kb:kb-1:doc-9@v3#L12-L20')!;
    const href = buildKnowledgeCitationHref(parsed);
    expect(href).toBe('/knowledge/kb-1?doc=doc-9&version=3&start=12&end=20');
    expect(parseKnowledgeCitationHref(href)).toEqual(parsed);
  });

  it('linkifies bare and backticked citations outside fenced code blocks', () => {
    const input = [
      '跨境订单不支持自动退款 kb:kb-1:doc-9@v7#L8-L10，详见 `kb:kb-1:doc-2@v3`。',
      '```txt',
      'kb:kb-1:doc-9@v7#L8-L10',
      '```',
    ].join('\n');
    const output = linkifyKnowledgeCitations(input);
    expect(output).toContain('[kb · v7 L8-10](/knowledge/kb-1?doc=doc-9&version=7&start=8&end=10)');
    expect(output).toContain('[kb · v3](/knowledge/kb-1?doc=doc-2&version=3)');
    expect(output).toContain('```txt\nkb:kb-1:doc-9@v7#L8-L10\n```');
  });

  it('extracts and deduplicates proposal refs from knowledge_propose tool results and reply text', () => {
    const refs = extractKnowledgeProposalRefs(
      [
        { name: 'knowledge_propose', result: 'proposal_ref: kb_proposal:kb-1:prop-a\nmode: APPEND' },
        { name: 'knowledge_read', result: 'kb_proposal:kb-1:ignored-from-read' },
      ],
      'I submitted kb_proposal:kb-1:prop-a and also kb_proposal:kb-2:prop-b for your review.',
    );
    expect(refs).toEqual([
      { raw: 'kb_proposal:kb-1:prop-a', kbId: 'kb-1', proposalId: 'prop-a' },
      { raw: 'kb_proposal:kb-2:prop-b', kbId: 'kb-2', proposalId: 'prop-b' },
    ]);
  });
});
