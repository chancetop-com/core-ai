import { describe, expect, it } from 'vitest';
import { buildSkillMdContent, parseFrontmatter } from './skillFrontmatter';

const FOLDED = [
  '---',
  'name: restaurant-local-seo',
  'description: >',
  '  Run automated multi-dimensional local SEO audits on restaurant websites.',
  '  Use this skill whenever a user provides a restaurant website URL.',
  '---',
  '',
  '# Restaurant Local SEO Audit',
  '',
  'Body line.',
].join('\n');

function valuesOf(content: string): Record<string, string> {
  const values: Record<string, string> = {};
  for (const item of parseFrontmatter(content).keys) values[item.key] = item.value;
  return values;
}

describe('parseFrontmatter', () => {
  it('folds a block scalar instead of taking the indicator as the value', () => {
    const values = valuesOf(FOLDED);

    expect(values.name).toBe('restaurant-local-seo');
    expect(values.description).toBe(
      'Run automated multi-dimensional local SEO audits on restaurant websites. Use this skill whenever a user provides a restaurant website URL.',
    );
  });

  it('does not treat indented continuation lines as keys', () => {
    const content = ['---', 'description: >', '  Use this when the user asks: "audit" things.', '---', 'body'].join('\n');
    const parsed = parseFrontmatter(content);

    expect(parsed.keys.map(item => item.key)).toEqual(['description']);
    expect(parsed.keys[0].value).toBe('Use this when the user asks: "audit" things.');
    expect(parsed.body).toBe('body');
  });

  it('parses literal blocks with newlines and folded paragraphs', () => {
    const literal = valuesOf(['---', 'description: |-', '  line one', '  line two', '---', 'body'].join('\n'));
    expect(literal.description).toBe('line one\nline two');

    const paragraphs = valuesOf(['---', 'description: >', '  para one', '', '  para two', '---', 'body'].join('\n'));
    expect(paragraphs.description).toBe('para one\npara two');
  });

  it('joins block sequences for allowed-tools', () => {
    const values = valuesOf(['---', 'allowed-tools:', '  - tool-a', '  - tool-b', '---', 'body'].join('\n'));
    expect(values['allowed-tools']).toBe('tool-a tool-b');
  });

  it('unquotes quoted block sequence items for allowed-tools', () => {
    const values = valuesOf(['---', 'name: demo', 'allowed-tools:', '  - "mcp:MongoDB/aggregate"', '  - tool-b', '---', 'body'].join('\n'));
    expect(values['allowed-tools']).toBe('mcp:MongoDB/aggregate tool-b');
  });

  it('keeps the whole content as body when there is no frontmatter', () => {
    const parsed = parseFrontmatter('# Just a body');

    expect(parsed.keys).toEqual([]);
    expect(parsed.body).toBe('# Just a body');
  });

  it('keeps the blank line after the frontmatter in the body', () => {
    const parsed = parseFrontmatter(FOLDED);

    expect(parsed.body).toBe('\n# Restaurant Local SEO Audit\n\nBody line.');
  });
});

