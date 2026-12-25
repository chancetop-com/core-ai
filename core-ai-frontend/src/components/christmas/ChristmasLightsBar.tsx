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
      className={`pointer-events-none select-none w-full overflow-hidden ${className}`}
      style={{ height: '28px' }}
    >
      <div className="christmas-candy-stripe w-full" />
      <svg
        viewBox="0 0 1200 26"
        preserveAspectRatio="none"
        className="w-full h-[25px] block"
      >
        <path
          d="M0 3 Q100 17 200 3 T400 3 T600 3 T800 3 T1000 3 T1200 3"
          fill="none"
          stroke="var(--color-border)"
          strokeWidth="1.6"
          opacity="0.85"
        />
        {BULBS.map(bulb => {
          const style = {
            '--bulb-glow': bulb.glow,
            '--bulb-delay': bulb.delay,
            '--bulb-duration': bulb.duration,
          } as CSSProperties;
          return (
            <g key={bulb.cx} className="christmas-bulb" style={style}>
              <rect
                x={bulb.cx - 2.3}
                y={bulb.cy - 5}
                width="4.6"
                height="3.4"
                rx="1"
                fill="#475569"
              />
              <ellipse cx={bulb.cx} cy={bulb.cy + 2.4} rx="4.2" ry="6.2" fill={bulb.fill} />
              <ellipse cx={bulb.cx - 1.3} cy={bulb.cy + 0.5} rx="1.1" ry="2" fill="#ffffff" opacity="0.65" />
            </g>
          );
        })}
      </svg>
    </div>
  );
}
