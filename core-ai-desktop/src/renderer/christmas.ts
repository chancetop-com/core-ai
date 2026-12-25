/**
 * Festive Christmas easter egg runtime for core-ai-desktop, matching core-ai Web's seasonal window
 * (Dec 15 – Jan 3), keyword burst trigger, Santa-hat logo triple-click, gentle canvas snowfall,
 * twinkling lights bar, and one-click toggle. Layers over any Studio theme without overwriting it.
 */
export const CHRISTMAS_STORAGE_KEY = 'coreai.christmasTheme';

const CHRISTMAS_KEYWORD_PATTERN =
  /merry\s+christmas|happy\s+holidays|xmas|santa\s+claus|圣诞|平安夜|🎄|🎅|🎁|⛄|❄️/i;

const BURST_COLORS = ['#ef4444', '#fbbf24', '#22c55e', '#f8fafc', '#fb7185', '#38bdf8'];
const DEFAULT_TOAST_MESSAGES = [
  'Merry Christmas! Warm wishes & happy building!',
  'Ho ho ho! May your builds stay green and your latency stay low!',
  'Season’s greetings from core-ai — let it snow!',
];

export type ChristmasPreference = 'auto' | 'on' | 'off';

export function isChristmasSeason(date: Date = new Date()): boolean {
  const month = date.getMonth();
  const day = date.getDate();
  return (month === 11 && day >= 15) || (month === 0 && day <= 3);
}

export function normalizeChristmasPreference(value: unknown): ChristmasPreference {
  return value === 'on' || value === 'off' ? value : 'auto';
}

export function resolveChristmasEnabled(preference: unknown, date: Date = new Date()): boolean {
  const pref = normalizeChristmasPreference(preference);
  if (pref === 'on') return true;
  if (pref === 'off') return false;
  return isChristmasSeason(date);
}

export function hasChristmasKeyword(text: string): boolean {
  return CHRISTMAS_KEYWORD_PATTERN.test(text);
}

interface SnowFlake {
  x: number;
  y: number;
  radius: number;
  speedY: number;
  driftX: number;
  phase: number;
  phaseSpeed: number;
  opacity: number;
  kind: 'dot' | 'crystal' | 'sparkle';
  rotation: number;
  spin: number;
}

interface BurstParticle {
  x: number;
  y: number;
  vx: number;
  vy: number;
  size: number;
  color: string;
  rotation: number;
  spin: number;
  life: number;
  maxLife: number;
  shape: 'star' | 'flake' | 'confetti';
}

const BULB_PALETTE = [
  { fill: '#ef4444', glow: 'rgba(239, 68, 68, 0.85)' },
  { fill: '#fbbf24', glow: 'rgba(251, 191, 36, 0.88)' },
  { fill: '#22c55e', glow: 'rgba(34, 197, 94, 0.85)' },
  { fill: '#38bdf8', glow: 'rgba(56, 189, 248, 0.85)' },
  { fill: '#f43f5e', glow: 'rgba(244, 63, 94, 0.85)' },
  { fill: '#fde047', glow: 'rgba(253, 224, 71, 0.88)' },
];

let activeEnabled = false;
let snowCanvas: HTMLCanvasElement | null = null;
let lightsBarEl: HTMLElement | null = null;
let toastEl: HTMLElement | null = null;
let toastTimer: number | null = null;
let rafId = 0;
let resizeCleanup: (() => void) | null = null;
let burstParticles: BurstParticle[] = [];
let logoClicks: number[] = [];
let changeListeners = new Set<(enabled: boolean) => void>();

function readLocalPref(): ChristmasPreference {
  try {
    const raw = localStorage.getItem(CHRISTMAS_STORAGE_KEY);
    return normalizeChristmasPreference(raw);
  } catch {
    return 'auto';
  }
}

function writeLocalPref(pref: ChristmasPreference): void {
  try {
    localStorage.setItem(CHRISTMAS_STORAGE_KEY, pref);
  } catch {
    // ignore storage errors
  }
}

export function isChristmasEnabled(): boolean {
  return activeEnabled;
}

export function onChristmasChange(listener: (enabled: boolean) => void): () => void {
  changeListeners.add(listener);
  return () => changeListeners.delete(listener);
}

