import { useEffect, useState } from 'react';
import {
  Check,
  ChevronDown,
  ChevronRight,
  Clock,
  Code2,
  Copy,
  Eye,
  EyeOff,
  GitBranch,
  Info,
  Layers,
  Maximize2,
  Radio,
  X,
  Zap,
} from 'lucide-react';
import { useCapabilities } from '../../api/capabilities';
import ApiCodeBlock, { type ApiCodeMethod } from '../../components/ApiCodeBlock';
import { maskApiKey, readStoredApiKey } from '../../components/apiKeyDisplay';

type ApiTabKey = 'call' | 'trigger' | 'session' | 'fork' | 'kafka';
type ForkPreset = 'async' | 'switch' | 'stream';

interface CodeStep {
  id: string;
  step?: number;
  method: ApiCodeMethod;
  title?: string;
  shortLabel?: string;
  endpoint?: string;
  code: string;
}

interface ParamDoc {
  name: string;
  location?: 'header' | 'body';
  type: string;
  description: string;
}

export function CollapsibleApiUsage({ agentId, agentName, agentType }: { agentId: string; agentName?: string; agentType?: string }) {
  const [open, setOpen] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const [revealKey, setRevealKey] = useState(false);
  const [tab, setTab] = useState<ApiTabKey>(agentType === 'LLM_CALL' ? 'call' : 'trigger');
  const [forkPreset, setForkPreset] = useState<ForkPreset>('async');
  const hasStoredKey = Boolean(readStoredApiKey());
  const isLlmCall = agentType === 'LLM_CALL';

  useEffect(() => {
    if (!expanded) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setExpanded(false);
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [expanded]);

  return (
    <>
      <div
        className="rounded-xl border overflow-hidden"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
      >
        <div className="w-full flex items-center justify-between gap-2 px-4 py-3">
          <button
            type="button"
            aria-expanded={open}
            onClick={() => setOpen(prev => !prev)}
            className="flex-1 flex items-center gap-2.5 min-w-0 text-left cursor-pointer"
          >
            <span
              className="inline-flex items-center justify-center w-6 h-6 rounded-md shrink-0"
              style={{ background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }}
            >
              <Code2 size={14} />
            </span>
            <h3 className="font-semibold text-sm whitespace-nowrap shrink-0" style={{ color: 'var(--color-text)' }}>
              API Usage
            </h3>
            {!open && (
              <span
                className="inline-flex items-center px-1.5 py-0.5 rounded text-[10px] font-medium truncate"
                style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}
              >
                {isLlmCall ? 'REST' : 'REST · SSE · Fork'}
              </span>
            )}
          </button>

          <div className="flex items-center gap-1 shrink-0">
            {open && hasStoredKey && (
              <button
                type="button"
                onClick={() => setRevealKey(prev => !prev)}
                className="p-1.5 rounded-md cursor-pointer transition-colors hover:opacity-80"
                style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}
                title={revealKey ? 'Mask API key in preview' : 'Show API key in preview'}
                aria-label={revealKey ? 'Mask API key' : 'Reveal API key'}
              >
                {revealKey ? <EyeOff size={13} /> : <Eye size={13} />}
              </button>
            )}
            {open && (
              <button
                type="button"
                onClick={() => setExpanded(true)}
                className="p-1.5 rounded-md cursor-pointer transition-colors hover:opacity-80"
                style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}
                title="Open wide API reference"
                aria-label="Open wide API reference"
              >
                <Maximize2 size={13} />
              </button>
            )}
            <button
              type="button"
              onClick={() => setOpen(prev => !prev)}
              className="p-1 rounded cursor-pointer hover:opacity-80"
              style={{ color: 'var(--color-text-secondary)' }}
              aria-label={open ? 'Collapse' : 'Expand'}
            >
              {open ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
            </button>
          </div>
        </div>

        {open && (
          <div className="border-t p-3.5" style={{ borderColor: 'var(--color-border)' }}>
            <ApiUsagePanel
              agentId={agentId}
              agentName={agentName}
              agentType={agentType}
              activeTab={tab}
              onTabChange={setTab}
              forkPreset={forkPreset}
              onForkPresetChange={setForkPreset}
              revealKey={revealKey}
            />
          </div>
        )}
      </div>

      {expanded && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center p-4"
          style={{ background: 'rgba(15, 23, 42, 0.55)', backdropFilter: 'blur(2px)' }}
          onClick={() => setExpanded(false)}
        >
          <div
            role="dialog"
            aria-modal="true"
            aria-label="API Usage Reference"
            className="w-full max-w-3xl max-h-[86vh] rounded-2xl border shadow-2xl flex flex-col overflow-hidden"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
            onClick={event => event.stopPropagation()}
          >
            <div
              className="flex items-center justify-between gap-3 px-5 py-3.5 border-b shrink-0"
              style={{ borderColor: 'var(--color-border)' }}
            >
              <div className="flex items-center gap-2.5 min-w-0">
                <span
                  className="inline-flex items-center justify-center w-7 h-7 rounded-lg shrink-0"
                  style={{ background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }}
                >
                  <Code2 size={15} />
                </span>
                <div className="min-w-0">
                  <div className="text-sm font-semibold" style={{ color: 'var(--color-text)' }}>
                    API Reference
                  </div>
                  <div className="text-[11px] font-mono truncate" style={{ color: 'var(--color-text-secondary)' }}>
                    agent_id: {agentId}{agentName ? ` · name: ${agentName}` : ''}
                  </div>
                </div>
              </div>
              <div className="flex items-center gap-2 shrink-0">
                {hasStoredKey && (
                  <button
                    type="button"
                    onClick={() => setRevealKey(prev => !prev)}
                    className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-md text-xs font-medium cursor-pointer"
                    style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}
                  >
                    {revealKey ? <EyeOff size={13} /> : <Eye size={13} />}
                    <span>{revealKey ? 'Hide key' : 'Show key'}</span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={() => setExpanded(false)}
                  className="p-1.5 rounded-lg cursor-pointer hover:opacity-80"
                  style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}
                  aria-label="Close API reference"
                >
                  <X size={15} />
                </button>
              </div>
            </div>

            <div className="p-5 overflow-y-auto flex-1">
              <ApiUsagePanel
                agentId={agentId}
                agentName={agentName}
                agentType={agentType}
                activeTab={tab}
                onTabChange={setTab}
                forkPreset={forkPreset}
                onForkPresetChange={setForkPreset}
                revealKey={revealKey}
                wide
              />
            </div>
          </div>
        </div>
      )}
    </>
  );
}

