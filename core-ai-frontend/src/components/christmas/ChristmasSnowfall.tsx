import { useEffect, useRef, useState } from 'react';
import { Sparkles } from 'lucide-react';
import { CHRISTMAS_BURST_EVENT, useChristmasTheme } from '../../hooks/useChristmasTheme';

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

const BURST_COLORS = ['#ef4444', '#fbbf24', '#22c55e', '#f8fafc', '#fb7185', '#38bdf8'];
const DEFAULT_TOAST_MESSAGES = [
  'Merry Christmas! Warm wishes & happy building!',
  'Ho ho ho! May your builds stay green and your latency stay low!',
  'Season’s greetings from core-ai — let it snow!',
];

function createSnowFlake(width: number, height: number, randomY: boolean): SnowFlake {
  const roll = Math.random();
  const kind: SnowFlake['kind'] = roll < 0.22 ? 'crystal' : roll < 0.34 ? 'sparkle' : 'dot';
  return {
    x: Math.random() * width,
    y: randomY ? Math.random() * height : -12 - Math.random() * 40,
    radius: kind === 'crystal' ? 3.2 + Math.random() * 2.6 : kind === 'sparkle' ? 1.8 + Math.random() * 1.6 : 1.4 + Math.random() * 2.6,
    speedY: kind === 'sparkle' ? 0.25 + Math.random() * 0.45 : 0.45 + Math.random() * 0.95,
    driftX: (Math.random() - 0.5) * 0.38,
    phase: Math.random() * Math.PI * 2,
    phaseSpeed: 0.008 + Math.random() * 0.014,
    opacity: kind === 'sparkle' ? 0.45 + Math.random() * 0.45 : 0.35 + Math.random() * 0.48,
    kind,
    rotation: Math.random() * Math.PI * 2,
    spin: (Math.random() - 0.5) * 0.025,
  };
}

function drawCrystal(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, rotation: number) {
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(rotation);
  ctx.lineWidth = 1.1;
  ctx.beginPath();
  for (let i = 0; i < 3; i++) {
    const angle = (i * Math.PI) / 3;
    ctx.moveTo(-Math.cos(angle) * r, -Math.sin(angle) * r);
    ctx.lineTo(Math.cos(angle) * r, Math.sin(angle) * r);
  }
  ctx.stroke();
  ctx.restore();
}

