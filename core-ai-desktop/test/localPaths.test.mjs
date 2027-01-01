import { test } from 'node:test';
import assert from 'node:assert/strict';
import { marked } from 'marked';
import localPaths from '../dist/test/localPaths.js';

const { decodePathRef, localFileLinkPath, protectDestinationBackslashes, workspaceRelativePath } = localPaths;

marked.setOptions({ gfm: true, breaks: true });

const workspace = 'D:\\core-ai';
const relative = (value) => workspaceRelativePath(workspace, value);

test('an absolute path under the workspace becomes workspace-relative', () => {
  assert.equal(relative('D:\\core-ai\\out\\see-joy-posts\\kids_arc_crop.png'), 'out/see-joy-posts/kids_arc_crop.png');
  assert.equal(relative('d:/core-ai/out/x.png'), 'out/x.png');
  assert.equal(relative('D:\\core-ai\\out\\x.png'), relative('D:\\core-ai/out/x.png'));
});

test('the relative form submit_artifacts reports back resolves against the workspace root', () => {
  assert.equal(relative('out/see-joy-posts/kids_arc_crop.png'), 'out/see-joy-posts/kids_arc_crop.png');
  assert.equal(relative('./out/x.png'), 'out/x.png');
  assert.equal(relative('out//x.png'), 'out/x.png');
  assert.equal(relative('  out/x.png  '), 'out/x.png');
  assert.equal(relative('file:///D:/core-ai/out/x.png'), 'out/x.png');
});

test('percent-encoded refs are decoded by the caller before matching', () => {
  assert.equal(decodePathRef('D:%5Ccore-ai%5Cout%5Cx.png'), 'D:\\core-ai\\out\\x.png');
  assert.equal(relative(decodePathRef('out%2Fmy%20image.png')), 'out/my image.png');
  assert.equal(decodePathRef('%E0%A4%A'), '%E0%A4%A');
});

test('paths outside the workspace or not local files are rejected', () => {
  assert.equal(relative('E:\\core-ai\\out\\x.png'), null);
  assert.equal(relative('D:\\core-ai-other\\x.png'), null);
  assert.equal(relative('/etc/passwd'), null);
  assert.equal(relative('\\\\server\\share\\x.png'), null);
  assert.equal(relative('https://example.com/x.png'), null);
  assert.equal(relative('data:image/png;base64,AAAA'), null);
  assert.equal(relative('coreai-artifact://artifacts/token/x.png'), null);
  assert.equal(relative('#anchor'), null);
});

test('traversal and empty references are rejected', () => {
  assert.equal(relative('../../Windows/x.png'), null);
  assert.equal(relative('out/../../x.png'), null);
  assert.equal(relative('.'), null);
  assert.equal(relative(''), null);
  assert.equal(relative(null), null);
  assert.equal(workspaceRelativePath(null, 'out/x.png'), null);
});

test('the root keeps its boundary: a sibling with the same prefix is not inside it', () => {
  assert.equal(workspaceRelativePath('D:\\core-ai', 'D:\\core-ai-evil\\x.png'), null);
  assert.equal(workspaceRelativePath('D:\\core-ai\\', 'D:\\core-ai\\x.png'), 'x.png');
  assert.equal(workspaceRelativePath('D:/core-ai', 'D:\\core-ai\\x.png'), 'x.png');
});

const link = (value) => localFileLinkPath(workspace, value);

test('a chat link to a workspace file resolves through file URLs, native paths and relative paths', () => {
  assert.equal(link('file:///D:/core-ai/docs/GLOSSARY_AUDIT_BACKLOG.md'), 'docs/GLOSSARY_AUDIT_BACKLOG.md');
  assert.equal(link('file:///d:/core-ai/docs/x.md'), 'docs/x.md');
  assert.equal(link('D:\\core-ai\\docs\\x.md'), 'docs/x.md');
  assert.equal(link('D:/core-ai/docs/x.md'), 'docs/x.md');
  assert.equal(link('docs/x.md'), 'docs/x.md');
  assert.equal(link('./docs/x.md'), 'docs/x.md');
  assert.equal(link('file:///D:/core-ai/out/my%20image.png'), 'out/my image.png');
  assert.equal(link('D:%5Ccore-ai%5Cdocs%5Cx.md'), 'docs/x.md');
});

test('a line or section fragment is dropped before the path is matched', () => {
  assert.equal(link('file:///D:/core-ai/python/aiworld/systems/labor.py#L651-L685'), 'python/aiworld/systems/labor.py');
  assert.equal(link('docs/x.md#section'), 'docs/x.md');
  assert.equal(link('file:///D:/core-ai/docs/x.md?plain=1#L2'), 'docs/x.md');
  assert.equal(link('#section'), null);
});

