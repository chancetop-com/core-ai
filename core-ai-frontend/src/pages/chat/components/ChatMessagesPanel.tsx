import { memo, useMemo, useState } from 'react';
import type { ComponentProps, CSSProperties, HTMLAttributes, ReactNode, RefObject } from 'react';
import { Link } from 'react-router-dom';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import rehypeRaw from 'rehype-raw';
import rehypeSanitize from 'rehype-sanitize';
import type { PluggableList } from 'unified';
import { AlertCircle, BarChart3, BookOpen, Bot, CheckCircle2, ChevronDown, ChevronRight, ExternalLink, GitBranch, Loader2, MessageSquareHeart, Paperclip, Shield, ShieldOff, Sparkles, User } from 'lucide-react';
import { useChristmasTheme } from '../../../hooks/useChristmasTheme';
import { SantaHatBadge } from '../../../components/christmas/ChristmasDecorations';
import type { SessionArtifact } from '../../../api/session';
import type { CardSegment, ChatMessage, ChatStatus, CompressionSegment, MessageSegment, PlanTodo, QuickRepliesSegment, ReportLinkSegment, SandboxSegment, SandboxTerminalSpec, SkillAttachNoticeSegment, TasksSegment, ToolsSegment } from '../types';
import { formatMessageTime, formatMessageTimeFull, getMessageText } from '../utils';
import { chatSanitizeSchema } from '../markdownSanitizeSchema';
import { extractKnowledgeProposalRefs, linkifyKnowledgeCitations, parseKnowledgeCitationHref, type KnowledgeCitationRef } from './knowledgeCitations';
import KnowledgeProposalCard from './KnowledgeProposalCard';
import type { ArtifactSpec } from './artifactTypes';
import ArtifactCard from './ArtifactCard';
import AuthedImage from './AuthedImage';
import ChatImagePreview from './ChatImagePreview';
import CopyButton from './CopyButton';
import { QuickReplyButtons, RichCardView } from './CustomEventBlocks';
import PlanUpdateBlock from './PlanUpdateBlock';
import SandboxBlock from './SandboxBlock';
import SkillAttachNoticeCard from './SkillAttachNoticeCard';
import ThinkingBlock from './ThinkingBlock';
import ToolsBlock from './ToolsBlock';
import './chatMarkdown.css';

export const INITIAL_VISIBLE_MESSAGES = 40;
export const MESSAGE_RENDER_BATCH = 40;

type MarkdownComponents = ComponentProps<typeof ReactMarkdown>['components'];

function resolveApprovalTarget(approvalPageUrl?: string, approvalId?: string): { inAppPath?: string; externalUrl?: string } {
  if (approvalPageUrl) {
    const trimmed = approvalPageUrl.trim();
    if (trimmed.startsWith('/approvals/')) {
      return { inAppPath: trimmed };
    }
    try {
      const parsed = new URL(trimmed);
      if (parsed.protocol === 'https:' || parsed.protocol === 'http:') {
        if (typeof window !== 'undefined' && parsed.origin === window.location.origin && parsed.pathname.startsWith('/approvals/')) {
          return { inAppPath: `${parsed.pathname}${parsed.search}` };
        }
        return { externalUrl: trimmed };
      }
    } catch {
      // ignore malformed URL
    }
  }
  if (approvalId) {
    return { inAppPath: `/approvals/${encodeURIComponent(approvalId)}` };
  }
  return {};
}

interface VisibleMessage {
  msg: ChatMessage;
  index: number;
}

/**
 * A background task that finished on its own. Rendered above the reply it triggered, because without
 * it the continuation turn looks like the agent started talking for no reason.
 */
function BackgroundTasksBlock({ seg }: { seg: TasksSegment }) {
  return (
    <div className="flex flex-col gap-1">
      {seg.tasks.map(task => {
        const failed = task.status !== 'completed';
        const color = failed ? 'var(--color-danger)' : 'var(--color-text-secondary)';
        return (
          <div key={task.taskId} className="inline-flex items-center gap-1.5 text-xs" style={{ color }}>
            {failed ? <AlertCircle size={13} /> : <CheckCircle2 size={13} />}
            <span>
              Background task {task.toolName ? <code className="font-mono">{task.toolName}</code> : task.taskId} {task.status}
            </span>
          </div>
        );
      })}
    </div>
  );
}

function hasTextSegments(segments?: MessageSegment[]): boolean {
  return segments?.some(s => s.type === 'text' && s.content.trim()) ?? false;
}

function hasAnySegments(segments?: MessageSegment[]): boolean {
  return segments != null && segments.length > 0;
}