describe('buildSkillMdContent', () => {
  const WITH_METADATA = ['---', 'name: demo', 'metadata:', '  version: "1.3.1"', '  author: core-ai', '---', 'body'].join('\n');

  it('writes an edited version into metadata.version, not a new top-level key', () => {
    const parsed = parseFrontmatter(WITH_METADATA);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: '',
      allowedTools: [],
      uiEvents: [],
      version: '1.3.2',
    }, parsed.body);

    expect(rebuilt).toContain('metadata:\n  version: "1.3.2"\n  author: core-ai');
    expect(rebuilt).not.toMatch(/^version:/m);
  });

  it('keeps an untouched metadata version byte-identical', () => {
    const parsed = parseFrontmatter(WITH_METADATA);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: '',
      allowedTools: [],
      uiEvents: [],
      version: '1.3.1',
    }, parsed.body);

    expect(rebuilt).toBe(WITH_METADATA);
  });

  it('inserts a version into metadata that has none', () => {
    const content = ['---', 'name: demo', 'metadata:', '  author: core-ai', '---', 'body'].join('\n');
    const parsed = parseFrontmatter(content);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: '',
      allowedTools: [],
      uiEvents: [],
      version: '2.0.0',
    }, parsed.body);

    expect(rebuilt).toContain('metadata:\n  version: "2.0.0"\n  author: core-ai');
  });

  it('round-trips an untouched folded description byte-identically', () => {
    const parsed = parseFrontmatter(FOLDED);
    const values = valuesOf(FOLDED);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: values.name,
      description: values.description,
      allowedTools: [],
      uiEvents: [],
      version: '',
    }, parsed.body);

    expect(rebuilt).toBe(FOLDED);
  });

  it('replaces an edited description and keeps the body intact', () => {
    const parsed = parseFrontmatter(FOLDED);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'restaurant-local-seo',
      description: 'New shorter description.',
      allowedTools: [],
      uiEvents: [],
      version: '',
    }, parsed.body);

    expect(rebuilt).not.toContain('description: >');
    expect(valuesOf(rebuilt).description).toBe('New shorter description.');
    expect(parseFrontmatter(rebuilt).body).toBe(parsed.body);
  });

  it('preserves frontmatter keys the editor does not expose', () => {
    const content = ['---', 'name: demo', 'license: MIT', 'description: short', '---', 'body'].join('\n');
    const parsed = parseFrontmatter(content);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: 'short',
      allowedTools: [],
      uiEvents: [],
      version: '2',
    }, parsed.body);

    expect(rebuilt).toContain('license: MIT');
    expect(rebuilt).toContain('version: 2');
    expect(rebuilt.indexOf('license: MIT')).toBeLessThan(rebuilt.indexOf('version: 2'));
  });

  it('round-trips a quoted allowed-tools item byte-identically', () => {
    const content = ['---', 'name: demo', 'allowed-tools:', '  - "mcp:MongoDB/aggregate"', '---', 'body'].join('\n');
    const parsed = parseFrontmatter(content);
    const tools = valuesOf(content)['allowed-tools'].split(/\s+/).filter(Boolean);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: '',
      allowedTools: tools,
      uiEvents: [],
      version: '',
    }, parsed.body);

    expect(tools).toEqual(['mcp:MongoDB/aggregate']);
    expect(rebuilt).toBe(content);
  });

  it('quotes a changed value that would not parse as a plain scalar', () => {
    const parsed = parseFrontmatter(['---', 'name: demo', 'description: old', '---', 'body'].join('\n'));

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: 'title: with colon',
      allowedTools: [],
      uiEvents: [],
      version: '',
    }, parsed.body);

    expect(rebuilt).toContain('description: "title: with colon"');
    expect(valuesOf(rebuilt).description).toBe('title: with colon');
  });

  it('renders a multi-line description as a literal block', () => {
    const parsed = parseFrontmatter(['---', 'name: demo', 'description: old', '---', 'body'].join('\n'));

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: 'line one\nline two',
      allowedTools: [],
      uiEvents: [],
      version: '',
    }, parsed.body);

    expect(rebuilt).toContain('description: |-\n  line one\n  line two');
    expect(valuesOf(rebuilt).description).toBe('line one\nline two');
  });
});

describe('ui-events frontmatter', () => {
  const WITH_UI_EVENTS = ['---', 'name: demo', 'description: short', 'ui-events:', '  - show_campaign_setup', '---', 'body'].join('\n');

  it('joins a ui-events block sequence', () => {
    expect(valuesOf(WITH_UI_EVENTS)['ui-events']).toBe('show_campaign_setup');
  });

  it('round-trips untouched ui-events byte-identically', () => {
    const parsed = parseFrontmatter(WITH_UI_EVENTS);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: 'short',
      allowedTools: [],
      uiEvents: ['show_campaign_setup'],
      version: '',
    }, parsed.body);

    expect(rebuilt).toBe(WITH_UI_EVENTS);
  });

  it('writes a changed ui-events list as a block sequence', () => {
    const parsed = parseFrontmatter(WITH_UI_EVENTS);

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: 'short',
      allowedTools: [],
      uiEvents: ['show_campaign_setup', 'show_campaign_result'],
      version: '',
    }, parsed.body);

    expect(rebuilt).toContain('ui-events:\n  - show_campaign_setup\n  - show_campaign_result');
    expect(valuesOf(rebuilt)['ui-events']).toBe('show_campaign_setup show_campaign_result');
  });

  it('adds ui-events when the frontmatter has none', () => {
    const parsed = parseFrontmatter(['---', 'name: demo', 'description: short', '---', 'body'].join('\n'));

    const rebuilt = buildSkillMdContent(parsed.keys, {
      name: 'demo',
      description: 'short',
      allowedTools: [],
      uiEvents: ['show_campaign_setup'],
      version: '',
    }, parsed.body);

    expect(rebuilt).toContain('ui-events:\n  - show_campaign_setup');
    expect(valuesOf(rebuilt)['ui-events']).toBe('show_campaign_setup');
  });
});
