/**
 * Pure helpers for resolving and classifying remote/Cloud media URLs inside markdown transcripts.
 *
 * Cloud agents return generated videos as markdown links pointing at public server artifacts
 * (`/api/public/artifacts/<token>/content`) or direct video file URLs (`.mp4`, `.webm`, `.mov`).
 * Because the desktop renderer runs from `file://`, relative server paths must be resolved against
 * the active Cloud server origin before rendering or opening externally.
 */

const DIRECT_VIDEO_EXT = /\.(mp4|webm|mov|m4v|ogv)$/i;
const CLOUD_ARTIFACT_CONTENT_PATH = /\/(?:api\/public\/artifacts|shared\/artifacts)\/[^/?#]+\/content$/i;
const CLOUD_RELATIVE_PATH = /^\/(?:api|shared)\//i;
const VIDEO_LABEL_HINT = /(?:video|mp4|webm|mov|watch|play\s*video|视频|短片|宣传片|点击播放|播放视频|▶|🎬|🎥)/i;

function normalizeOrigin(serverBaseUrl?: string | null): string | null {
  if (!serverBaseUrl) return null;
  try {
    const parsed = new URL(serverBaseUrl.trim());
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null;
    return parsed.origin;
  } catch {
    return null;
  }
}

/** Resolves an absolute http(s) URL or a server-relative `/api/...` / `/shared/...` path. */
export function resolveRemoteUrl(href: string | null | undefined, serverBaseUrl?: string | null): string | null {
  if (!href) return null;
  const trimmed = href.trim();
  if (!trimmed) return null;
  if (/^https?:\/\//i.test(trimmed)) {
    try {
      const parsed = new URL(trimmed);
      return parsed.protocol === 'http:' || parsed.protocol === 'https:' ? parsed.toString() : null;
    } catch {
      return null;
    }
  }
  if (CLOUD_RELATIVE_PATH.test(trimmed)) {
    const origin = normalizeOrigin(serverBaseUrl);
    if (!origin) return null;
    try {
      return new URL(trimmed, origin).toString();
    } catch {
      return null;
    }
  }
  return null;
}

/**
 * Returns true when an http(s) markdown link represents a playable video:
 *  - any direct `.mp4`/`.webm`/`.mov`/`.m4v`/`.ogv` URL, or
 *  - a public Cloud artifact `/api/public/artifacts/<token>/content` (or `/shared/artifacts/.../content`)
 *    whose link text indicates video playback (e.g. "Download/play video", "▶ 点击播放视频", "▶ 点击播放").
 */
export function isRemoteVideoLink(resolvedUrl: string, label: string): boolean {
  let pathname: string;
  try {
    const parsed = new URL(resolvedUrl);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return false;
    pathname = parsed.pathname;
  } catch {
    return false;
  }
  if (DIRECT_VIDEO_EXT.test(pathname)) return true;
  if (CLOUD_ARTIFACT_CONTENT_PATH.test(pathname) && VIDEO_LABEL_HINT.test(label)) return true;
  return false;
}