function getMessageArtifacts(msg: ChatMessage, all: { file_id: string; file_name: string; content_type?: string; size?: number; title?: string }[]): typeof all {
  const toolsSeg = msg.segments?.find(s => s.type === 'tools') as ToolsSegment | undefined;
  if (!toolsSeg) return [];
  const fileIds = new Set<string>();
  for (const t of toolsSeg.tools) {
    if (t.tool === 'submit_artifacts' && t.type === 'result' && t.result) {
      try {
        const parsed = JSON.parse(t.result);
        const submitted = Array.isArray(parsed?.submitted) ? parsed.submitted : [];
        for (const s of submitted) {
          if (s?.file_id) fileIds.add(s.file_id);
        }
      } catch {
        // ignore non-JSON tool result
      }
    }
  }
  if (fileIds.size === 0) return [];
  return all.filter(a => fileIds.has(a.file_id));
}

interface HastNodeLike {
  type?: string;
  tagName?: string;
  value?: string;
  properties?: Record<string, unknown>;
  children?: HastNodeLike[];
}

function linkedImageSrc(node?: HastNodeLike): string | null | false {
  if (!node?.children?.length) return false;
  const significant = node.children.filter(c => !(c.type === 'text' && !c.value?.trim()));
  if (significant.length !== 1) return false;
  const child = significant[0];
  if (child.type !== 'element' || child.tagName !== 'img') return false;
  return typeof child.properties?.src === 'string' ? child.properties.src : null;
}

const AGENT_REHYPE_PLUGINS: PluggableList = [rehypeRaw, [rehypeSanitize, chatSanitizeSchema]];
const REMARK_PLUGINS: PluggableList = [remarkGfm];
const USER_MARKDOWN_COMPONENTS: MarkdownComponents = {
  a({ href, children, node, ...props }: { href?: string; children?: ReactNode; node?: HastNodeLike } & HTMLAttributes<HTMLAnchorElement>) {
    const imgSrc = linkedImageSrc(node);
    if (imgSrc !== false) {
      const showExternalLink = !!href && href !== imgSrc;
      return (
        <span className="inline-flex flex-col items-start gap-1 max-w-full align-top">
          {children}
          {showExternalLink && (
            <a href={href} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 text-xs" {...props}>
              <ExternalLink size={11} /> Open link
            </a>
          )}
        </span>
      );
    }
    return <a href={href} {...props}>{children}</a>;
  },
  img({ src, alt }: { src?: string; alt?: string }) {
    if (src) {
      return <ChatImagePreview src={src} alt={alt} />;
    }
    return <img src={src} alt={alt} />;
  },
};
const OFFSCREEN_MESSAGE_STYLE: CSSProperties = {
  contentVisibility: 'auto',
  containIntrinsicSize: '1px 160px',
};

function shouldRenderMessage(msg: ChatMessage, idx: number, messagesLength: number, status: ChatStatus): boolean {
  return msg.role === 'user'
    || hasAnySegments(msg.segments)
    || !!msg.approval
    || (status === 'running' && msg.role === 'agent' && idx === messagesLength - 1);
}

function messageKey(msg: ChatMessage, idx: number): string {
  return `${msg.role}-${msg.timestamp || 'pending'}-${idx}`;
}

const GENERATED_VIDEO_LINK = /\[([^\]]*(?:video|视频)[^\]]*)\]\((https?:\/\/[^\s)]+\/api\/public\/artifacts\/[^/]+\/content(?:\?[^\s)]*)?)\)/i;

function extractGeneratedVideo(content: string): { content: string; label: string; url: string } | null {
  const match = GENERATED_VIDEO_LINK.exec(content);
  if (!match) return null;
  return { content: content.replace(match[0], '').replace(/\n{3,}/g, '\n\n').trim(), label: match[1], url: match[2] };
}

function GeneratedVideo({ href, label }: { href: string; label: string }) {
  const [error, setError] = useState(false);
  return (
    <div className="my-3">
      <video controls preload="metadata" onError={() => setError(true)} className="block w-full max-w-2xl rounded-lg border"
        style={{ borderColor: 'var(--color-border)', maxHeight: '480px' }}>
        <source src={href} type="video/mp4" />
        Your browser does not support video playback.
      </video>
      {error && <span className="mt-1 block text-xs" style={{ color: 'var(--color-error)' }}>Unable to load the video. Use the link below to open it directly.</span>}
      <a href={href} target="_blank" rel="noopener noreferrer" className="mt-1 inline-block text-xs underline">{label}</a>
    </div>
  );
}

