/** Release notes as shown in the update card, the card after an update, and Settings → About. */
import type { ReleaseNotes } from '../shared/releaseNotes';

export type MarkdownRenderer = (host: HTMLElement, markdown: string) => void;

function notesBody(release: ReleaseNotes, renderMarkdown: MarkdownRenderer): HTMLElement {
  const body = document.createElement('div');
  body.className = 'release-notes-body';
  renderMarkdown(body, release.notes);
  return body;
}

function releaseLabel(release: ReleaseNotes): string {
  return release.date ? `v${release.version} · ${release.date}` : `v${release.version}`;
}

/** The notes of an update. One release needs no heading: the card's title already names it. */
export function renderReleaseNotes(releases: ReleaseNotes[], renderMarkdown: MarkdownRenderer): HTMLElement {
  const root = document.createElement('div');
  root.className = 'release-notes';
  for (const release of releases) {
    if (releases.length > 1) {
      const heading = document.createElement('div');
      heading.className = 'release-notes-version';
      heading.textContent = releaseLabel(release);
      root.append(heading);
    }
    root.append(notesBody(release, renderMarkdown));
  }
  return root;
}

/** Every release that shipped with this build, the newest one open. */
export function renderReleaseHistory(releases: ReleaseNotes[], renderMarkdown: MarkdownRenderer): HTMLElement {
  const root = document.createElement('div');
  root.className = 'release-history';
  releases.forEach((release, index) => {
    const item = document.createElement('details');
    item.open = index === 0;
    const summary = document.createElement('summary');
    summary.textContent = releaseLabel(release);
    item.append(summary, notesBody(release, renderMarkdown));
    root.append(item);
  });
  return root;
}
