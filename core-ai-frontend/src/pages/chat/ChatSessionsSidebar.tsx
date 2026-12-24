import { useCallback, useEffect, useRef, useState } from 'react';
import { MessageSquare, Plus, Loader2, MoreHorizontal, Pencil, Link2, Share2, Trash2, CheckSquare, Square, X, GitBranch } from 'lucide-react';
import { sessionApi } from '../../api/session';
import type { ChatSessionSummary } from '../../api/session';
import { formatMessageTimeFull } from './utils';
import { sourceColors } from '../traces/colors';

interface Props {
  currentSessionId: string | null;
  draftSession?: ChatSessionSummary | null;
  refreshKey: number;
  onOpen: (session: ChatSessionSummary) => void;
  onNewChat: () => void;
  onDraftResolved?: () => void;
  onDeleted?: (sessionId: string) => void;
  onCopyLink?: (session: ChatSessionSummary) => void;
  onShare?: (session: ChatSessionSummary) => void;
  onFork?: (session: ChatSessionSummary) => void;
}

function formatTime(iso?: string): string {
  if (!iso) return '';
  const d = new Date(iso);
  const now = new Date();
  const sameDay = d.toDateString() === now.toDateString();
  if (sameDay) return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  const diffDays = Math.floor((now.getTime() - d.getTime()) / 86400000);
  if (diffDays < 7) return `${diffDays}d ago`;
  return d.toLocaleDateString();
}

const PAGE_SIZE = 50;

// Default is unfiltered: hub/A2A/API runs are conversations too, and the user may want to continue them.
const SOURCE_FILTERS: { key: string; label: string }[] = [
  { key: '', label: 'All sources' },
  { key: 'chat', label: 'Chat' },
  { key: 'hub', label: 'Hub' },
  { key: 'a2a', label: 'A2A' },
  { key: 'api', label: 'API' },
  { key: 'channel', label: 'Channel' },
  { key: 'scheduled', label: 'Scheduled' },
  { key: 'workflow', label: 'Workflow' },
];