interface ApiUsagePanelProps {
  agentId: string;
  agentName?: string;
  agentType?: string;
  activeTab?: ApiTabKey;
  onTabChange?: (tab: ApiTabKey) => void;
  forkPreset?: ForkPreset;
  onForkPresetChange?: (preset: ForkPreset) => void;
  revealKey?: boolean;
  wide?: boolean;
}

export function ApiUsagePanel({
  agentId,
  agentName,
  agentType,
  activeTab: controlledTab,
  onTabChange,
  forkPreset: controlledForkPreset,
  onForkPresetChange,
  revealKey = false,
  wide = false,
}: ApiUsagePanelProps) {
  const capabilities = useCapabilities();
  const kafka = capabilities.asyncKafka;
  const isLlmCall = agentType === 'LLM_CALL';
  const targetType = isLlmCall ? 'LLM_CALL' : 'AGENT';

  const [internalTab, setInternalTab] = useState<ApiTabKey>(isLlmCall ? 'call' : 'trigger');
  const [internalForkPreset, setInternalForkPreset] = useState<ForkPreset>('async');
  const [copiedAll, setCopiedAll] = useState(false);
  const [docsOpen, setDocsOpen] = useState(wide);

  const tab = controlledTab ?? internalTab;
  const setTab = (next: ApiTabKey) => {
    setInternalTab(next);
    onTabChange?.(next);
  };
  const forkPreset = controlledForkPreset ?? internalForkPreset;
  const setForkPreset = (next: ForkPreset) => {
    setInternalForkPreset(next);
    onForkPresetChange?.(next);
  };

  const storedKey = readStoredApiKey();
  const rawKey = storedKey || '<YOUR_API_KEY>';
  const displayKey = storedKey && !revealKey ? maskApiKey(storedKey) : rawKey;
  const baseUrl = window.location.origin;

  const maskForDisplay = (text: string) =>
    storedKey && !revealKey ? text.split(rawKey).join(displayKey) : text;

  const tabs: { key: ApiTabKey; label: string; icon: typeof Zap }[] = isLlmCall
    ? [
        { key: 'call', label: 'Call', icon: Zap },
        { key: 'trigger', label: 'Async', icon: Clock },
        ...(kafka.enabled ? [{ key: 'kafka' as const, label: 'Kafka', icon: Layers }] : []),
      ]
    : [
        { key: 'trigger', label: 'Trigger', icon: Zap },
        { key: 'session', label: 'Session', icon: Radio },
        { key: 'fork', label: 'Fork', icon: GitBranch },
        ...(kafka.enabled ? [{ key: 'kafka' as const, label: 'Kafka', icon: Layers }] : []),
      ];

  const activeTab = tabs.some(item => item.key === tab) ? tab : tabs[0].key;

  const resultTopic = kafka.resultTopic || '<RESULT_TOPIC>';
  const requestTopic = kafka.requestTopic || '<REQUEST_TOPIC>';

  const tabContent = buildTabContent({
    activeTab,
    forkPreset,
    agentId,
    agentName,
    targetType,
    rawKey,
    baseUrl,
    resultTopic,
    requestTopic,
    kafkaInboundEnabled: kafka.inboundEnabled,
  });

  const combinedCode = tabContent.steps.map(step => step.code).join('\n\n');

  const handleCopyAll = () => {
    navigator.clipboard?.writeText(combinedCode);
    setCopiedAll(true);
    window.setTimeout(() => setCopiedAll(false), 1800);
  };

  return (
    <div className="space-y-3">
      <div
        className="flex items-center gap-1 p-1 rounded-lg"
        role="tablist"
        aria-label="API Usage Modes"
        style={{ background: 'var(--color-bg-tertiary)' }}
      >
        {tabs.map(item => {
          const Icon = item.icon;
          const active = activeTab === item.key;
          return (
            <button
              key={item.key}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => setTab(item.key)}
              className={`flex-1 min-w-0 inline-flex items-center justify-center gap-1.5 rounded-md font-medium cursor-pointer transition-all whitespace-nowrap ${wide ? 'px-2.5 py-1.5 text-xs' : 'px-1.5 py-1.5 text-[11.5px]'}`}
              style={{
                background: active ? 'var(--color-bg-secondary)' : 'transparent',
                color: active ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                boxShadow: active ? '0 1px 2px rgba(15, 23, 42, 0.08)' : 'none',
              }}
            >
              {wide && <Icon size={12} className="shrink-0" />}
              <span>{item.label}</span>
            </button>
          );
        })}
      </div>

      <div className={wide ? 'flex items-start justify-between gap-3' : 'space-y-2'}>
        <p className="text-xs leading-relaxed m-0" style={{ color: 'var(--color-text-secondary)' }}>
          {tabContent.summary}
        </p>
        {tabContent.steps.length > 1 && (
          <div className={wide ? 'shrink-0' : 'flex items-center justify-between gap-2'}>
            {!wide && activeTab === 'fork' ? (
              <div className="flex items-center gap-1 flex-wrap" role="group" aria-label="Fork API scenarios">
                {(
                  [
                    { key: 'async', label: 'Async' },
                    { key: 'switch', label: 'Switch' },
                    { key: 'stream', label: 'Stream' },
                  ] as const
                ).map(item => {
                  const selected = forkPreset === item.key;
                  return (
                    <button
                      key={item.key}
                      type="button"
                      aria-pressed={selected}
                      onClick={() => setForkPreset(item.key)}
                      className="px-2 py-0.5 rounded-full text-[11px] font-medium cursor-pointer border transition-colors whitespace-nowrap"
                      style={{
                        background: selected ? 'var(--color-primary-bg)' : 'transparent',
                        borderColor: selected ? 'var(--color-primary)' : 'var(--color-border)',
                        color: selected ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                      }}
                    >
                      {item.label}
                    </button>
                  );
                })}
              </div>
            ) : !wide ? <span /> : null}
            <button
              type="button"
              onClick={handleCopyAll}
              className="inline-flex items-center gap-1 px-2 py-1 rounded-md text-[11px] font-medium shrink-0 cursor-pointer transition-colors"
              style={{
                background: copiedAll ? 'var(--color-success-bg)' : 'var(--color-bg-tertiary)',
                color: copiedAll ? 'var(--color-success)' : 'var(--color-text-secondary)',
              }}
            >
              {copiedAll ? <Check size={11} /> : <Copy size={11} />}
              <span>{copiedAll ? 'Copied' : 'Copy all'}</span>
            </button>
          </div>
        )}
      </div>

      {wide && activeTab === 'fork' && (
        <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label="Fork API scenarios">
          {(
            [
              { key: 'async', label: 'Async Prompt' },
              { key: 'switch', label: 'Switch Agent' },
              { key: 'stream', label: 'Stream (SSE)' },
            ] as const
          ).map(item => {
            const selected = forkPreset === item.key;
            return (
              <button
                key={item.key}
                type="button"
                aria-pressed={selected}
                onClick={() => setForkPreset(item.key)}
                className="px-2.5 py-1 rounded-full text-[11px] font-medium cursor-pointer border transition-colors"
                style={{
                  background: selected ? 'var(--color-primary-bg)' : 'transparent',
                  borderColor: selected ? 'var(--color-primary)' : 'var(--color-border)',
                  color: selected ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                }}
              >
                {item.label}
              </button>
            );
          })}
        </div>
      )}

      <div className="space-y-2.5">
        {tabContent.steps.map(step => (
          <ApiCodeBlock
            key={step.id}
            step={step.step}
            method={step.method}
            title={wide ? step.title : (step.title || step.shortLabel)}
            endpoint={wide ? step.endpoint : (step.title || step.shortLabel ? undefined : step.endpoint)}
            code={step.code}
            displayCode={maskForDisplay(step.code)}
            maxHeight={wide ? undefined : '240px'}
          />
        ))}
      </div>

      {tabContent.tip && (
        <div
          className="flex items-start gap-2 rounded-lg px-3 py-2 text-[11.5px] leading-relaxed border"
          style={{
            background: 'var(--color-primary-bg)',
            borderColor: 'var(--color-border)',
            color: 'var(--color-text-secondary)',
          }}
        >
          <Info size={13} className="shrink-0 mt-0.5" style={{ color: 'var(--color-primary)' }} />
          <span>{tabContent.tip}</span>
        </div>
      )}

      {(tabContent.params.length > 0 || tabContent.responseJson) && (
        <div className="rounded-lg border overflow-hidden" style={{ borderColor: 'var(--color-border)' }}>
          <button
            type="button"
            onClick={() => setDocsOpen(prev => !prev)}
            className="w-full flex items-center justify-between px-3 py-2 text-xs font-medium cursor-pointer"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}
            aria-expanded={docsOpen}
          >
            <span>Parameters &amp; Response</span>
            {docsOpen ? <ChevronDown size={13} /> : <ChevronRight size={13} />}
          </button>

          {docsOpen && (
            <div className="p-3 space-y-3" style={{ background: 'var(--color-bg-secondary)' }}>
              {tabContent.params.length > 0 && (
                <div className="space-y-1.5">
                  {tabContent.params.map(param => (
                    <div
                      key={param.name}
                      className="flex flex-col gap-0.5 pb-1.5 border-b last:border-b-0 last:pb-0"
                      style={{ borderColor: 'var(--color-border)' }}
                    >
                      <div className="flex items-center gap-1.5 flex-wrap">
                        <code
                          className="text-[11px] font-mono font-semibold px-1.5 py-0.5 rounded"
                          style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
                        >
                          {param.name}
                        </code>
                        {param.location === 'header' && (
                          <span
                            className="text-[10px] font-medium px-1.5 py-0.5 rounded"
                            style={{ background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}
                          >
                            header
                          </span>
                        )}
                        <span className="text-[10.5px] font-mono" style={{ color: 'var(--color-text-muted)' }}>
                          {param.type}
                        </span>
                      </div>
                      <p className="text-[11.5px] leading-snug m-0" style={{ color: 'var(--color-text-secondary)' }}>
                        {param.description}
                      </p>
                    </div>
                  ))}
                </div>
              )}

              {tabContent.responseJson && (
                <div className="space-y-1.5">
                  <div className="text-[11px] font-medium" style={{ color: 'var(--color-text-secondary)' }}>
                    {tabContent.responseLabel || 'Response'}
                  </div>
                  <ApiCodeBlock
                    method="JSON"
                    title={tabContent.responseStatus || '200 OK'}
                    code={tabContent.responseJson}
                    compact
                  />
                </div>
              )}
            </div>
          )}
        </div>
      )}

      {storedKey && !revealKey && (
        <div className="text-[11px] flex items-center justify-between" style={{ color: 'var(--color-text-muted)' }}>
          <span>API key is masked in preview; Copy includes your real key.</span>
        </div>
      )}
    </div>
  );
}

