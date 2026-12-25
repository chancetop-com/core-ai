import type { CSSProperties } from 'react';
import { useChristmasTheme } from '../../hooks/useChristmasTheme';

interface BulbSpec {
  cx: number;
  cy: number;
  fill: string;
  glow: string;
  delay: string;
  duration: string;
}

const BULB_PALETTE = [
  { fill: '#ef4444', glow: 'rgba(239, 68, 68, 0.85)' },
  { fill: '#fbbf24', glow: 'rgba(251, 191, 36, 0.88)' },
  { fill: '#22c55e', glow: 'rgba(34, 197, 94, 0.85)' },
  { fill: '#38bdf8', glow: 'rgba(56, 189, 248, 0.85)' },
  { fill: '#f43f5e', glow: 'rgba(244, 63, 94, 0.85)' },
  { fill: '#fde047', glow: 'rgba(253, 224, 71, 0.88)' },
];

const BULBS: BulbSpec[] = Array.from({ length: 24 }, (_, idx) => {
  const x = 25 + idx * 50;
  const arcOffset = Math.abs(((idx % 4) - 1.5)) * 2.2;
  const y = 13.5 - arcOffset;
  const palette = BULB_PALETTE[idx % BULB_PALETTE.length];
  return {
    cx: x,
    cy: y,
    fill: palette.fill,
    glow: palette.glow,
    delay: `${((idx * 0.37) % 2.4).toFixed(2)}s`,
    duration: `${(2.2 + (idx % 4) * 0.45).toFixed(2)}s`,
  };
});

export default function ChristmasLightsBar({ className = '' }: { className?: string }) {
  const { enabled } = useChristmasTheme();
  if (!enabled) return null;

  return (
    <div
      aria-hidden="true"
      className={`pointer-events-none select-none w-full overflow-hidden border-b ${className}`}
      style={{ height: '24px', borderColor: 'var(--color-border)' }}
    >
      <div className="christmas-candy-stripe w-full" />
      <svg
        viewBox="0 0 1200 22"
        preserveAspectRatio="none"
        className="w-full h-[21px] block"
      >
        <path
          d="M0 2 Q100 14 200 2 T400 2 T600 2 T800 2 T1000 2 T1200 2"
          fill="none"
          stroke="var(--color-border)"
          strokeWidth="1.5"
          opacity="0.85"
        />
        {BULBS.map(bulb => {
          const style = {
            '--bulb-glow': bulb.glow,
            '--bulb-delay': bulb.delay,
            '--bulb-duration': bulb.duration,
          } as CSSProperties;
          const cy = bulb.cy - 2;
          return (
            <g key={bulb.cx} className="christmas-bulb" style={style}>
              <rect
                x={bulb.cx - 2.1}
                y={cy - 4.4}
                width="4.2"
                height="3"
                rx="1"
                fill="#475569"
              />
              <ellipse cx={bulb.cx} cy={cy + 2} rx="3.8" ry="5.4" fill={bulb.fill} />
              <ellipse cx={bulb.cx - 1.2} cy={cy + 0.3} rx="1" ry="1.8" fill="#ffffff" opacity="0.65" />
            </g>
          );
        })}
      </svg>
    </div>
  );
}
