import { useState } from 'react';
import { ChevronDown, ChevronRight, Brain, Loader2, Snowflake, Sparkles } from 'lucide-react';
import { useChristmasTheme } from '../../../hooks/useChristmasTheme';

export default function ThinkingBlock({ thinking, isStreaming }: { thinking: string; isStreaming: boolean }) {
  const [expanded, setExpanded] = useState(isStreaming);
  const { enabled: christmas } = useChristmasTheme();
  return (
    <div className="mb-2 rounded-xl border text-xs"
      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)' }}>
      <button onClick={() => setExpanded(e => !e)}
        className="flex items-center gap-1.5 w-full px-3 py-2 cursor-pointer"
        style={{ color: 'var(--color-text-secondary)' }}>
        {expanded ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
        {christmas ? <Sparkles size={14} style={{ color: 'var(--christmas-gold)' }} /> : <Brain size={14} />}
        <span className="font-medium">Thinking</span>
        {isStreaming && (
          christmas
            ? <Snowflake size={12} className="christmas-spin-slow ml-1" style={{ color: 'var(--christmas-ice)' }} />
            : <Loader2 size={12} className="animate-spin ml-1" />
        )}
      </button>
      {expanded && (
        <div className="px-3 pb-2 border-t" style={{ borderColor: 'var(--color-border)' }}>
          <pre className="whitespace-pre-wrap font-mono opacity-70 leading-relaxed"
            style={{ color: 'var(--color-text-secondary)', fontSize: '11px' }}>
            {thinking}
          </pre>
        </div>
      )}
    </div>
  );
}
