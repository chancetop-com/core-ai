import { memo, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useInRouterContext } from 'react-router-dom';
import { Bot, Check, ChevronDown, HardDrive, Link2, Search, Share2, ShieldAlert, Star } from 'lucide-react';
import type { AgentDefinition } from '../../../api/client';
import { api } from '../../../api/client';
import { usageSummary } from '../../settings/workspaceHelpers';
import type { ChatStatus } from '../types';

export interface WorkspaceChipInfo {
  id: string;
  name: string;
  runtimeStatus: string;
  volumeStatus: string;
  usedBytes?: number;
  capacityBytes?: number;
  sizeGb?: number;
}

interface AgentSelectorProps {
  status: ChatStatus;
  myAgents: AgentDefinition[];
  favoriteAgents: AgentDefinition[];
  selectedAgentId: string;
  selectedAgent?: AgentDefinition;
  onSelectAgent: (id: string, agent?: AgentDefinition) => void;
  onToggleFavorite: (id: string) => void;
  onCopyLink?: () => void;
  onShare?: () => void;
  workspace?: WorkspaceChipInfo | null;
}

function workspaceDotColor(runtimeStatus: string, volumeStatus: string): string {
  if (volumeStatus === 'ERROR' || runtimeStatus === 'ERROR') return '#dc2626';
  if (runtimeStatus === 'READY') return '#16a34a';
  if (runtimeStatus === 'PROVISIONING' || volumeStatus === 'PROVISIONING') return '#2563eb';
  return '#94a3b8';
}

function workspaceStatusLabel(runtimeStatus: string, volumeStatus: string): string {
  if (volumeStatus === 'ERROR') return 'volume error';
  if (volumeStatus === 'PROVISIONING') return 'preparing volume';
  if (runtimeStatus === 'READY') return 'runtime ready';
  if (runtimeStatus === 'PROVISIONING') return 'waking';
  if (runtimeStatus === 'ERROR') return 'wake error';
  return 'sleeping';
}

function canChatWithAgent(agent: AgentDefinition): boolean {
  return agent.type !== 'LLM_CALL' && (agent.status === 'PUBLISHED' || agent.type === 'local');
}

