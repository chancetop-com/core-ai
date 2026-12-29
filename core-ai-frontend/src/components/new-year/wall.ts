import type { CSSProperties } from 'react';
import day from './wall-day.webp';
import night from './wall-night.webp';

/** A stylesheet may be delivered from another host than the page, so it is told in full where the pictures are. */
function picture(path: string): string {
  return `url("${new URL(path, document.baseURI).href}")`;
}

/** For whatever carries the class new-year-wall. The browser loads only the picture that is shown. */
export const WALL_PICTURES = { '--ny-day': picture(day), '--ny-night': picture(night) } as CSSProperties;