function createSnowFlake(width: number, height: number, randomY: boolean): SnowFlake {
  const roll = Math.random();
  const kind: SnowFlake['kind'] = roll < 0.22 ? 'crystal' : roll < 0.34 ? 'sparkle' : 'dot';
  return {
    x: Math.random() * width,
    y: randomY ? Math.random() * height : -12 - Math.random() * 40,
    radius: kind === 'crystal' ? 3.0 + Math.random() * 2.4 : kind === 'sparkle' ? 1.8 + Math.random() * 1.4 : 1.3 + Math.random() * 2.3,
    speedY: kind === 'sparkle' ? 0.24 + Math.random() * 0.42 : 0.42 + Math.random() * 0.85,
    driftX: (Math.random() - 0.5) * 0.35,
    phase: Math.random() * Math.PI * 2,
    phaseSpeed: 0.008 + Math.random() * 0.013,
    opacity: kind === 'sparkle' ? 0.42 + Math.random() * 0.42 : 0.32 + Math.random() * 0.44,
    kind,
    rotation: Math.random() * Math.PI * 2,
    spin: (Math.random() - 0.5) * 0.022,
  };
}

function drawCrystal(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, rotation: number): void {
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(rotation);
  ctx.lineWidth = 1.1;
  ctx.beginPath();
  for (let i = 0; i < 3; i += 1) {
    const angle = (i * Math.PI) / 3;
    ctx.moveTo(-Math.cos(angle) * r, -Math.sin(angle) * r);
    ctx.lineTo(Math.cos(angle) * r, Math.sin(angle) * r);
  }
  ctx.stroke();
  ctx.restore();
}

function drawFourPointStar(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, rotation: number): void {
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(rotation);
  ctx.beginPath();
  for (let i = 0; i < 8; i += 1) {
    const angle = (i * Math.PI) / 4;
    const dist = i % 2 === 0 ? r : r * 0.35;
    const px = Math.cos(angle) * dist;
    const py = Math.sin(angle) * dist;
    if (i === 0) ctx.moveTo(px, py);
    else ctx.lineTo(px, py);
  }
  ctx.closePath();
  ctx.fill();
  ctx.restore();
}

function updateBrandLogos(enabled: boolean): void {
  const darkLogo = document.querySelector<HTMLImageElement>('.brand-logo-dark');
  const lightLogo = document.querySelector<HTMLImageElement>('.brand-logo-light');
  if (darkLogo) darkLogo.src = enabled ? 'logo-christmas.svg' : 'logo.svg';
  if (lightLogo) lightLogo.src = enabled ? 'logo-light-christmas.svg' : 'logo-light.svg';
}

function bindLogoEasterEgg(): void {
  for (const img of document.querySelectorAll<HTMLImageElement>('.brand-logo')) {
    if (img.dataset.christmasBound === '1') continue;
    img.dataset.christmasBound = '1';
    img.addEventListener('click', () => {
      if (!activeEnabled) return;
      const now = Date.now();
      logoClicks = logoClicks.filter((t) => now - t < 1500);
      logoClicks.push(now);
      if (logoClicks.length >= 3) {
        logoClicks = [];
        triggerChristmasBurst('Ho ho ho! You found the Santa hat easter egg!');
      }
    });
  }
}

function buildLightsBar(): HTMLElement {
  const wrap = document.createElement('div');
  wrap.className = 'christmas-lights-bar';
  wrap.setAttribute('aria-hidden', 'true');

  const bulbsMarkup = Array.from({ length: 24 }, (_, idx) => {
    const cx = 25 + idx * 50;
    const arcOffset = Math.abs((idx % 4) - 1.5) * 2.2;
    const cy = 11.5 - arcOffset;
    const palette = BULB_PALETTE[idx % BULB_PALETTE.length];
    const delay = ((idx * 0.37) % 2.4).toFixed(2);
    const duration = (2.2 + (idx % 4) * 0.45).toFixed(2);
    return `<g class="christmas-bulb" style="--bulb-glow:${palette.glow};--bulb-delay:${delay}s;--bulb-duration:${duration}s">`
      + `<rect x="${cx - 2.1}" y="${cy - 4.4}" width="4.2" height="3" rx="1" fill="#475569"/>`
      + `<ellipse cx="${cx}" cy="${cy + 2}" rx="3.6" ry="5.0" fill="${palette.fill}"/>`
      + `<ellipse cx="${cx - 1.1}" cy="${cy + 0.4}" rx="0.9" ry="1.6" fill="#ffffff" opacity="0.65"/>`
      + '</g>';
  }).join('');

  wrap.innerHTML = `<svg viewBox="0 0 1200 22" preserveAspectRatio="none" class="christmas-lights-svg">`
    + `<path d="M0 2 Q100 14 200 2 T400 2 T600 2 T800 2 T1000 2 T1200 2" fill="none" stroke="var(--border-strong)" stroke-width="1.3" opacity="0.72"/>`
    + bulbsMarkup
    + '</svg>';
  return wrap;
}

