export type Platform = 'mac' | 'windows' | 'linux' | 'other';

export function detectPlatform(): Platform {
  const agent = navigator.userAgent;
  if (/iPhone|iPad|Android/i.test(agent)) return 'other';
  if (/Mac/i.test(agent)) return 'mac';
  if (/Windows/i.test(agent)) return 'windows';
  return /Linux/i.test(agent) ? 'linux' : 'other';
}