interface TabContent {
  summary: string;
  steps: CodeStep[];
  tip?: string;
  params: ParamDoc[];
  responseLabel?: string;
  responseStatus?: string;
  responseJson?: string;
}

function buildTabContent(opts: {
  activeTab: ApiTabKey;
  forkPreset: ForkPreset;
  agentId: string;
  agentName?: string;
  targetType: 'AGENT' | 'LLM_CALL';
  rawKey: string;
  baseUrl: string;
  resultTopic: string;
  requestTopic: string;
  kafkaInboundEnabled: boolean;
}): TabContent {
  const { activeTab, forkPreset, agentId, agentName, targetType, rawKey, baseUrl, resultTopic, requestTopic, kafkaInboundEnabled } = opts;
  const trimmedName = agentName?.trim();
  const canonicalName = trimmedName || '<AGENT_NAME>';
  const lookupEndpoint = `/api/agents/name/${trimmedName ? encodeURIComponent(trimmedName) : '<AGENT_NAME>'}`;

  if (activeTab === 'call') {
    return {
      summary: 'Single synchronous request that waits for the model response and returns token usage.',
      steps: [
        {
          id: 'call-sync',
          method: 'POST',
          shortLabel: 'Sync agent call',
          endpoint: `/api/agents/${agentId}/call`,
          code: `curl -X POST '${baseUrl}/api/agents/${agentId}/call' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -d '{"input": "Hello, what can you do?"}'`,
        },
      ],
      tip: `This endpoint requires agent_id. To look up published metadata or resolve agent_id by canonical name across environments, call GET ${lookupEndpoint} first.`,
      params: [
        { name: 'input', type: 'string', description: 'Prompt text sent to this published LLM call.' },
      ],
      responseStatus: '200 OK',
      responseJson: `{
  "status": "COMPLETED",
  "output": "...",
  "token_usage": { "input": 27, "output": 42 },
  "run_id": "..."
}`,
    };
  }

  if (activeTab === 'trigger') {
    const isAgent = targetType === 'AGENT';
    return {
      summary: 'Submit a durable async run with idempotent request_id, then poll for the final output.',
      steps: [
        {
          id: 'trigger-submit',
          step: 1,
          method: 'POST',
          shortLabel: 'Submit async run',
          endpoint: '/api/async/v1/runs',
          code: `curl -X POST '${baseUrl}/api/async/v1/runs' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -d '{
    "request_id": "req-001",
    "target_type": "${targetType}",
    "target_id": "${agentId}",
    "input": "Hello, what can you do?",
    "notify_mode": "POLL_ONLY"
  }'`,
        },
        {
          id: 'trigger-poll',
          step: 2,
          method: 'GET',
          shortLabel: 'Poll run result',
          endpoint: '/api/async/v1/runs/<RUN_ID>',
          code: `curl '${baseUrl}/api/async/v1/runs/<RUN_ID>' \\
  -H 'Authorization: Bearer ${rawKey}'`,
        },
      ],
      tip: isAgent
        ? `Prefer addressing by canonical name across environments: replace target_id with "target_name": "${canonicalName}", or fetch published metadata/id via GET ${lookupEndpoint}.`
        : `target_name is only supported for AGENT targets. For LLM_CALL, pass target_id — resolve it from canonical name via GET ${lookupEndpoint} if needed.`,
      params: [
        { name: 'request_id', type: 'string', description: 'Client idempotency key; retrying with the same ID returns the existing run.' },
        isAgent
          ? { name: 'target_id / target_name', type: 'string', description: 'Specify either target_id or target_name (canonical published name, recommended across environments; AGENT only).' }
          : { name: 'target_id', type: 'string', description: 'Published LLM call ID (target_name is not supported for LLM_CALL; resolve id via GET /api/agents/name/:name).' },
        { name: 'notify_mode', type: 'POLL_ONLY | KAFKA', description: 'Use POLL_ONLY for HTTP polling or KAFKA for event-driven delivery.' },
      ],
    };
  }

  if (activeTab === 'session') {
    return {
      summary: 'Start a stateful multi-turn session with this agent and stream token chunks over SSE.',
      steps: [
        {
          id: 'session-create',
          step: 1,
          method: 'POST',
          shortLabel: 'Create session',
          endpoint: '/api/sessions',
          code: `SESSION_ID=$(curl -s -X POST '${baseUrl}/api/sessions' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -d '{"agent_id": "${agentId}"}' | jq -r '.sessionId')`,
        },
        {
          id: 'session-sse',
          step: 2,
          method: 'PUT',
          shortLabel: 'Subscribe SSE',
          endpoint: '/api/sessions/events?agent-session-id=$SESSION_ID',
          code: `curl -N -X PUT "${baseUrl}/api/sessions/events?agent-session-id=$SESSION_ID" \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -H 'Accept: text/event-stream'`,
        },
        {
          id: 'session-msg',
          step: 3,
          method: 'POST',
          shortLabel: 'Send message',
          endpoint: '/api/sessions/$SESSION_ID/messages',
          code: `curl -X POST "${baseUrl}/api/sessions/$SESSION_ID/messages" \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -d '{"message": "Hello!"}'`,
        },
      ],
      tip: `You can pass "agent_name": "${canonicalName}" instead of "agent_id" on POST /api/sessions, or look up metadata/id via GET ${lookupEndpoint}. For a single HTTP stream per turn, send POST /api/sessions/messages/stream?agent-session-id=$SESSION_ID directly.`,
      params: [
        { name: 'agent_id / agent_name', type: 'string', description: 'Published agent ID or canonical name (specify one, not both) bound to this session.' },
        { name: 'agent-session-id', type: 'query param', description: 'Session identifier passed on SSE subscribe/stream endpoints.' },
      ],
    };
  }

  if (activeTab === 'fork') {
    const forkParams: ParamDoc[] = [
      {
        name: 'Idempotency-Key',
        location: 'header',
        type: 'string (optional)',
        description: 'Prevents duplicate branches on retry; reusing with a different payload returns 409.',
      },
      {
        name: 'up_to_message_seq',
        type: 'number (optional)',
        description: 'Branch from a specific completed reply seq (read messages[].seq from GET /api/sessions/{id}/history; supports pre-compression turns). Omit for latest.',
      },
      {
        name: 'prompt',
        type: 'string (optional)',
        description: 'Triggers an immediate async turn on the new branch; API returns 201 right away with session_id.',
      },
      {
        name: 'detach_agent',
        type: 'boolean (optional)',
        description: 'Set true for pure-chat mode without source agent tools or sandbox (mutually exclusive with target_agent_id).',
      },
      {
        name: 'target_agent_id',
        type: 'string (optional)',
        description: 'Hand off the forked conversation history to another published agent.',
      },
      {
        name: 'title / source',
        type: 'string (optional)',
        description: 'Custom branch title (max 100 chars) and source tag (defaults to "api" for Bearer keys; pass "chat" to list in Web Chat).',
      },
    ];

    const forkResponseJson = `{
  "session_id": "forked-session-uuid",
  "title": "Executive summary",
  "forked_from_session_id": "<SESSION_ID>",
  "forked_from_message_seq": 4,
  "truncated_active_turn": false,
  "prompt_dispatched": true,
  "initial_command_id": "cmd-uuid"
}`;

    if (forkPreset === 'switch') {
      return {
        summary: 'Clone history from any existing session up to a chosen reply and hand it off to this agent.',
        steps: [
          {
            id: 'fork-switch',
            step: 1,
            method: 'POST',
            shortLabel: 'Fork & switch agent',
            endpoint: '/api/sessions/<SESSION_ID>/fork',
            code: `FORK_ID=$(curl -s -X POST '${baseUrl}/api/sessions/<SESSION_ID>/fork' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -H 'Idempotency-Key: fork-switch-001' \\
  -d '{
    "up_to_message_seq": 4,
    "target_agent_id": "${agentId}",
    "title": "Handoff branch",
    "prompt": "Continue analysis with this agent"
  }' | jq -r '.session_id')`,
          },
          {
            id: 'fork-switch-read',
            step: 2,
            method: 'GET',
            shortLabel: 'Poll status & history',
            endpoint: '/api/sessions/$FORK_ID/history',
            code: `# Poll status until "idle", then fetch history
curl "${baseUrl}/api/sessions/$FORK_ID/status" \\
  -H 'Authorization: Bearer ${rawKey}'

curl "${baseUrl}/api/sessions/$FORK_ID/history" \\
  -H 'Authorization: Bearer ${rawKey}'`,
          },
        ],
        tip: 'Get <SESSION_ID> from POST /api/sessions (.sessionId) or a Chat URL (?sessionId=...). Check messages[].seq via GET /api/sessions/<SESSION_ID>/history.',
        params: forkParams,
        responseLabel: 'Fork Response',
        responseStatus: '201 Created',
        responseJson: forkResponseJson,
      };
    }

    if (forkPreset === 'stream') {
      return {
        summary: 'Create an empty branch from an existing session, then subscribe to SSE and stream follow-up turns.',
        steps: [
          {
            id: 'fork-create',
            step: 1,
            method: 'POST',
            shortLabel: 'Create fork',
            endpoint: '/api/sessions/<SESSION_ID>/fork',
            code: `FORK_ID=$(curl -s -X POST '${baseUrl}/api/sessions/<SESSION_ID>/fork' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -H 'Idempotency-Key: fork-stream-001' \\
  -d '{"up_to_message_seq": 4}' | jq -r '.session_id')`,
          },
          {
            id: 'fork-sse',
            step: 2,
            method: 'PUT',
            shortLabel: 'Subscribe SSE',
            endpoint: '/api/sessions/events?agent-session-id=$FORK_ID',
            code: `curl -N -X PUT "${baseUrl}/api/sessions/events?agent-session-id=$FORK_ID" \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -H 'Accept: text/event-stream'`,
          },
          {
            id: 'fork-send',
            step: 3,
            method: 'POST',
            shortLabel: 'Send message',
            endpoint: '/api/sessions/$FORK_ID/messages',
            code: `curl -X POST "${baseUrl}/api/sessions/$FORK_ID/messages" \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -d '{"message": "Explore an alternative approach"}'`,
          },
        ],
        tip: 'Tip: You can also click Fork on any Chat message and open "API cURL" in the dialog to copy a snippet pre-filled with that exact sessionId and message seq.',
        params: forkParams,
        responseLabel: 'Fork Response',
        responseStatus: '201 Created',
        responseJson: forkResponseJson,
      };
    }

    return {
      summary: 'Fork an existing session and dispatch an async prompt (e.g. silent summary); returns new session_id immediately.',
      steps: [
        {
          id: 'fork-async',
          step: 1,
          method: 'POST',
          shortLabel: 'Fork & run prompt',
          endpoint: '/api/sessions/<SESSION_ID>/fork',
          code: `FORK_ID=$(curl -s -X POST '${baseUrl}/api/sessions/<SESSION_ID>/fork' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -H 'Idempotency-Key: fork-summary-001' \\
  -d '{
    "up_to_message_seq": 4,
    "detach_agent": true,
    "prompt": "Summarize the conversation in 3 bullet points"
  }' | jq -r '.session_id')`,
        },
        {
          id: 'fork-poll',
          step: 2,
          method: 'GET',
          shortLabel: 'Poll status & history',
          endpoint: '/api/sessions/$FORK_ID/status & /history',
          code: `# 1. Wait until status == "idle"
curl "${baseUrl}/api/sessions/$FORK_ID/status" \\
  -H 'Authorization: Bearer ${rawKey}'

# 2. Read the generated reply
curl "${baseUrl}/api/sessions/$FORK_ID/history" \\
  -H 'Authorization: Bearer ${rawKey}'`,
        },
      ],
      tip: 'Source session stays completely untouched. Omit up_to_message_seq to fork from the latest completed reply, or open Fork in Chat -> "API cURL" for live IDs.',
      params: forkParams,
      responseLabel: 'Fork Response',
      responseStatus: '201 Created',
      responseJson: forkResponseJson,
    };
  }

  const kafkaSteps: CodeStep[] = [
    {
      id: 'kafka-http',
      step: 1,
      method: 'POST',
      title: 'Mode A · HTTP',
      endpoint: '/api/async/v1/runs',
      code: `curl -X POST '${baseUrl}/api/async/v1/runs' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${rawKey}' \\
  -d '{
    "request_id": "order-10001-attempt-1",
    "correlation_id": "order-10001",
    "target_type": "${targetType}",
    "target_id": "${agentId}",
    "input": "Hello, what can you do?",
    "notify_mode": "KAFKA"
  }'`,
    },
  ];

  if (kafkaInboundEnabled) {
    kafkaSteps.push({
      id: 'kafka-inbound',
      step: 2,
      method: 'KAFKA',
      title: 'Mode B · Direct topic',
      endpoint: requestTopic,
      code: `{
  "schema_version": 1,
  "command": "SUBMIT",
  "business_user_id": "<YOUR_BUSINESS_USER_ID>",
  "request_id": "order-10001-attempt-1",
  "correlation_id": "order-10001",
  "target_type": "${targetType}",
  "target_id": "${agentId}",
  "input": "Hello, what can you do?"
}`,
    });
  }

  kafkaSteps.push({
    id: 'kafka-consume',
    step: kafkaInboundEnabled ? 3 : 2,
    method: 'KAFKA',
    title: 'Consume results',
    endpoint: resultTopic,
    code: `# Filter by Kafka Headers (no JSON parse needed):
#   x-coreai-business-id == "<YOUR_BUSINESS_USER_ID>"
#   x-coreai-target-id   == "${agentId}"
# Deduplicate at-least-once deliveries using payload.event_id`,
  });

  return {
    summary: `Trigger asynchronously and consume completion events from Kafka topic ${resultTopic}.`,
    steps: kafkaSteps,
    tip: targetType === 'AGENT'
      ? `You can replace target_id with "target_name": "${canonicalName}" in both HTTP and Kafka submissions, or look up metadata/id via GET ${lookupEndpoint}.`
      : `LLM_CALL requires target_id (target_name is AGENT-only). Resolve target_id by canonical name via GET ${lookupEndpoint} if needed.`,
    params: [
      { name: 'correlation_id', type: 'string', description: 'Your business entity ID echoed back in result events for correlation.' },
      { name: 'x-coreai-target-id', location: 'header', type: 'kafka header', description: `Filter topic messages for this target (${agentId}) before JSON deserialization.` },
    ],
  };
}