interface ChatMessageRowProps {
  msg: ChatMessage;
  msgIndex: number;
  messagesLength: number;
  isStreamingLast: boolean;
  isThinking: boolean;
  planTodos: PlanTodo[] | null;
  sessionArtifacts: SessionArtifact[];
  agentMarkdownComponents: MarkdownComponents;
  onOpenArtifact: (spec: ArtifactSpec) => void;
  terminalEnabled: boolean;
  onOpenSandboxTerminal: (spec: Omit<SandboxTerminalSpec, 'sessionId'>) => void;
  onApproval: (decision: 'APPROVE' | 'DENY') => void;
  showFeedback: boolean;
  onFeedbackClick?: () => void;
  onQuickReply: (value: string) => void;
  interactiveDisabled: boolean;
  readOnly?: boolean;
  onViewTrace?: (traceId: string) => void;
  onForkFromMessage?: (upToMessageSeq: number) => void;
}

export const ChatMessageRow = memo(function ChatMessageRow({
  msg,
  msgIndex,
  messagesLength,
  isStreamingLast,
  isThinking,
  planTodos,
  sessionArtifacts,
  agentMarkdownComponents,
  onOpenArtifact,
  terminalEnabled,
  onOpenSandboxTerminal,
  onApproval,
  showFeedback,
  onFeedbackClick,
  onQuickReply,
  interactiveDisabled,
  readOnly = false,
  onViewTrace,
  onForkFromMessage,
}: ChatMessageRowProps) {
  const sandboxSeg = msg.segments?.find(s => s.type === 'sandbox') as SandboxSegment | undefined;
  const compressionSeg = msg.segments?.find(s => s.type === 'compression') as CompressionSegment | undefined;
  const tasksSeg = msg.segments?.find(s => s.type === 'tasks') as TasksSegment | undefined;
  const thinkingSeg = msg.segments?.find(s => s.type === 'thinking');
  const toolsSeg = msg.segments?.find(s => s.type === 'tools') as ToolsSegment | undefined;
  const cardSegs = msg.segments?.filter((s): s is CardSegment => s.type === 'card') ?? [];
  const attachNoticeSegs = msg.segments?.filter((s): s is SkillAttachNoticeSegment => s.type === 'skill_attach_notice') ?? [];
  const reportSegs = msg.segments?.filter((s): s is ReportLinkSegment => s.type === 'report') ?? [];
  const quickReplySegs = msg.segments?.filter((s): s is QuickRepliesSegment => s.type === 'quick_replies') ?? [];
  const textSeg = msg.segments?.find(s => s.type === 'text');
  const generatedVideo = !readOnly && textSeg && msg.role === 'agent' ? extractGeneratedVideo(textSeg.content) : null;
  const attachments = msg.attachments ?? [];
  const hasAttachments = attachments.length > 0;
  const hasRenderableText = textSeg != null && (textSeg.content.trim().length > 0 || generatedVideo != null);
  const msgArtifacts = !readOnly && msg.role === 'agent' ? getMessageArtifacts(msg, sessionArtifacts) : [];
  const knowledgeProposals = !readOnly && msg.role === 'agent'
    ? extractKnowledgeProposalRefs(toolsSeg?.tools, textSeg?.content)
    : [];

  // content-visibility: auto skips paint for off-screen elements, but the browser
  // heuristic can incorrectly flag a streaming message as off-screen when its
  // content grows rapidly (e.g. TEXT_CHUNK arrives while scrollIntoView is in
  // flight).  That causes the symptom "SSE has events but UI never paints them".
  // Keep the optimization only for completed (non-streaming) messages.
  const messageStyle = isStreamingLast || generatedVideo ? undefined : OFFSCREEN_MESSAGE_STYLE;

  return (
    <div className={`group flex gap-3 ${msg.role === 'user' ? 'justify-end' : ''}`} style={messageStyle}>
      {msg.role === 'agent' && (
        <div className="relative w-8 h-8 rounded-lg flex items-center justify-center shrink-0"
          style={{ background: 'var(--color-primary)', color: 'white' }}>
          <Bot size={18} />
          <SantaHatBadge size="sm" />
        </div>
      )}
      <div className={`max-w-[80%] ${msg.role === 'user' ? 'order-first' : ''}`}>
        {tasksSeg && tasksSeg.tasks.length > 0 && (
          <div className="mb-3">
            <BackgroundTasksBlock seg={tasksSeg} />
          </div>
        )}
        {!readOnly && sandboxSeg && (
          <div className="mb-3">
            <SandboxBlock seg={sandboxSeg} terminalEnabled={terminalEnabled} onOpenTerminal={onOpenSandboxTerminal} />
          </div>
        )}
        {thinkingSeg && (
          <div className="mb-3">
            <ThinkingBlock thinking={thinkingSeg.content} isStreaming={isStreamingLast && isThinking} />
          </div>
        )}
        {((toolsSeg && toolsSeg.tools.length > 0) || compressionSeg) && (
          <div className="mb-3">
            <ToolsBlock tools={toolsSeg?.tools ?? []} compression={compressionSeg} />
          </div>
        )}
        {!readOnly && reportSegs.length > 0 && (
          <div className="mb-3 flex flex-col gap-2">
            {reportSegs.map(seg => (
              <Link key={seg.reportId} to={`/datasets/reports/${seg.reportId}`}
                className="rounded-xl border px-4 py-3 flex items-center gap-3 no-underline hover:bg-[var(--color-bg-secondary)]"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                <BarChart3 size={16} style={{ color: '#6366f1' }} />
                <div className="min-w-0 flex-1">
                  <div className="text-sm font-medium truncate">{seg.title}</div>
                  <div className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                    {seg.updated ? 'Updated' : 'Created'} · revision {seg.revision ?? 1} · open in Reports
                  </div>
                </div>
              </Link>
            ))}
          </div>
        )}
        {!readOnly && cardSegs.length > 0 && (
          <div className="mb-3 flex flex-col gap-2">
            {cardSegs.map((seg, idx) => (
              <RichCardView key={idx} card={seg.card} disabled={interactiveDisabled} onAction={onQuickReply} />
            ))}
          </div>
        )}
        {!readOnly && attachNoticeSegs.length > 0 && (
          <div className="mb-3 flex flex-col gap-2">
            {attachNoticeSegs.map((seg, idx) => (
              <SkillAttachNoticeCard key={`${seg.qualifiedName}-${idx}`} segment={seg} />
            ))}
          </div>
        )}
        {!readOnly && knowledgeProposals.length > 0 && (
          <div className="mb-3 flex flex-col gap-2">
            {knowledgeProposals.map(ref => (
              <KnowledgeProposalCard key={`${ref.kbId}:${ref.proposalId}`} kbId={ref.kbId} proposalId={ref.proposalId} />
            ))}
          </div>
        )}
        {(hasAttachments || hasRenderableText) && (
          <div className="mb-3">
            {hasAttachments && (
              <div className={`flex gap-2 flex-wrap ${hasRenderableText ? 'mb-2' : ''}`}
                style={{ justifyContent: msg.role === 'user' ? 'flex-end' : 'flex-start' }}>
                {attachments.map((att, idx) => (
                  att.type === 'IMAGE' ? (
                    <div key={idx} className="block rounded-lg overflow-hidden border"
                      style={{ borderColor: 'var(--color-border)', maxWidth: '160px' }}>
                      <AuthedImage src={att.url} alt={att.file_name || `attachment-${idx}`} readOnly={readOnly} variant="thumbnail" />
                    </div>
                  ) : readOnly ? (
                    <span key={idx} className="inline-flex items-center gap-1.5 text-xs">
                      <Paperclip size={12} /> {att.file_name || att.type}
                    </span>
                  ) : (
                    <a key={idx} href={att.url} target="_blank" rel="noopener noreferrer"
                      className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg text-xs font-medium"
                      style={{
                        background: 'var(--color-bg-tertiary)',
                        border: '1px solid var(--color-border)',
                        color: 'var(--color-text-secondary)',
                      }}>
                      <Paperclip size={12} />
                      <span className="max-w-[120px] truncate">{att.file_name || att.type}</span>
                    </a>
                  )
                ))}
              </div>
            )}
            {hasRenderableText && textSeg && (
              <div
                className={`rounded-xl overflow-x-auto ${msg.role === 'user' ? 'px-4 py-3' : 'px-5 py-3.5'}`}
                style={{
                  background: msg.role === 'user' ? 'var(--color-primary)' : 'var(--color-bg-secondary)',
                  color: msg.role === 'user' ? 'white' : 'var(--color-text)',
                  border: msg.role === 'agent' ? '1px solid var(--color-border)' : 'none',
                }}>
                <div
                  className={msg.role === 'user' ? 'chat-markdown chat-markdown--inverse' : 'chat-markdown'}
                  data-chat-markdown-variant={msg.role === 'user' ? 'inverse' : 'default'}>
                  <ReactMarkdown
                    remarkPlugins={REMARK_PLUGINS}
                    rehypePlugins={!readOnly && msg.role === 'agent' && !isStreamingLast ? AGENT_REHYPE_PLUGINS : undefined}
                    components={msg.role === 'agent' || readOnly ? agentMarkdownComponents : USER_MARKDOWN_COMPONENTS}>
                    {msg.role === 'agent'
                      ? linkifyKnowledgeCitations(generatedVideo ? generatedVideo.content : textSeg.content)
                      : (generatedVideo ? generatedVideo.content : textSeg.content)}
                  </ReactMarkdown>
                  {generatedVideo && <GeneratedVideo href={generatedVideo.url} label={generatedVideo.label} />}
                </div>
                {isStreamingLast && textSeg.content && (
                  <span className="inline-block w-2 h-4 ml-0.5 animate-pulse rounded-sm align-middle" style={{ background: 'var(--color-primary)' }} />
                )}
              </div>
            )}
          </div>
        )}
        {isStreamingLast && msg.role === 'agent' && !hasAnySegments(msg.segments) && (
          <div className="flex items-center gap-2 py-2 px-1">
            <Loader2 size={16} className="animate-spin" style={{ color: 'var(--color-primary)' }} />
            <span className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>Thinking...</span>
          </div>
        )}
        {planTodos && planTodos.length > 0 && msg.role === 'agent' && msgIndex === messagesLength - 1 && <PlanUpdateBlock todos={planTodos} />}
        {msgArtifacts.length > 0 && (
          <div className="mt-2 flex flex-col items-start gap-1">
            {msgArtifacts.map(a => (
              <ArtifactCard key={a.file_id}
                artifact={{
                  kind: 'file',
                  title: a.title || a.file_name,
                  fileId: a.file_id,
                  fileName: a.file_name,
                  contentType: a.content_type,
                  size: a.size,
                }}
                onOpen={onOpenArtifact}
              />
            ))}
          </div>
        )}
        {!readOnly && quickReplySegs.length > 0 && (
          <div className="mt-2 flex flex-col gap-2">
            {quickReplySegs.map((seg, idx) => (
              <QuickReplyButtons key={idx} question={seg.question} options={seg.options} disabled={interactiveDisabled} onSelect={onQuickReply} />
            ))}
          </div>
        )}
        {(msg.timestamp || hasTextSegments(msg.segments) || showFeedback || msg.traceId || (!readOnly && msg.role === 'agent' && !isStreamingLast && msg.seq != null && onForkFromMessage)) && (
          <div className={`flex items-center gap-2 mt-1 ${msg.role === 'user' ? 'justify-end' : ''}`}>
            {hasTextSegments(msg.segments) && (
              <CopyButton text={getMessageText(msg)} />
            )}
            {!readOnly && msg.role === 'agent' && !isStreamingLast && msg.seq != null && onForkFromMessage && (
              <button
                type="button"
                onClick={() => onForkFromMessage(msg.seq!)}
                className="inline-flex items-center gap-1 text-[11px] leading-none cursor-pointer hover:underline"
                style={{ background: 'none', border: 'none', color: 'var(--color-text-muted)' }}
                title="Fork conversation from this response"
              >
                <GitBranch size={12} />
                Fork
              </button>
            )}
            {!readOnly && showFeedback && (
              <button
                type="button"
                onClick={onFeedbackClick}
                className="inline-flex items-center gap-1 text-[11px] leading-none cursor-pointer hover:underline"
                style={{ background: 'none', border: 'none', color: 'var(--color-text-muted)' }}
              >
                <MessageSquareHeart size={12} />
                Feedback
              </button>
            )}
            {msg.traceId && onViewTrace && (
              <button type="button" onClick={() => onViewTrace(msg.traceId!)}
                className="text-[11px] cursor-pointer hover:underline" style={{ color: 'var(--color-primary)' }}>
                View trace
              </button>
            )}
            {msg.timestamp && (
              <span className="text-[11px] leading-none select-none"
                title={formatMessageTimeFull(msg.timestamp)}
                style={{ color: 'var(--color-text-muted)' }}>
                {formatMessageTime(msg.timestamp)}
              </span>
            )}
          </div>
        )}
        {!readOnly && msg.approval && (() => {
          const target = resolveApprovalTarget(msg.approval.approvalPageUrl, msg.approval.approvalId);
          return (
            <div
              data-testid="chat-approval-card"
              className="mt-2 rounded-xl border px-4 py-3"
              style={{ borderColor: 'var(--color-warning)', background: 'var(--color-bg-secondary)' }}>
              <div className="flex items-center justify-between gap-2 mb-2">
                <div className="text-sm font-medium" style={{ color: 'var(--color-warning)' }}>
                  Tool requires approval
                </div>
                {msg.approval.waitExpiresAt && (
                  <span className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>
                    Expires: {new Date(msg.approval.waitExpiresAt).toLocaleString()}
                  </span>
                )}
              </div>
              <div className="text-xs font-mono mb-3" style={{ color: 'var(--color-text-secondary)' }}>
                <span className="font-bold">{msg.approval.tool}</span>
                {msg.approval.arguments && (
                  <pre className="mt-1 whitespace-pre-wrap opacity-70">
                    {msg.approval.arguments.length > 200 ? msg.approval.arguments.slice(0, 200) + '...' : msg.approval.arguments}
                  </pre>
                )}
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {target.inAppPath && (
                  <Link
                    to={target.inAppPath}
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                    style={{ background: 'var(--color-primary)', color: 'white' }}>
                    <ExternalLink size={13} /> Open Approval Page
                  </Link>
                )}
                {!target.inAppPath && target.externalUrl && (
                  <a
                    href={target.externalUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                    style={{ background: 'var(--color-primary)', color: 'white' }}>
                    <ExternalLink size={13} /> Open Approval Page
                  </a>
                )}
                <button onClick={() => onApproval('APPROVE')}
                  className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer"
                  style={{ background: 'var(--color-success)', color: 'white' }}>
                  <Shield size={14} /> Approve
                </button>
                <button onClick={() => onApproval('DENY')}
                  className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer"
                  style={{ background: 'var(--color-error)', color: 'white' }}>
                  <ShieldOff size={14} /> Deny
                </button>
              </div>
            </div>
          );
        })()}
      </div>
      {msg.role === 'user' && (
        <div className="w-8 h-8 rounded-lg flex items-center justify-center shrink-0"
          style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
          <User size={18} />
        </div>
      )}
    </div>
  );
});

interface ChatMessagesPanelProps {
  messages: ChatMessage[];
  status: ChatStatus;
  isThinking: boolean;
  planTodos: PlanTodo[] | null;
  sessionArtifacts: SessionArtifact[];
  selectedAgentName?: string;
  agentVariableEntries: [string, unknown][];
  variableValues: Record<string, string>;
  variablesExpanded: boolean;
  variablesPanelRef: RefObject<HTMLDivElement | null>;
  messagesContainerRef: RefObject<HTMLDivElement | null>;
  bottomRef: RefObject<HTMLDivElement | null>;
  showJumpToBottom: boolean;
  visibleMessageLimit: number;
  onMessagesScroll: () => void;
  onToggleVariables: () => void;
  onVariableChange: (key: string, value: string) => void;
  onShowEarlierMessages: () => void;
  onScrollToBottom: (behavior?: ScrollBehavior) => void;
  onOpenArtifact: (spec: ArtifactSpec) => void;
  onOpenKnowledgeCitation?: (ref: KnowledgeCitationRef) => void;
  terminalEnabled: boolean;
  onOpenSandboxTerminal: (spec: Omit<SandboxTerminalSpec, 'sessionId'>) => void;
  onApproval: (decision: 'APPROVE' | 'DENY') => void;
  showFeedback?: boolean;
  onFeedbackClick?: () => void;
  onQuickReply: (value: string) => void;
  onForkFromMessage?: (upToMessageSeq: number) => void;
}

const ChatMessagesPanel = memo(function ChatMessagesPanel({
  messages,
  status,
  isThinking,
  planTodos,
  sessionArtifacts,
  selectedAgentName,
  agentVariableEntries,
  variableValues,
  variablesExpanded,
  variablesPanelRef,
  messagesContainerRef,
  bottomRef,
  showJumpToBottom,
  visibleMessageLimit,
  onMessagesScroll,
  onToggleVariables,
  onVariableChange,
  onShowEarlierMessages,
  onScrollToBottom,
  onOpenArtifact,
  onOpenKnowledgeCitation,
  terminalEnabled,
  onOpenSandboxTerminal,
  onApproval,
  showFeedback,
  onFeedbackClick,
  onQuickReply,
  onForkFromMessage,
}: ChatMessagesPanelProps) {
  const { enabled: christmas } = useChristmasTheme();
  const renderableMessages = useMemo<VisibleMessage[]>(() => (
    messages
      .map((msg, index) => ({ msg, index }))
      .filter(({ msg, index }) => shouldRenderMessage(msg, index, messages.length, status))
  ), [messages, status]);
  const interactiveDisabled = status === 'running';
  const lastAgentMsgIndex = useMemo(() => {
    for (let i = messages.length - 1; i >= 0; i--) {
      if (messages[i].role === 'agent') return i;
    }
    return -1;
  }, [messages]);
  const hiddenMessageCount = Math.max(0, renderableMessages.length - visibleMessageLimit);
  const visibleMessages = hiddenMessageCount > 0
    ? renderableMessages.slice(hiddenMessageCount)
    : renderableMessages;
  const agentMarkdownComponents = useMemo(() => ({
    code({ inline, className, children, ...props }: { inline?: boolean; className?: string; children?: ReactNode } & HTMLAttributes<HTMLElement>) {
      const match = /language-(\w+)/.exec(className || '');
      if (!inline && match) {
        const lang = match[1].toLowerCase();
        const codeText = String(children ?? '').replace(/\n$/, '');
        if (lang === 'html' || lang === 'svg') {
          return (
            <ArtifactCard
              artifact={{ kind: lang, language: lang, title: lang === 'html' ? 'HTML page' : 'SVG image', content: codeText }}
              onOpen={onOpenArtifact}
            />
          );
        }
        return (
          <ArtifactCard
            artifact={{ kind: 'code', language: lang, title: `${lang} snippet`, content: codeText }}
            onOpen={onOpenArtifact}
          />
        );
      }
      return <code className={className} {...props}>{children}</code>;
    },
    a({ href, children, node, ...props }: { href?: string; children?: ReactNode; node?: HastNodeLike } & HTMLAttributes<HTMLAnchorElement>) {
      const linkHref = href || '';
      const citation = onOpenKnowledgeCitation ? parseKnowledgeCitationHref(linkHref) : null;
      if (citation && onOpenKnowledgeCitation) {
        return (
          <button
            type="button"
            onClick={() => onOpenKnowledgeCitation(citation)}
            className="inline-flex items-center gap-1 px-1.5 py-0.5 mx-0.5 rounded-md border text-xs font-mono align-baseline cursor-pointer hover:opacity-90"
            style={{
              borderColor: 'var(--color-primary)',
              background: 'var(--color-primary-bg)',
              color: 'var(--color-primary)',
            }}
            title={citation.raw}
          >
            <BookOpen size={11} />
            {children}
          </button>
        );
      }
      const imgSrc = linkedImageSrc(node);
      if (imgSrc !== false) {
        const showExternalLink = !!linkHref && linkHref !== imgSrc;
        return (
          <span className="inline-flex flex-col items-start gap-1 max-w-full align-top">
            {children}
            {showExternalLink && (
              <a href={linkHref} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 text-xs" {...props}>
                <ExternalLink size={11} /> Open link
              </a>
            )}
          </span>
        );
      }
      return (
        <a href={linkHref} target="_blank" rel="noopener noreferrer" {...props}>
          {children}
        </a>
      );
    },
    img({ src, alt }: { src?: string; alt?: string }) {
      const isAbsolute = !!src && (/^(https?:|data:|blob:|\/api\/)/.test(src) || src.startsWith('/'));
      if (isAbsolute) {
        return <AuthedImage src={src} alt={alt} />;
      }
      return (
        <span className="my-2 inline-flex items-center gap-2 px-3 py-2 rounded-lg border text-xs"
          style={{ borderColor: 'var(--color-warning)', background: 'var(--color-warning)' + '12', color: 'var(--color-text-secondary)' }}
          title={src}>
          <span style={{ color: 'var(--color-warning)' }}>!</span>
          <span>Image <code style={{ color: 'var(--color-text)' }}>{src || alt || '?'}</code> not available - agent must call <code>submit_artifacts</code> first.</span>
        </span>
      );
    },
  }), [onOpenArtifact, onOpenKnowledgeCitation]);

  return (
    <div ref={messagesContainerRef} onScroll={onMessagesScroll} className="flex-1 overflow-auto p-6 relative">
      {agentVariableEntries.length > 0 && (
        <div className="absolute top-5 right-6 z-20">
          <div className="relative" ref={variablesPanelRef}>
            <button
              onClick={onToggleVariables}
              disabled={status === 'running'}
              className="inline-flex items-center gap-1.5 px-3 py-2 rounded-lg border text-xs cursor-pointer disabled:opacity-40"
              style={{
                borderColor: 'var(--color-border)',
                background: variablesExpanded ? 'var(--color-bg-tertiary)' : 'var(--color-bg-secondary)',
                color: 'var(--color-text-secondary)',
              }}
              title="Configure variables"
            >
              Variables ({agentVariableEntries.length})
              {variablesExpanded ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
            </button>
            {variablesExpanded && (
              <div className="absolute right-0 top-11 z-20 w-[420px] rounded-xl border p-3 shadow-lg"
                style={{
                  borderColor: 'var(--color-border)',
                  background: 'var(--color-bg)',
                }}>
                <div className="text-xs mb-2 font-medium" style={{ color: 'var(--color-text-secondary)' }}>
                  Variables
                </div>
                <div className="grid grid-cols-1 gap-2">
                  {agentVariableEntries.map(([key]) => (
                    <div key={key} className="flex items-center gap-2">
                      <label className="text-xs min-w-[110px]" style={{ color: 'var(--color-text-secondary)' }}>{key}</label>
                      <input
                        value={variableValues[key] ?? ''}
                        onChange={e => onVariableChange(key, e.target.value)}
                        className="flex-1 rounded-lg border px-2 py-1.5 text-xs outline-none"
                        style={{
                          background: 'var(--color-bg-tertiary)',
                          borderColor: 'var(--color-border)',
                          color: 'var(--color-text)',
                        }}
                        placeholder={`Value for ${key}`}
                        disabled={status === 'running'}
                      />
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        </div>
      )}
      {messages.length === 0 && (
        <div className="flex flex-col items-center justify-center h-full gap-4"
          style={{ color: 'var(--color-text-secondary)' }}>
          <div className={`relative ${christmas ? 'christmas-float' : ''}`}>
            <Bot size={48} strokeWidth={1.5} style={christmas ? { color: 'var(--color-primary)' } : undefined} />
            <SantaHatBadge size="lg" />
          </div>
          <div className="text-lg font-medium">{selectedAgentName || 'AI Assistant'}</div>
          <div className="text-sm">Send a message to start</div>
          {christmas && (
            <div
              className="inline-flex items-center gap-1.5 px-3 py-1 rounded-full text-xs border"
              style={{
                background: 'var(--christmas-banner-bg)',
                borderColor: 'color-mix(in srgb, var(--christmas-gold) 35%, var(--color-border))',
                color: 'var(--color-text-secondary)',
              }}
            >
              <Sparkles size={12} style={{ color: 'var(--christmas-gold)' }} aria-hidden="true" />
              <span>Merry Christmas! Send a holiday greeting for a snow surprise</span>
            </div>
          )}
        </div>
      )}
      <div className="max-w-4xl mx-auto flex flex-col gap-4">
        {hiddenMessageCount > 0 && (
          <button
            type="button"
            onClick={onShowEarlierMessages}
            className="self-center rounded-lg border px-3 py-1.5 text-xs cursor-pointer hover:opacity-80"
            style={{
              borderColor: 'var(--color-border)',
              background: 'var(--color-bg-secondary)',
              color: 'var(--color-text-secondary)',
            }}>
            Show earlier messages ({hiddenMessageCount})
          </button>
        )}
        {visibleMessages.map(({ msg, index }) => {
          const isStreamingLast = status === 'running' && index === messages.length - 1;
          return (
            <ChatMessageRow
              key={messageKey(msg, index)}
              msg={msg}
              msgIndex={index}
              messagesLength={messages.length}
              isStreamingLast={isStreamingLast}
              isThinking={isThinking}
              planTodos={isStreamingLast ? planTodos : null}
              sessionArtifacts={sessionArtifacts}
              agentMarkdownComponents={agentMarkdownComponents}
              onOpenArtifact={onOpenArtifact}
              terminalEnabled={terminalEnabled}
              onOpenSandboxTerminal={onOpenSandboxTerminal}
              onApproval={onApproval}
              showFeedback={showFeedback === true && index === lastAgentMsgIndex}
              onFeedbackClick={onFeedbackClick}
              onQuickReply={onQuickReply}
              interactiveDisabled={interactiveDisabled}
              onForkFromMessage={onForkFromMessage}
            />
          );
        })}
        <div ref={bottomRef} />
      </div>
      {showJumpToBottom && (
        <button
          onClick={() => onScrollToBottom('smooth')}
          className="absolute bottom-4 right-4 z-10 flex items-center justify-center rounded-full shadow-md cursor-pointer transition-opacity"
          style={{
            width: 36,
            height: 36,
            background: 'var(--color-bg-secondary)',
            border: '1px solid var(--color-border)',
            color: 'var(--color-text)',
          }}
          title="Jump to latest">
          <ChevronDown size={18} />
        </button>
      )}
    </div>
  );
});

export default ChatMessagesPanel;