export default function ChatSessionsSidebar({ currentSessionId, draftSession, refreshKey, onOpen, onNewChat, onDraftResolved, onDeleted, onCopyLink, onShare, onFork }: Props) {
  const [sessions, setSessions] = useState<ChatSessionSummary[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [menuId, setMenuId] = useState<string | null>(null);
  const [renameId, setRenameId] = useState<string | null>(null);
  const [renameValue, setRenameValue] = useState('');
  const [saving, setSaving] = useState(false);
  const [renameError, setRenameError] = useState('');
  const [selecting, setSelecting] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [deletingBatch, setDeletingBatch] = useState(false);
  const [sourceFilter, setSourceFilter] = useState('');
  const menuRef = useRef<HTMLDivElement | null>(null);
  const sessionsRef = useRef(sessions);
  sessionsRef.current = sessions;

  const loadInitial = useCallback(async () => {
    setLoading(true);
    try {
      const res = await sessionApi.listChatSessions(0, PAGE_SIZE, sourceFilter ? [sourceFilter] : undefined);
      setSessions(res.sessions || []);
      setTotal(res.total);
    } catch (e) {
      console.warn('failed to load chat sessions', e);
    } finally {
      setLoading(false);
    }
  }, [sourceFilter]);

  const loadMore = useCallback(async () => {
    setLoadingMore(true);
    try {
      const offset = sessionsRef.current.length;
      const res = await sessionApi.listChatSessions(offset, PAGE_SIZE, sourceFilter ? [sourceFilter] : undefined);
      setSessions(prev => [...prev, ...(res.sessions || [])]);
      setTotal(res.total);
    } catch (e) {
      console.warn('failed to load more chat sessions', e);
    } finally {
      setLoadingMore(false);
    }
  }, [sourceFilter]);

  useEffect(() => { loadInitial(); }, [loadInitial, refreshKey]);

  useEffect(() => {
    if (!draftSession) return;
    if (sessions.some(s => s.id === draftSession.id)) onDraftResolved?.();
  }, [draftSession, onDraftResolved, sessions]);

  const showDraft = sourceFilter === '' || sourceFilter === 'chat';
  const visibleSessions = draftSession && showDraft
    ? [draftSession, ...sessions.filter(s => s.id !== draftSession.id)]
    : sessions;

  // close the hover menu when clicking outside of it
  useEffect(() => {
    if (!menuId) return;
    const onDocClick = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) setMenuId(null);
    };
    document.addEventListener('click', onDocClick);
    return () => document.removeEventListener('click', onDocClick);
  }, [menuId]);

  const handleDelete = async (id: string) => {
    setMenuId(null);
    if (!confirm('Delete this conversation? (messages will remain in audit log)')) return;
    try {
      await sessionApi.deleteChatSession(id);
      setSessions(prev => prev.filter(s => s.id !== id));
      onDeleted?.(id);
    } catch (err) {
      console.warn('failed to delete chat session', err);
    }
  };

  const toggleSelect = (id: string) => {
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
  };

  const enterSelectMode = () => {
    setSelecting(true);
    setSelectedIds(new Set());
    setMenuId(null);
  };

  const exitSelectMode = () => {
    setSelecting(false);
    setSelectedIds(new Set());
  };

  const handleBatchDelete = async () => {
    if (selectedIds.size === 0 || deletingBatch) return;
    if (!confirm(`Delete ${selectedIds.size} selected conversation${selectedIds.size > 1 ? 's' : ''}? (messages will remain in audit log)`)) return;
    setDeletingBatch(true);
    try {
      const ids = Array.from(selectedIds);
      await sessionApi.batchDeleteChatSessions(ids);
      setSessions(prev => prev.filter(s => !selectedIds.has(s.id)));
      ids.forEach(id => onDeleted?.(id));
      exitSelectMode();
    } catch (err) {
      console.warn('failed to batch delete chat sessions', err);
    } finally {
      setDeletingBatch(false);
    }
  };

  const openRename = (s: ChatSessionSummary) => {
    setMenuId(null);
    setRenameId(s.id);
    setRenameValue(s.title || '');
    setRenameError('');
  };

  const closeRename = () => {
    if (saving) return;
    setRenameId(null);
    setRenameValue('');
    setRenameError('');
  };

  const submitRename = async () => {
    const id = renameId;
    const title = renameValue.trim().replace(/\s+/g, ' ');
    if (!id || !title) return;
    setSaving(true);
    setRenameError('');
    try {
      await sessionApi.renameChatSession(id, title);
      setSessions(prev => prev.map(s => (s.id === id ? { ...s, title } : s)));
      setRenameId(null);
      setRenameValue('');
    } catch (err) {
      console.warn('failed to rename chat session', err);
      setRenameError('Failed to rename. Please try again.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="flex flex-col border-r h-full w-60 shrink-0"
      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
      <div className="px-3 py-3 border-b" style={{ borderColor: 'var(--color-border)' }}>
        {selecting ? (
          <div className="flex items-center gap-2">
            <button onClick={exitSelectMode}
              className="flex items-center justify-center gap-1 px-2 py-2 rounded-lg text-xs cursor-pointer hover:opacity-80 flex-1"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              <X size={14} /> Cancel
            </button>
            <button onClick={handleBatchDelete} disabled={selectedIds.size === 0 || deletingBatch}
              className="flex items-center justify-center gap-1 px-2 py-2 rounded-lg text-xs cursor-pointer disabled:opacity-50 flex-1"
              style={{ background: 'var(--color-danger, #e5484d)', color: 'white' }}>
              {deletingBatch ? (
                <><Loader2 size={12} className="animate-spin" /> Deleting…</>
              ) : (
                <><Trash2 size={14} /> Delete ({selectedIds.size})</>
              )}
            </button>
          </div>
        ) : (
          <div className="flex items-center gap-1.5">
            <button onClick={onNewChat}
              className="flex-1 flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg text-sm cursor-pointer"
              style={{ background: 'var(--color-primary)', color: 'white' }}>
              <Plus size={14} /> New Chat
            </button>
            <button onClick={enterSelectMode} disabled={sessions.length === 0}
              className="flex items-center justify-center p-2 rounded-lg cursor-pointer disabled:opacity-30 hover:opacity-80 transition-opacity"
              style={{ color: 'var(--color-text-secondary)' }}
              title="Select conversations">
              <CheckSquare size={14} />
            </button>
          </div>
        )}
        <select value={sourceFilter} onChange={e => setSourceFilter(e.target.value)}
          className="mt-2 w-full px-2 py-1.5 rounded-md border text-xs cursor-pointer"
          style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
          title="Filter conversations by where they were started">
          {SOURCE_FILTERS.map(option => <option key={option.key} value={option.key}>{option.label}</option>)}
        </select>
      </div>
      <div className="flex-1 overflow-auto">
        {loading && visibleSessions.length === 0 && (
          <div className="flex items-center justify-center py-6" style={{ color: 'var(--color-text-secondary)' }}>
            <Loader2 size={16} className="animate-spin" />
          </div>
        )}
        {!loading && visibleSessions.length === 0 && (
          <div className="px-4 py-6 text-xs text-center" style={{ color: 'var(--color-text-secondary)' }}>
            No conversations yet
          </div>
        )}
        {visibleSessions.map((s, index) => {
          const isDraft = draftSession != null && index === 0 && s.id === draftSession.id;
          const active = s.id === currentSessionId;
          const selected = selectedIds.has(s.id);
          return (
            <div key={s.id}
              onClick={() => {
                if (isDraft) return;
                if (selecting) { toggleSelect(s.id); return; }
                onOpen(s);
              }}
              className="group relative w-full text-left px-3 py-2 flex items-start gap-2 cursor-pointer border-l-2 transition-colors"
              style={{
                borderColor: active && !selecting ? 'var(--color-primary)' : 'transparent',
                background: selecting && selected ? 'var(--color-primary-bg)' : (active && !selecting ? 'var(--color-bg-tertiary)' : 'transparent'),
                color: 'var(--color-text)',
              }}>
              {isDraft ? (
                <MessageSquare size={14} className="mt-0.5 shrink-0" style={{ color: 'var(--color-text-secondary)' }} />
              ) : selecting ? (
                selected
                  ? <CheckSquare size={14} className="mt-0.5 shrink-0" style={{ color: 'var(--color-primary)' }} />
                  : <Square size={14} className="mt-0.5 shrink-0" style={{ color: 'var(--color-text-secondary)' }} />
              ) : (
                <MessageSquare size={14} className="mt-0.5 shrink-0" style={{ color: 'var(--color-text-secondary)' }} />
              )}
              <div className="flex-1 min-w-0">
                <div className="text-sm truncate flex items-center gap-1" title={s.title || s.id}>
                  {s.forked_from_session_id && (
                    <span title={`Forked from ${s.forked_from_session_id}`} className="shrink-0" style={{ color: 'var(--color-text-secondary)' }}>
                      <GitBranch size={11} />
                    </span>
                  )}
                  <span className="truncate">{s.title || '(untitled)'}</span>
                </div>
                <div className="text-[10px] mt-0.5 flex items-center gap-1" style={{ color: 'var(--color-text-secondary)' }}
                  title={formatMessageTimeFull(s.last_message_at || s.created_at)}>
                  {s.source && s.source !== 'chat' && (
                    <span className="px-1 rounded shrink-0"
                      style={{ background: 'var(--color-bg-tertiary)', color: sourceColors(s.source).color }}>
                      {sourceColors(s.source).label}
                    </span>
                  )}
                  <span className="truncate">
                    {formatTime(s.last_message_at || s.created_at)}
                    {s.message_count ? ` · ${s.message_count} msg` : ''}
                  </span>
                </div>
              </div>
              {!selecting && !isDraft && (
                <button onClick={e => { e.stopPropagation(); setMenuId(menuId === s.id ? null : s.id); }}
                  className="opacity-0 group-hover:opacity-100 mt-0.5 p-1 rounded cursor-pointer transition-opacity"
                  style={{ color: 'var(--color-text-secondary)' }}
                  title="More actions">
                  <MoreHorizontal size={14} />
                </button>
              )}
              {menuId === s.id && (
                <div ref={menuRef} onClick={e => e.stopPropagation()}
                  className="absolute right-2 top-8 z-10 py-1 rounded-md border shadow-md text-sm"
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
                  <button onClick={() => openRename(s)}
                    className="w-full flex items-center gap-2 px-3 py-1.5 cursor-pointer hover:opacity-80"
                    style={{ color: 'var(--color-text)' }}>
                    <Pencil size={13} /> Rename
                  </button>
                  {onCopyLink && <button onClick={() => { setMenuId(null); onCopyLink(s); }}
                    className="w-full flex items-center gap-2 px-3 py-1.5 cursor-pointer hover:opacity-80"
                    style={{ color: 'var(--color-text)' }}>
                    <Link2 size={13} /> Copy link
                  </button>}
                  {onFork && <button onClick={() => { setMenuId(null); onFork(s); }}
                    className="w-full flex items-center gap-2 px-3 py-1.5 cursor-pointer hover:opacity-80"
                    style={{ color: 'var(--color-text)' }}>
                    <GitBranch size={13} /> Fork conversation
                  </button>}
                  {onShare && <button onClick={() => { setMenuId(null); onShare(s); }}
                    className="w-full flex items-center gap-2 px-3 py-1.5 cursor-pointer hover:opacity-80"
                    style={{ color: 'var(--color-text)' }}>
                    <Share2 size={13} /> Share conversation
                  </button>}
                  <button onClick={() => handleDelete(s.id)}
                    className="w-full flex items-center gap-2 px-3 py-1.5 cursor-pointer hover:opacity-80"
                    style={{ color: 'var(--color-danger, #e5484d)' }}>
                    <Trash2 size={13} /> Delete
                  </button>
                </div>
              )}
            </div>
          );
        })}
        {sessions.length < total && (
          <button onClick={loadMore} disabled={loadingMore}
            className="w-full flex items-center justify-center gap-1.5 py-2 text-xs cursor-pointer disabled:opacity-50 hover:opacity-80 transition-opacity"
            style={{ color: 'var(--color-text-secondary)' }}>
            {loadingMore ? (
              <><Loader2 size={12} className="animate-spin" /> Loading…</>
            ) : (
              'More'
            )}
          </button>
        )}
      </div>

      {renameId && (
        <div className="fixed inset-0 z-50 flex items-center justify-center"
          style={{ background: 'rgba(0,0,0,0.4)' }}
          onClick={closeRename}>
          <div onClick={e => e.stopPropagation()}
            role="dialog"
            aria-modal="true"
            aria-label="Rename conversation"
            className="w-80 p-4 rounded-lg border shadow-lg"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
            <div className="text-sm font-medium mb-2" style={{ color: 'var(--color-text)' }}>Rename conversation</div>
            <input autoFocus value={renameValue} maxLength={100}
              onChange={e => setRenameValue(e.target.value)}
              onKeyDown={e => {
                if (e.key === 'Enter') submitRename();
                if (e.key === 'Escape') closeRename();
              }}
              className="w-full px-2 py-1.5 rounded border text-sm outline-none"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }} />
            {renameError && (
              <div className="text-xs mt-1" style={{ color: 'var(--color-danger, #e5484d)' }}>{renameError}</div>
            )}
            <div className="flex justify-end gap-2 mt-3">
              <button onClick={closeRename} disabled={saving}
                className="px-3 py-1.5 rounded text-sm cursor-pointer"
                style={{ color: 'var(--color-text-secondary)' }}>
                Cancel
              </button>
              <button onClick={submitRename} disabled={saving || !renameValue.trim()}
                className="px-3 py-1.5 rounded text-sm cursor-pointer disabled:opacity-50"
                style={{ background: 'var(--color-primary)', color: 'white' }}>
                {saving ? 'Saving…' : 'Save'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