function startSnowfall(): void {
  if (snowCanvas) return;
  const reducedMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;

  const mainEl = document.getElementById('main');
  if (mainEl && !lightsBarEl) {
    lightsBarEl = buildLightsBar();
    mainEl.append(lightsBarEl);
  }

  if (reducedMotion) return;
  const canvas = document.createElement('canvas');
  canvas.id = 'christmas-snow-canvas';
  canvas.className = 'christmas-snow-canvas';
  canvas.setAttribute('aria-hidden', 'true');
  document.body.append(canvas);
  snowCanvas = canvas;

  const ctx = canvas.getContext('2d');
  if (!ctx) return;

  let width = window.innerWidth;
  let height = window.innerHeight;
  let dpr = Math.min(window.devicePixelRatio || 1, 2);
  const resize = () => {
    width = window.innerWidth;
    height = window.innerHeight;
    dpr = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = Math.max(1, Math.floor(width * dpr));
    canvas.height = Math.max(1, Math.floor(height * dpr));
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  };
  resize();

  const flakes: SnowFlake[] = Array.from({ length: 34 }, () => createSnowFlake(width, height, true));

  const renderFrame = () => {
    rafId = window.requestAnimationFrame(renderFrame);
    if (document.hidden) return;

    const isDark = document.documentElement.dataset.mode === 'dark';
    ctx.clearRect(0, 0, width, height);

    for (const flake of flakes) {
      flake.phase += flake.phaseSpeed;
      flake.y += flake.speedY;
      flake.x += flake.driftX + Math.sin(flake.phase) * 0.4;
      flake.rotation += flake.spin;

      if (flake.y > height + 14) {
        Object.assign(flake, createSnowFlake(width, height, false));
      } else if (flake.x < -14) {
        flake.x = width + 10;
      } else if (flake.x > width + 14) {
        flake.x = -10;
      }

      if (flake.kind === 'sparkle') {
        const twinkle = 0.55 + 0.45 * Math.sin(flake.phase * 2.4);
        ctx.fillStyle = isDark
          ? `rgba(251, 191, 36, ${(flake.opacity * twinkle).toFixed(2)})`
          : `rgba(217, 119, 6, ${(flake.opacity * 0.72 * twinkle).toFixed(2)})`;
        drawFourPointStar(ctx, flake.x, flake.y, flake.radius * 1.4, flake.rotation);
      } else if (flake.kind === 'crystal') {
        ctx.strokeStyle = isDark
          ? `rgba(241, 245, 249, ${(flake.opacity * 0.8).toFixed(2)})`
          : `rgba(180, 125, 118, ${(flake.opacity * 0.48).toFixed(2)})`;
        drawCrystal(ctx, flake.x, flake.y, flake.radius, flake.rotation);
      } else {
        ctx.fillStyle = isDark
          ? `rgba(248, 250, 252, ${(flake.opacity * 0.85).toFixed(2)})`
          : `rgba(200, 150, 145, ${(flake.opacity * 0.4).toFixed(2)})`;
        ctx.beginPath();
        ctx.arc(flake.x, flake.y, flake.radius, 0, Math.PI * 2);
        ctx.fill();
      }
    }

    for (let i = burstParticles.length - 1; i >= 0; i -= 1) {
      const p = burstParticles[i];
      p.life += 1;
      if (p.life >= p.maxLife) {
        burstParticles.splice(i, 1);
        continue;
      }
      p.x += p.vx;
      p.y += p.vy;
      p.vy += 0.045;
      p.vx *= 0.992;
      p.rotation += p.spin;
      const alpha = Math.max(0, 1 - p.life / p.maxLife);

      ctx.save();
      ctx.globalAlpha = alpha;
      if (p.shape === 'star') {
        ctx.fillStyle = p.color;
        drawFourPointStar(ctx, p.x, p.y, p.size, p.rotation);
      } else if (p.shape === 'flake') {
        ctx.strokeStyle = p.color;
        drawCrystal(ctx, p.x, p.y, p.size, p.rotation);
      } else {
        ctx.translate(p.x, p.y);
        ctx.rotate(p.rotation);
        ctx.fillStyle = p.color;
        ctx.fillRect(-p.size * 0.55, -p.size * 0.3, p.size * 1.1, p.size * 0.6);
      }
      ctx.restore();
    }
  };

  rafId = window.requestAnimationFrame(renderFrame);
  window.addEventListener('resize', resize);
  resizeCleanup = () => window.removeEventListener('resize', resize);
}