const AgentSelector = memo(function AgentSelector({
  status,
  myAgents,
  favoriteAgents,
  selectedAgentId,
  selectedAgent,
  onSelectAgent,
  onToggleFavorite,
  onCopyLink,
  onShare,
  workspace,
}: AgentSelectorProps) {
  const inRouter = useInRouterContext();
  const [open, setOpen] = useState(false);
  const [searchQuery, setSearchQuery] = useState('');
  const [searchedAgents, setSearchedAgents] = useState<AgentDefinition[]>([]);
  const dropdownRef = useRef<HTMLDivElement>(null);

  const favorites = useMemo(
    () => favoriteAgents.filter(agent => canChatWithAgent(agent)),
    [favoriteAgents],
  );
  // a pinned agent is listed under Favorites only, so the selector never shows the same agent twice
  const pinnedIds = useMemo(() => new Set(favorites.map(agent => agent.id)), [favorites]);
  const favoriteIds = useMemo(() => new Set(favoriteAgents.map(agent => agent.id)), [favoriteAgents]);
  const defaultAgents = useMemo(
    () => myAgents.filter(agent => agent.system_default && canChatWithAgent(agent) && !pinnedIds.has(agent.id)),
    [myAgents, pinnedIds],
  );
  const ownedAgents = useMemo(
    () => myAgents.filter(agent => !agent.system_default && canChatWithAgent(agent) && !pinnedIds.has(agent.id)),
    [myAgents, pinnedIds],
  );

  // Debounced server-side search for shared agents

  useEffect(() => {
    if (searchQuery.trim().length === 0) {
      setSearchedAgents([]);
      return;
    }
    let cancelled = false;
    const timer = setTimeout(() => {
      api.agents.list(false, searchQuery.trim(), 20).then(res => {
        if (!cancelled) setSearchedAgents((res.agents || []).filter(a => a.type !== 'LLM_CALL'));
      }).catch(() => {
        if (!cancelled) setSearchedAgents([]);
      });
    }, 300);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [searchQuery]);

  useEffect(() => {
    if (!open) return;

    const handlePointerDown = (event: PointerEvent) => {
      const dropdown = dropdownRef.current;
      const target = event.target as Node | null;
      if (!dropdown || !target) return;
      if (!dropdown.contains(target)) {
        setOpen(false);
        setSearchQuery('');
        setSearchedAgents([]);
      }
    };

    document.addEventListener('pointerdown', handlePointerDown);
    return () => {
      document.removeEventListener('pointerdown', handlePointerDown);
    };
  }, [open]);

  const handleSelect = (id: string, agent?: AgentDefinition) => {
    onSelectAgent(id, agent);
    setOpen(false);
    setSearchQuery('');
    setSearchedAgents([]);
  };

  const renderAgentRow = (agent: AgentDefinition, icon: 'bot' | 'star', showCreatedBy: boolean, favorited: boolean) => (
    <div key={agent.id}
      className="w-full flex items-center gap-2 px-2 py-1.5 rounded-lg transition-colors"
      style={{
        background: selectedAgentId === agent.id ? 'var(--color-bg-tertiary)' : 'transparent',
      }}
      onMouseEnter={event => { if (selectedAgentId !== agent.id) event.currentTarget.style.background = 'var(--color-bg-secondary)'; }}
      onMouseLeave={event => { if (selectedAgentId !== agent.id) event.currentTarget.style.background = 'transparent'; }}>
      <button
        onClick={() => handleSelect(agent.id, agent)}
        className="flex items-center gap-2 flex-1 min-w-0 text-left text-sm cursor-pointer"
        style={{ color: 'var(--color-text)', background: 'transparent' }}>
        {icon === 'bot' ? (
          <Bot size={14} style={{ color: 'var(--color-primary)' }} />
        ) : (
          <Star size={14} style={{ color: 'var(--color-primary)' }} fill={favorited ? 'var(--color-primary)' : 'none'} />
        )}
        <span className="flex-1 truncate">{agent.name}</span>
        {showCreatedBy && (
          <span className="text-xs truncate max-w-[90px]" style={{ color: 'var(--color-text-muted)' }}>{agent.created_by}</span>
        )}
        {selectedAgentId === agent.id && <Check size={14} style={{ color: 'var(--color-primary)' }} />}
      </button>
      <button
        title={favorited ? 'Remove favorite' : 'Add favorite'}
        className="p-1 rounded cursor-pointer transition-colors shrink-0"
        style={{ color: favorited ? 'var(--color-primary)' : 'var(--color-text-muted)' }}
        onMouseEnter={event => { event.currentTarget.style.color = 'var(--color-primary)'; }}
        onMouseLeave={event => { event.currentTarget.style.color = favorited ? 'var(--color-primary)' : 'var(--color-text-muted)'; }}
        onClick={() => onToggleFavorite(agent.id)}>
        <Star size={14} fill={favorited ? 'currentColor' : 'none'} />
      </button>
    </div>
  );

  return (
    <div className="border-b px-6 py-3 flex items-center justify-between"
      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
      <div className="flex items-center gap-3 min-w-0">
        <div className="relative" ref={dropdownRef}>
          <button
            onClick={() => setOpen(value => !value)}
            disabled={status === 'running'}
            className="flex w-full flex items-center justify-center gap-1.5 px-3 py-2 rounded-lg text-sm cursor-pointer disabled:opacity-40"
            style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
            <Bot size={14} style={{ color: 'var(--color-primary)' }} />
            <span className="truncate max-w-[160px]">{selectedAgent?.name || 'Select Agent'}</span>
            <ChevronDown size={14} className={open ? 'rotate-180' : ''} />
          </button>

          {open && (
            <div className="absolute left-0 top-11 z-50 w-[380px] rounded-xl border shadow-lg"
              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
              {favorites.length > 0 && (
                <div className="p-2">
                  <div className="flex items-center gap-2 px-2 py-1 text-xs font-medium"
                    style={{ color: 'var(--color-text-secondary)' }}>
                    <Star size={12} /> Favorites
                  </div>
                  <div className="max-h-[200px] overflow-auto">
                    {favorites.map(agent => renderAgentRow(agent, 'star', true, true))}
                  </div>
                </div>
              )}

              {defaultAgents.length > 0 && (
                <div className="p-2 border-t" style={{ borderColor: 'var(--color-border)' }}>
                  <div className="flex items-center gap-2 px-2 py-1 text-xs font-medium"
                    style={{ color: 'var(--color-text-secondary)' }}>
                    <Bot size={12} /> Default
                  </div>
                  <div className="max-h-[200px] overflow-auto">
                    {defaultAgents.map(agent => renderAgentRow(agent, 'bot', false, favoriteIds.has(agent.id)))}
                  </div>
                </div>
              )}

              {ownedAgents.length > 0 && (
                <div className="p-2 border-t" style={{ borderColor: 'var(--color-border)' }}>
                  <div className="flex items-center gap-2 px-2 py-1 text-xs font-medium"
                    style={{ color: 'var(--color-text-secondary)' }}>
                    <Bot size={12} /> My Agents
                  </div>
                  <div className="max-h-[200px] overflow-auto">
                    {ownedAgents.map(agent => renderAgentRow(agent, 'bot', false, favoriteIds.has(agent.id)))}
                  </div>
                </div>
              )}

              <div className="p-2 border-t" style={{ borderColor: 'var(--color-border)' }}>
                <div className="flex items-center gap-2 px-2 py-1 text-xs font-medium mb-1"
                  style={{ color: 'var(--color-text-secondary)' }}>
                  <Star size={12} /> Shared Agents
                </div>
                <div className="relative mb-1">
                  <Search size={12} className="absolute left-2 top-1/2 -translate-y-1/2"
                    style={{ color: 'var(--color-text-secondary)' }} />
                  <input
                    type="text"
                    value={searchQuery}
                    onChange={event => setSearchQuery(event.target.value)}
                    placeholder="Search shared agents..."
                    className="w-full pl-7 pr-2 py-1.5 rounded-lg border text-xs outline-none"
                    style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                  />
                </div>
                {searchQuery.length > 0 && (
                  <div className="max-h-[200px] overflow-auto">
                    {searchedAgents.length === 0 ? (
                      <div className="text-center py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                        No agents found
                      </div>
                    ) : (
                      searchedAgents.map(agent => renderAgentRow(agent, 'star', true, favoriteIds.has(agent.id)))
                    )}
                  </div>
                )}
              </div>
            </div>
          )}
        </div>

        {status === 'waiting_approval' && (
          <span
            data-testid="chat-status-waiting-approval"
            className="shrink-0 inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium"
            style={{ background: '#fef3c7', color: '#b45309' }}>
            <ShieldAlert size={12} />
            Waiting for approval
          </span>
        )}
        {selectedAgent && (
          <span className="flex-1 min-w-0 text-xs truncate" style={{ color: 'var(--color-text-secondary)' }}>
            {selectedAgent.model || 'default model'}
            {selectedAgent.description && ` · ${selectedAgent.description}`}
          </span>
        )}
        {workspace && (() => {
          const usage = usageSummary(workspace.usedBytes, workspace.capacityBytes);
          const usageLabel = usage ? usage.label : (workspace.sizeGb ? `${workspace.sizeGb} GB` : null);
          const statusText = workspaceStatusLabel(workspace.runtimeStatus, workspace.volumeStatus);
          const target = `/settings/workspaces/${workspace.id}`;
          const chipTitle = `Persistent workspace "${workspace.name}" · ${statusText}${usageLabel ? ` · ${usageLabel}` : ''}`;
          const chipBody = (
            <>
              <HardDrive size={12} className="shrink-0" />
              <span className="truncate max-w-[120px] font-medium" style={{ color: 'var(--color-text)' }}>
                {workspace.name}
              </span>
              <span className="inline-block w-1.5 h-1.5 rounded-full shrink-0"
                style={{ background: workspaceDotColor(workspace.runtimeStatus, workspace.volumeStatus) }} />
              <span className="shrink-0">{statusText}</span>
              {usageLabel && (
                <span className="shrink-0 opacity-80" data-testid="workspace-chip-usage">· {usageLabel}</span>
              )}
            </>
          );
          const className = 'shrink-0 inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs hover:opacity-80 transition-opacity';
          const style = { borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' };
          return inRouter ? (
            <Link to={target} title={chipTitle} aria-label={`Workspace ${workspace.name}`} className={className} style={style}>
              {chipBody}
            </Link>
          ) : (
            <a href={target} title={chipTitle} aria-label={`Workspace ${workspace.name}`} className={className} style={style}>
              {chipBody}
            </a>
          );
        })()}
        {(onCopyLink || onShare) && (
          <div className="ml-auto flex items-center gap-2 shrink-0">
            {onCopyLink && <button type="button" onClick={onCopyLink} title="Copy the live conversation link"
              className="flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs cursor-pointer"
              style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
              <Link2 size={14} /> Copy link
            </button>}
            {onShare && <button type="button" onClick={onShare} title="Share conversation"
              className="flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs cursor-pointer"
              style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
              <Share2 size={14} /> Share
            </button>}
          </div>
        )}
      </div>
    </div>
  );
});

export default AgentSelector;
