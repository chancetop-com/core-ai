// Reads CHANGELOG.md, the single source of the release notes in the app and on GitHub.
import { readFileSync } from 'node:fs';

const RELEASE_HEADING = /^## (\d+(?:\.\d+)+) \((\d{4}-\d{2}-\d{2})\)$/;
const UNRELEASED_HEADING = '## Unreleased';

/** The released sections, in file order. A heading that is neither a release nor Unreleased is a mistake, not prose. */
export function parseChangelog(text) {
  const releases = [];
  let lines = null;
  for (const line of text.split(/\r?\n/)) {
    if (!line.startsWith('## ')) {
      lines?.push(line);
      continue;
    }
    const heading = line.trimEnd();
    const match = RELEASE_HEADING.exec(heading);
    if (!match && heading !== UNRELEASED_HEADING) {
      throw new Error(`CHANGELOG.md: "${heading}" must read "## <version> (<yyyy-mm-dd>)" or "${UNRELEASED_HEADING}"`);
    }
    lines = [];
    if (match) releases.push({ version: match[1], date: match[2], lines });
  }
  return releases.map(({ version, date, lines: body }) => ({ version, date, notes: body.join('\n').trim() }));
}

export function readChangelog() {
  return parseChangelog(readFileSync(new URL('../CHANGELOG.md', import.meta.url), 'utf8'));
}
