// Prints the CHANGELOG.md section of one version for the release workflow. A version without notes
// fails here, before anything is built.
import { readChangelog } from './changelog.mjs';

const version = process.argv[2] ?? '';
const release = readChangelog().find((entry) => entry.version === version);
if (!release?.notes) {
  console.error(`core-ai-desktop/CHANGELOG.md has no notes for ${version || '(no version given)'}`);
  process.exit(1);
}
console.log(release.notes);