function drawFourPointStar(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, rotation: number) {
  ctx.save();
  ctx.translate(x, y);
  ctx.rotate(rotation);
  ctx.beginPath();
  for (let i = 0; i < 8; i++) {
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

export default function ChristmasSnowfall({ density = 'normal' }: { density?: 'normal' | 'rich' }) {
  const { enabled } = useChristmasTheme();
  if (!enabled) return null;
  return <ActiveSnowfall density={density} />;
}

function ActiveSnowfall({ density }: { density: 'normal' | 'rich' }) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const burstRef = useRef<BurstParticle[]>([]);
  const toastTimerRef = useRef<number | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  useEffect(() => {
    const spawnBurst = (customMessage?: string) => {
      const width = window.innerWidth || 1280;
      const origins = [
        { x: width * 0.5, y: 42 },
        { x: width * 0.24, y: 24 },
        { x: width * 0.76, y: 24 },
      ];
      for (const origin of origins) {
        for (let i = 0; i < 22; i++) {
          const angle = Math.PI * 0.15 + Math.random() * Math.PI * 0.7;
          const speed = 1.8 + Math.random() * 4.4;
          const roll = Math.random();
          burstRef.current.push({
            x: origin.x + (Math.random() - 0.5) * 80,
            y: origin.y + (Math.random() - 0.5) * 20,
            vx: Math.cos(angle) * speed * (Math.random() < 0.5 ? -1 : 1) * 0.75,
            vy: Math.sin(angle) * speed * 0.65 - 1.4,
            size: 3.5 + Math.random() * 5,
            color: BURST_COLORS[Math.floor(Math.random() * BURST_COLORS.length)],
            rotation: Math.random() * Math.PI * 2,
            spin: (Math.random() - 0.5) * 0.16,
            life: 0,
            maxLife: 110 + Math.random() * 65,
            shape: roll < 0.36 ? 'star' : roll < 0.68 ? 'flake' : 'confetti',
          });
        }
      }
      const nextMessage = customMessage?.trim()
        || DEFAULT_TOAST_MESSAGES[Math.floor(Math.random() * DEFAULT_TOAST_MESSAGES.length)];
      setToast(nextMessage);
      if (toastTimerRef.current !== null) window.clearTimeout(toastTimerRef.current);
      toastTimerRef.current = window.setTimeout(() => setToast(null), 3400);
    };

    const handleBurst = (event: Event) => {
      const detail = (event as CustomEvent<{ message?: string }>).detail;
      spawnBurst(detail?.message);
    };

    window.addEventListener(CHRISTMAS_BURST_EVENT, handleBurst);
    return () => {
      window.removeEventListener(CHRISTMAS_BURST_EVENT, handleBurst);
      if (toastTimerRef.current !== null) {
        window.clearTimeout(toastTimerRef.current);
        toastTimerRef.current = null;
      }
    };
  }, []);

  useEffect(() => {
    const reducedMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
    if (reducedMotion) return;
    if (typeof navigator !== 'undefined' && /jsdom/i.test(navigator.userAgent)) return;

    const canvas = canvasRef.current;
    if (!canvas) return;
    let ctx: CanvasRenderingContext2D | null = null;
    try {
      ctx = canvas.getContext('2d');
    } catch {
      ctx = null;
    }
    if (!ctx) return;

    const flakeCount = density === 'rich' ? 74 : 44;
    let width = window.innerWidth;
    let height = window.innerHeight;
    let dpr = Math.min(window.devicePixelRatio || 1, 2);

    const resize = () => {
      width = window.innerWidth;
      height = window.innerHeight;
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      canvas.width = Math.max(1, Math.floor(width * dpr));
      canvas.height = Math.max(1, Math.floor(height * dpr));
      ctx!.setTransform(dpr, 0, 0, dpr, 0, 0);
    };
    resize();

    const flakes: SnowFlake[] = Array.from({ length: flakeCount }, () => createSnowFlake(width, height, true));
    let rafId = 0;

    const renderFrame = () => {
      rafId = window.requestAnimationFrame(renderFrame);
      if (document.hidden) return;

      const isDark = document.documentElement.classList.contains('dark');
      ctx!.clearRect(0, 0, width, height);

      for (const flake of flakes) {
        flake.phase += flake.phaseSpeed;
        flake.y += flake.speedY;
        flake.x += flake.driftX + Math.sin(flake.phase) * 0.42;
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
          ctx!.fillStyle = isDark
            ? `rgba(251, 191, 36, ${(flake.opacity * twinkle).toFixed(2)})`
            : `rgba(217, 119, 6, ${(flake.opacity * 0.72 * twinkle).toFixed(2)})`;
          drawFourPointStar(ctx!, flake.x, flake.y, flake.radius * 1.4, flake.rotation);
        } else if (flake.kind === 'crystal') {
          ctx!.strokeStyle = isDark
            ? `rgba(241, 245, 249, ${(flake.opacity * 0.85).toFixed(2)})`
            : `rgba(180, 125, 118, ${(flake.opacity * 0.52).toFixed(2)})`;
          drawCrystal(ctx!, flake.x, flake.y, flake.radius, flake.rotation);
        } else {
          ctx!.fillStyle = isDark
            ? `rgba(248, 250, 252, ${flake.opacity.toFixed(2)})`
            : `rgba(200, 150, 145, ${(flake.opacity * 0.42).toFixed(2)})`;
          ctx!.beginPath();
          ctx!.arc(flake.x, flake.y, flake.radius, 0, Math.PI * 2);
          ctx!.fill();
        }
      }

      const activeBurst = burstRef.current;
      for (let i = activeBurst.length - 1; i >= 0; i--) {
        const p = activeBurst[i];
        p.life += 1;
        if (p.life >= p.maxLife) {
          activeBurst.splice(i, 1);
          continue;
        }
        p.x += p.vx;
        p.y += p.vy;
        p.vy += 0.045;
        p.vx *= 0.992;
        p.rotation += p.spin;
        const alpha = Math.max(0, 1 - p.life / p.maxLife);

        ctx!.save();
        ctx!.globalAlpha = alpha;
        if (p.shape === 'star') {
          ctx!.fillStyle = p.color;
          drawFourPointStar(ctx!, p.x, p.y, p.size, p.rotation);
        } else if (p.shape === 'flake') {
          ctx!.strokeStyle = p.color;
          drawCrystal(ctx!, p.x, p.y, p.size, p.rotation);
        } else {
          ctx!.translate(p.x, p.y);
          ctx!.rotate(p.rotation);
          ctx!.fillStyle = p.color;
          ctx!.fillRect(-p.size * 0.55, -p.size * 0.3, p.size * 1.1, p.size * 0.6);
        }
        ctx!.restore();
      }
    };

    rafId = window.requestAnimationFrame(renderFrame);
    window.addEventListener('resize', resize);
    return () => {
      window.cancelAnimationFrame(rafId);
      window.removeEventListener('resize', resize);
    };
  }, [density]);

  return (
    <>
      <canvas
        ref={canvasRef}
        aria-hidden="true"
        className="fixed inset-0 z-30 pointer-events-none"
      />
      {toast && (
        <div
          role="status"
          aria-live="polite"
          className="christmas-toast-enter fixed top-9 left-1/2 z-50 pointer-events-none flex items-center gap-2 px-4 py-2 rounded-full border shadow-lg text-xs font-medium"
          style={{
            background: 'var(--color-bg-secondary)',
            borderColor: 'var(--christmas-gold)',
            color: 'var(--color-text)',
            boxShadow: '0 10px 30px rgba(0, 0, 0, 0.18)',
          }}
        >
          <Sparkles size={14} style={{ color: 'var(--christmas-gold)' }} aria-hidden="true" />
          <span>{toast}</span>
        </div>
      )}
    </>
  );
}
