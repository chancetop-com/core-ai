import { useState, type ReactNode } from 'react';
import { Check, Copy } from 'lucide-react';

export type ApiCodeMethod = 'GET' | 'POST' | 'PUT' | 'DELETE' | 'KAFKA' | 'JSON';

interface ApiCodeBlockProps {
  code: string;
  displayCode?: string;
  method?: ApiCodeMethod;
  endpoint?: string;
  step?: number;
  title?: string;
  maxHeight?: string;
  compact?: boolean;
}

const METHOD_STYLES: Record<ApiCodeMethod, { bg: string; color: string; border: string }> = {
  POST: { bg: 'rgba(99, 102, 241, 0.2)', color: '#a5b4fc', border: 'rgba(129, 140, 248, 0.35)' },
  GET: { bg: 'rgba(34, 197, 94, 0.16)', color: '#86efac', border: 'rgba(74, 222, 128, 0.32)' },
  PUT: { bg: 'rgba(245, 158, 11, 0.18)', color: '#fcd34d', border: 'rgba(251, 191, 36, 0.32)' },
  DELETE: { bg: 'rgba(239, 68, 68, 0.18)', color: '#fca5a5', border: 'rgba(248, 113, 113, 0.32)' },
  KAFKA: { bg: 'rgba(168, 85, 247, 0.2)', color: '#d8b4fe', border: 'rgba(192, 132, 252, 0.35)' },
  JSON: { bg: 'rgba(148, 163, 184, 0.16)', color: '#cbd5e1', border: 'rgba(148, 163, 184, 0.28)' },
};

const TOKEN_RE =
  /("(?:\\.|[^"\\])*"(?=\s*:))|("(?:\\.|[^"\\])*")|('(?:\\.|[^'\\])*')|(\$[A-Z_][A-Z0-9_]*|\b[A-Z_][A-Z0-9_]*(?==))|(\b(?:curl|jq)\b)|(\s-(?:X|H|d|N|s|r)\b)|(\b(?:POST|GET|PUT|DELETE)\b)|(\b(?:true|false|null)\b)|(\b\d+(?:\.\d+)?\b)/g;

function highlightLine(line: string, lineIdx: number): ReactNode {
  const trimmed = line.trimStart();
  if (trimmed.startsWith('#')) {
    return (
      <span key={lineIdx} style={{ color: '#64748b', fontStyle: 'italic' }}>
        {line}
      </span>
    );
  }

  const nodes: ReactNode[] = [];
  let lastIndex = 0;
  let match: RegExpExecArray | null;
  let tokenIdx = 0;

  TOKEN_RE.lastIndex = 0;
  while ((match = TOKEN_RE.exec(line)) !== null) {
    if (match.index > lastIndex) {
      nodes.push(line.slice(lastIndex, match.index));
    }
    const text = match[0];
    let color = '#e2e8f0';
    let fontWeight: number | undefined;

    if (match[1]) {
      color = '#a5b4fc';
    } else if (match[2] || match[3]) {
      color = '#86efac';
    } else if (match[4]) {
      color = '#f0abfc';
    } else if (match[5]) {
      color = '#38bdf8';
      fontWeight = 600;
    } else if (match[6]) {
      color = '#7dd3fc';
    } else if (match[7]) {
      color = '#c4b5fd';
      fontWeight = 600;
    } else if (match[8] || match[9]) {
      color = '#fcd34d';
    }

    nodes.push(
      <span key={`${lineIdx}-${tokenIdx++}`} style={{ color, fontWeight }}>
        {text}
      </span>,
    );
    lastIndex = match.index + text.length;
  }

  if (lastIndex < line.length) {
    nodes.push(line.slice(lastIndex));
  }

  return nodes.length > 0 ? nodes : line;
}

