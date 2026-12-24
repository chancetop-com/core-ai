import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { dump, load } from 'js-yaml';

const dmgName = 'core-ai-desktop-mac-arm64.dmg';
const zipName = 'core-ai-desktop-mac-arm64.zip';

export function orderMacFeed(feed) {
  const files = feed?.files;
  if (!Array.isArray(files) || files.length !== 2) throw new Error('Expected one DMG and one ZIP in latest-mac.yml');
  const [dmg, zip] = [dmgName, zipName].map((name) => {
    const matches = files.filter((file) => file?.url === name);
    if (matches.length !== 1) throw new Error(`Expected exactly one ${name} in latest-mac.yml`);
    const [file] = matches;
    if (!Number.isSafeInteger(file.size) || file.size <= 0
        || typeof file.sha512 !== 'string' || !/^[A-Za-z0-9+/]{86}==$/.test(file.sha512)) {
      throw new Error(`Invalid size or sha512 for ${name}`);
    }
    return file;
  });
  if (feed.path !== zipName || feed.sha512 !== zip.sha512) {
    throw new Error('Expected top-level path and sha512 to match the ZIP');
  }
  return { ...feed, files: [dmg, zip] };
}

export async function prepareMacFeed(root, platform = process.platform) {
  if (platform !== 'darwin') return;
  const release = path.join(root, 'release');
  const filePath = path.join(release, 'latest-mac.yml');
  const feed = orderMacFeed(load(await readFile(filePath, 'utf8')));
  const version = (await readFile(path.join(root, 'VERSION'), 'utf8')).trim();
  if (!version || feed.version !== version) throw new Error('latest-mac.yml does not match VERSION');

  for (const file of feed.files) {
    const hash = createHash('sha512');
    const stream = createReadStream(path.join(release, file.url));
    for await (const chunk of stream) hash.update(chunk);
    if (stream.bytesRead !== file.size || hash.digest('base64') !== file.sha512) {
      throw new Error(`Size or sha512 mismatch for ${file.url}`);
    }
  }

  const yaml = dump(feed, { lineWidth: -1 });
  const [dmg] = feed.files;
  if (/^\s*sha512:\s*([A-Za-z0-9+/=]+)/m.exec(yaml)?.[1] !== dmg.sha512
      || /^\s*size:\s*(\d+)/m.exec(yaml)?.[1] !== String(dmg.size)) {
    throw new Error('Legacy clients must read the DMG sha512 and size first');
  }
  await writeFile(filePath, yaml);
}

if (import.meta.filename === process.argv[1]) await prepareMacFeed(path.resolve(import.meta.dirname, '..'));