function stopSnowfall(): void {
  if (rafId) {
    window.cancelAnimationFrame(rafId);
    rafId = 0;
  }
  resizeCleanup?.();
  resizeCleanup = null;
  snowCanvas?.remove();
  snowCanvas = null;
  lightsBarEl?.remove();
  lightsBarEl = null;
  burstParticles = [];
  if (toastTimer !== null) {
    window.clearTimeout(toastTimer);
    toastTimer = null;
  }
  toastEl?.remove();
  toastEl = null;
}

function showFestiveToast(message: string): void {
  if (!toastEl) {
    const node = document.createElement('div');
    node.className = 'christmas-toast';
    node.setAttribute('role', 'status');
    node.setAttribute('aria-live', 'polite');
    document.body.append(node);
    toastEl = node;
  }
  toastEl.replaceChildren();
  const iconSpan = document.createElement('span');
  iconSpan.className = 'christmas-toast-star';
  iconSpan.setAttribute('aria-hidden', 'true');
  iconSpan.textContent = '✦';
  const textSpan = document.createElement('span');
  textSpan.textContent = message;
  toastEl.append(iconSpan, textSpan);
  toastEl.classList.remove('show');
  void toastEl.offsetWidth;
  toastEl.classList.add('show');
  if (toastTimer !== null) window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => {
    toastEl?.classList.remove('show');
  }, 3400);
}

export function triggerChristmasBurst(customMessage?: string): void {
  if (!activeEnabled) return;
  const width = window.innerWidth || 1280;
  const origins = [
    { x: width * 0.5, y: 52 },
    { x: width * 0.25, y: 36 },
    { x: width * 0.75, y: 36 },
  ];
  for (const origin of origins) {
    for (let i = 0; i < 20; i += 1) {
      const angle = Math.PI * 0.15 + Math.random() * Math.PI * 0.7;
      const speed = 1.8 + Math.random() * 4.2;
      const roll = Math.random();
      burstParticles.push({
        x: origin.x + (Math.random() - 0.5) * 80,
        y: origin.y + (Math.random() - 0.5) * 20,
        vx: Math.cos(angle) * speed * (Math.random() < 0.5 ? -1 : 1) * 0.75,
        vy: Math.sin(angle) * speed * 0.65 - 1.4,
        size: 3.5 + Math.random() * 4.8,
        color: BURST_COLORS[Math.floor(Math.random() * BURST_COLORS.length)],
        rotation: Math.random() * Math.PI * 2,
        spin: (Math.random() - 0.5) * 0.16,
        life: 0,
        maxLife: 110 + Math.random() * 60,
        shape: roll < 0.36 ? 'star' : roll < 0.68 ? 'flake' : 'confetti',
      });
    }
  }
  const msg = customMessage?.trim()
    || DEFAULT_TOAST_MESSAGES[Math.floor(Math.random() * DEFAULT_TOAST_MESSAGES.length)];
  showFestiveToast(msg);
}

export function applyChristmasState(enabled: boolean): void {
  activeEnabled = enabled;
  document.documentElement.classList.toggle('christmas', enabled);
  bindLogoEasterEgg();
  updateBrandLogos(enabled);
  if (enabled) startSnowfall();
  else stopSnowfall();
  for (const listener of changeListeners) listener(enabled);
}

export function initChristmasRuntime(): void {
  applyChristmasState(resolveChristmasEnabled(readLocalPref()));
}

export function syncChristmasFromSettings(settings: { christmasTheme?: unknown } | null | undefined): void {
  const pref = settings?.christmasTheme !== undefined
    ? normalizeChristmasPreference(settings.christmasTheme)
    : readLocalPref();
  writeLocalPref(pref);
  applyChristmasState(resolveChristmasEnabled(pref));
}

export async function setChristmasTheme(
  enabled: boolean,
  persist?: (patch: Record<string, unknown>) => Promise<unknown>,
): Promise<void> {
  const pref: ChristmasPreference = enabled ? 'on' : 'off';
  writeLocalPref(pref);
  applyChristmasState(enabled);
  if (persist) {
    try {
      await persist({ christmasTheme: pref });
    } catch {
      // local preference already applied
    }
  }
}
