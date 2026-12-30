// What a paste into a message box attaches. The local and the Cloud composer follow the same rules.

/** A picture that exists only on the clipboard: a screenshot, or one copied out of another app. */
export interface PastedImage {
  name: string;
  file: File;
}

export interface PastedFiles {
  /** Files copied in Finder or Explorer. */
  paths: string[];
  images: PastedImage[];
}

/**
 * Null leaves the paste to the text box. Has to run inside the paste event: the clipboard cannot be
 * read once the event is over. `pathOf` answers '' for a file that is not on disk.
 */
export function pastedFiles(clipboard: DataTransfer | null, pathOf: (file: File) => string): PastedFiles | null {
  if (!clipboard) return null;
  // Excel and Word add a picture of the copied cells or words. The text is what was copied.
  if (clipboard.types.includes('text/rtf') && clipboard.getData('text/plain').trim()) return null;
  const files: File[] = [];
  for (const item of clipboard.items) {
    const file = item.kind === 'file' ? item.getAsFile() : null;
    if (file) files.push(file);
  }
  if (!files.length) return null;
  const paths = files.map(pathOf).filter(Boolean);
  // On Windows a chat app can put a copied picture there twice, as a file and as a bitmap.
  if (paths.length) return { paths, images: [] };
  return { paths, images: files.map((file, index) => ({ name: pastedImageName(file, index, files.length), file })) };
}

/** A clipboard bitmap arrives as the generic "image.png" — name it like the screenshot it is. */
function pastedImageName(file: File, index: number, batchSize: number): string {
  const raw = (file.name ?? '').trim();
  if (raw && !/^image(\.(png|jpe?g|bmp|gif|webp))?$/i.test(raw)) return raw;
  const subtype = (file.type.split('/')[1] ?? '').toLowerCase();
  const extension = subtype === 'jpeg' ? 'jpg' : subtype.replace(/[^a-z0-9]/g, '') || 'png';
  const now = new Date();
  const pad = (value: number) => String(value).padStart(2, '0');
  const stamp = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`;
  const suffix = batchSize > 1 ? `-${index + 1}` : '';
  return `screenshot-${stamp}${suffix}.${extension}`;
}