export default function ApiCodeBlock({
  code,
  displayCode,
  method,
  endpoint,
  step,
  title,
  maxHeight,
  compact = false,
}: ApiCodeBlockProps) {
  const [copied, setCopied] = useState(false);

  const handleCopy = () => {
    navigator.clipboard?.writeText(code);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1800);
  };

  const rendered = displayCode ?? code;
  const lines = rendered.split('\n');
  const methodStyle = method ? METHOD_STYLES[method] : null;
  const showHeader = Boolean(method || endpoint || step != null || title);

  return (
    <div
      className="rounded-lg overflow-hidden border"
      style={{
        background: '#0f172a',
        borderColor: 'rgba(51, 65, 85, 0.85)',
        boxShadow: '0 1px 2px rgba(15, 23, 42, 0.14)',
      }}
    >
      {showHeader && (
        <div
          className="flex items-center justify-between gap-2 px-3 py-1.5 border-b"
          style={{
            background: '#1e293b',
            borderColor: 'rgba(51, 65, 85, 0.8)',
          }}
        >
          <div className="flex items-center gap-2 min-w-0">
            {step != null && (
              <span
                className="inline-flex items-center justify-center w-4 h-4 rounded-full text-[10px] font-semibold shrink-0"
                style={{
                  background: 'rgba(99, 102, 241, 0.25)',
                  color: '#c7d2fe',
                }}
              >
                {step}
              </span>
            )}
            {method && methodStyle && (
              <span
                className="px-1.5 py-0.5 rounded text-[10px] font-mono font-semibold tracking-wide shrink-0 border"
                style={{
                  background: methodStyle.bg,
                  color: methodStyle.color,
                  borderColor: methodStyle.border,
                }}
              >
                {method}
              </span>
            )}
            {title && (
              <span
                className="text-[11px] font-medium truncate"
                style={{ color: '#e2e8f0' }}
                title={title}
              >
                {title}
              </span>
            )}
            {endpoint && (
              <code
                className="text-[11px] font-mono truncate"
                style={{ color: '#94a3b8' }}
                title={endpoint}
              >
                {endpoint}
              </code>
            )}
          </div>
          <button
            type="button"
            onClick={handleCopy}
            className="inline-flex items-center gap-1 px-2 py-0.5 rounded text-[11px] font-medium shrink-0 cursor-pointer transition-colors"
            style={{
              background: copied ? 'rgba(34, 197, 94, 0.18)' : 'rgba(148, 163, 184, 0.12)',
              color: copied ? '#86efac' : '#cbd5e1',
            }}
            aria-label={title ? `Copy ${title}` : 'Copy code'}
          >
            {copied ? <Check size={11} /> : <Copy size={11} />}
            <span>{copied ? 'Copied' : 'Copy'}</span>
          </button>
        </div>
      )}

      <div className="relative">
        {!showHeader && (
          <button
            type="button"
            onClick={handleCopy}
            className="absolute top-2 right-2 inline-flex items-center gap-1 px-2 py-0.5 rounded text-[11px] font-medium cursor-pointer transition-colors z-10"
            style={{
              background: copied ? 'rgba(34, 197, 94, 0.22)' : 'rgba(30, 41, 59, 0.9)',
              color: copied ? '#86efac' : '#cbd5e1',
              border: '1px solid rgba(71, 85, 105, 0.6)',
            }}
            aria-label="Copy code"
          >
            {copied ? <Check size={11} /> : <Copy size={11} />}
            <span>{copied ? 'Copied' : 'Copy'}</span>
          </button>
        )}
        <pre
          className={`m-0 font-mono overflow-x-auto whitespace-pre ${compact ? 'px-2.5 py-2 text-[11px]' : 'px-3 py-2.5 text-[11.5px]'}`}
          style={{
            color: '#e2e8f0',
            lineHeight: 1.6,
            maxHeight: maxHeight || 'none',
          }}
        >
          {lines.map((line, idx) => (
            <span key={idx}>
              {highlightLine(line, idx)}
              {idx < lines.length - 1 ? '\n' : ''}
            </span>
          ))}
        </pre>
      </div>
    </div>
  );
}