test('web links, other schemes and files outside the workspace are not local file links', () => {
  assert.equal(link('https://example.com/docs/x.md'), null);
  assert.equal(link('http://example.com/x'), null);
  assert.equal(link('mailto:a@example.com'), null);
  assert.equal(link('coreai-artifact://artifacts/token/x.md'), null);
  assert.equal(link('file:///E:/core-ai/docs/x.md'), null);
  assert.equal(link('file:///D:/core-ai-evil/docs/x.md'), null);
  assert.equal(link('D:\\other\\x.md'), null);
  assert.equal(link('../outside.md'), null);
  assert.equal(link(''), null);
  assert.equal(link(null), null);
  assert.equal(localFileLinkPath(null, 'docs/x.md'), null);
});

const hrefOf = (markdown) => /(?:src|href)="([^"]*)"/.exec(marked.parse(markdown, { async: false }))[1];
const protectedHref = (markdown) => hrefOf(protectDestinationBackslashes(markdown));

/** The destination marked tokenized — entity escaping in the rendered attribute would hide it. */
const tokenHref = (markdown) => {
  const flat = [];
  const walk = (tokens) => {
    for (const token of tokens ?? []) {
      flat.push(token);
      walk(token.tokens);
    }
  };
  walk(marked.lexer(markdown));
  return flat.find((token) => typeof token.href === 'string')?.href;
};

test('a Windows path survives marked: the separator before a dot segment is not unescaped away', () => {
  const markdown = '![cat](D:\\core-ai\\.core-ai\\media\\images\\x.png)';
  // what marked alone does — the reason the inline image was broken
  assert.equal(relative(decodePathRef(hrefOf(markdown))), null);
  assert.equal(relative(decodePathRef(protectedHref(markdown))), '.core-ai/media/images/x.png');
});

test('every escapable punctuation keeps the backslash in front of it', () => {
  // parentheses are excluded on purpose: marked balances them through that escape, so doubling it
  // would unbalance the destination and the link would stop parsing at all
  for (const char of '!"#$%&\'*+,-./:;<=>?@[]^_`{|}~') {
    const markdown = `![a](D:\\core-ai\\out\\x\\${char}y\\z.png)`;
    assert.equal(tokenHref(protectDestinationBackslashes(markdown)), `D:\\core-ai\\out\\x\\${char}y\\z.png`, `char ${char}`);
  }
});

test('a path with an escaped parenthesis still parses as a link', () => {
  const markdown = '![a](D:\\core-ai\\out\\x\\(1\\)\\z.png)';
  assert.equal(tokenHref(protectDestinationBackslashes(markdown)), tokenHref(markdown));
  assert.equal(relative(decodePathRef(protectedHref(markdown))), 'out/x(1)/z.png');
});

test('an already escaped backslash, an unescapable one and a forward-slash path are left alone', () => {
  assert.equal(tokenHref(protectDestinationBackslashes('![a](D:\\core-ai\\out\\\\x.png)')), tokenHref('![a](D:\\core-ai\\out\\\\x.png)'));
  assert.equal(tokenHref(protectDestinationBackslashes('![a](D:\\core-ai\\out\\x.png)')), tokenHref('![a](D:\\core-ai\\out\\x.png)'));
  assert.equal(protectedHref('![a](.core-ai/media/images/x.png)'), '.core-ai/media/images/x.png');
  assert.equal(protectedHref('![a](https://example.com/a.png)'), 'https://example.com/a.png');
});

test('reference definitions, angle-bracket destinations and link titles are covered too', () => {
  assert.equal(relative(decodePathRef(protectedHref('[a][ref]\n\n[ref]: D:\\core-ai\\.core-ai\\media\\x.png'))), '.core-ai/media/x.png');
  assert.equal(relative(decodePathRef(protectedHref('![a](<D:\\core-ai\\.core-ai\\media\\x.png>)'))), '.core-ai/media/x.png');
  assert.match(marked.parse(protectDestinationBackslashes('![a](D:\\core-ai\\.core-ai\\x.png "title")'), { async: false }), /title="title"/);
});

test('code spans, fenced blocks and indented code keep their literal backslashes', () => {
  const source = '`![a](D:\\ws\\.core-ai\\x.png)`\n\n```\n![a](D:\\ws\\.core-ai\\x.png)\n```\n\n    ![a](D:\\ws\\.core-ai\\x.png)';
  assert.equal(protectDestinationBackslashes(source), source);
  assert.equal(marked.parse(protectDestinationBackslashes(source), { async: false }), marked.parse(source, { async: false }));
});

test('markdown without backslashes is returned untouched', () => {
  const source = '![a](out/x.png) and [b](https://example.com)';
  assert.equal(protectDestinationBackslashes(source), source);
});
