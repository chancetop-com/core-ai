import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Plus, Bot, Download, FileUp, Check, ChevronLeft, ChevronRight, Search, Star, Sparkles, Pencil, Brain, AlertTriangle } from 'lucide-react';
import { api } from '../../api/client';
import type { AgentDefinition } from '../../api/client';
import { useAuth } from '../../api/auth';
import { useListState } from '../../hooks/useListState';
import StatusBadge from '../../components/StatusBadge';
import { healthIssueCount, healthTooltip, needsAttention } from './agentHealth';

const DEFAULT_LIMIT = 10;
const DEFAULT_SORT_BY = 'updated_at';

type AgentTab = 'my' | 'other';
type AgentTypeFilter = 'ALL' | 'AGENT' | 'LLM_CALL';

function pageFor(offset: number, limit: number) {
  return Math.floor(offset / limit) + 1;
}

function agentPageKey(tab: AgentTab, query: string, offset: number, limit: number, sortBy: string, type: AgentTypeFilter) {
  return `${tab}\u0000${query}\u0000${offset}\u0000${limit}\u0000${sortBy}\u0000${type}`;
}

export default function AgentList() {
  const [myAgents, setMyAgents] = useState<AgentDefinition[]>([]);
  const [otherAgents, setOtherAgents] = useState<AgentDefinition[]>([]);
  const [myTotal, setMyTotal] = useState(0);
  const [otherTotal, setOtherTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [pageLoading, setPageLoading] = useState(false);
  const [importing, setImporting] = useState(false);
  const [selectMode, setSelectMode] = useState(false);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [activeTab, setActiveTab] = useListState<AgentTab>('agents.activeTab', 'my');
  const [myOffset, setMyOffset] = useListState('agents.myOffset', 0);
  const [otherOffset, setOtherOffset] = useListState('agents.otherOffset', 0);
  const [limit, setLimit] = useListState('agents.limit', DEFAULT_LIMIT);
  const [query, setQuery] = useListState('agents.query', '');
  const [sortBy, setSortBy] = useListState<'updated_at' | 'created_at'>('agents.sortBy', DEFAULT_SORT_BY);
  const [typeFilter, setTypeFilter] = useListState<AgentTypeFilter>('agents.typeFilter', 'ALL');
  const navigate = useNavigate();
  const { user } = useAuth();
  const isAdmin = user?.role === 'admin';
  const fileRef = useRef<HTMLInputElement>(null);
  const [showCreateDialog, setShowCreateDialog] = useState(false);
  const debounceRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const reqIdRef = useRef<Record<AgentTab, number>>({ my: 0, other: 0 });
  const loadedKeysRef = useRef<Record<AgentTab, string | null>>({ my: null, other: null });
  const loadingKeysRef = useRef<Record<AgentTab, string | null>>({ my: null, other: null });

  const loadAgents = useCallback(async (tab: AgentTab, offset: number, search: string) => {
    const trimmed = search.trim();
    const key = agentPageKey(tab, trimmed, offset, limit, sortBy, typeFilter);
    if (loadedKeysRef.current[tab] === key || loadingKeysRef.current[tab] === key) return;
    const requestId = ++reqIdRef.current[tab];
    loadingKeysRef.current[tab] = key;
    setPageLoading(true);
    try {
      const res = await api.agents.list(tab === 'my', trimmed || undefined, limit, pageFor(offset, limit), sortBy, tab === 'my' && !isAdmin ? false : undefined, typeFilter === 'ALL' ? undefined : typeFilter);
      if (requestId !== reqIdRef.current[tab]) return;
      if (tab === 'my') {
        setMyAgents(res.agents || []);
        setMyTotal(res.total || 0);
      } else {
        setOtherAgents(res.agents || []);
        setOtherTotal(res.total || 0);
      }
      loadedKeysRef.current[tab] = key;
    } catch (err) {
      console.error('Failed to load agents:', err);
    } finally {
      if (loadingKeysRef.current[tab] === key) loadingKeysRef.current[tab] = null;
      if (requestId === reqIdRef.current[tab]) setPageLoading(false);
    }
  }, [limit, sortBy, isAdmin, typeFilter]);

  const loadMyAgents = () => {
    loadedKeysRef.current.my = null;
    void loadAgents('my', myOffset, query);
  };

  useEffect(() => {
    setLoading(true);
    // Seed both tabs; the tab the user is returning to keeps its restored query/page,
    // so the list never flashes page 1 before the restored page arrives.
    const tab = activeTab;
    const myQuery = tab === 'my' ? query.trim() : '';
    const otherQuery = tab === 'other' ? query.trim() : '';
    const myLimit = tab === 'my' ? limit : DEFAULT_LIMIT;
    const otherLimit = tab === 'other' ? limit : DEFAULT_LIMIT;
    const myPage = tab === 'my' ? pageFor(myOffset, myLimit) : 1;
    const otherPage = tab === 'other' ? pageFor(otherOffset, otherLimit) : 1;
    const mySort = tab === 'my' ? sortBy : DEFAULT_SORT_BY;
    const otherSort = tab === 'other' ? sortBy : DEFAULT_SORT_BY;
    const myType = tab === 'my' ? typeFilter : 'ALL';
    const otherType = tab === 'other' ? typeFilter : 'ALL';
    const myKey = agentPageKey('my', myQuery, tab === 'my' ? myOffset : 0, myLimit, mySort, myType);
    const otherKey = agentPageKey('other', otherQuery, tab === 'other' ? otherOffset : 0, otherLimit, otherSort, otherType);
    Promise.all([
      api.agents.list(true, myQuery || undefined, myLimit, myPage, mySort, isAdmin ? undefined : false, myType === 'ALL' ? undefined : myType),
      api.agents.list(false, otherQuery || undefined, otherLimit, otherPage, otherSort, undefined, otherType === 'ALL' ? undefined : otherType),
    ]).then(([myRes, otherRes]) => {
      setMyAgents(myRes.agents || []);
      setMyTotal(myRes.total || 0);
      setOtherAgents(otherRes.agents || []);
      setOtherTotal(otherRes.total || 0);
      loadedKeysRef.current.my = myKey;
      loadedKeysRef.current.other = otherKey;
    }).finally(() => setLoading(false));
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (loading) return;
    const offset = activeTab === 'my' ? myOffset : otherOffset;
    const trimmed = query.trim();
    const key = agentPageKey(activeTab, trimmed, offset, limit, sortBy, typeFilter);
    if (loadedKeysRef.current[activeTab] === key || loadingKeysRef.current[activeTab] === key) return;
    if (debounceRef.current) clearTimeout(debounceRef.current);
    debounceRef.current = setTimeout(() => { void loadAgents(activeTab, offset, query); }, 300);
    return () => { if (debounceRef.current) clearTimeout(debounceRef.current); };
  }, [activeTab, myOffset, otherOffset, query, limit, sortBy, typeFilter, loading, loadAgents]);

  useEffect(() => {
    setSelected(new Set());
  }, [activeTab, myOffset, otherOffset, query, limit, sortBy, typeFilter]);

  const currentAgents = activeTab === 'my' ? myAgents : otherAgents;
  const currentOffset = activeTab === 'my' ? myOffset : otherOffset;
  const setCurrentOffset = activeTab === 'my' ? setMyOffset : setOtherOffset;
  const currentTotal = activeTab === 'my' ? myTotal : otherTotal;
  const currentLoading = loading || pageLoading;
  const pagedAgents = currentAgents;

  const handleCreate = () => {
    setShowCreateDialog(true);
  };

  const toggleSelect = (id: string, e: React.MouseEvent) => {
    e.stopPropagation();
    setSelected(prev => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
  };

  const toggleSelectAll = () => {
    if (selected.size === currentAgents.length) {
      setSelected(new Set());
    } else {
      setSelected(new Set(currentAgents.map(a => a.id)));
    }
  };

  const handleExport = async () => {
    const toExport = currentAgents.filter(a => selected.has(a.id));
    if (toExport.length === 0) return;
    try {
      const envelopes = await Promise.all(toExport.map(a => api.agents.exportAgent(a.id)));
      const json = JSON.stringify(envelopes.length === 1 ? envelopes[0] : envelopes, null, 2);
      const blob = new Blob([json], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      const fileName = toExport.length === 1
        ? `${toExport[0].name.replace(/\s+/g, '-').toLowerCase()}.agent.json`
        : `agents-export-${new Date().toISOString().slice(0, 10)}.json`;
      link.download = fileName;
      link.click();
      URL.revokeObjectURL(url);
      setSelectMode(false);
      setSelected(new Set());
    } catch (err) {
      alert(`Export failed: ${(err as Error).message}`);
    }
  };

  const handleImportFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setImporting(true);
    try {
      const text = await file.text();
      const data = JSON.parse(text);
      const items = Array.isArray(data) ? data : [data];
      const created: string[] = [];
      const unresolved: string[] = [];
      const failures: string[] = [];
      for (const item of items) {
        const label = item && typeof item === 'object' && item.name ? String(item.name) : 'unnamed agent';
        try {
          const res = await api.agents.importAgent(JSON.stringify(item));
          if (res.agent) created.push(res.agent.name);
          for (const ref of res.unresolved_references || []) {
            const kind = ref.ref_type === 'SKILL' ? 'Skill' : 'Sub-agent';
            unresolved.push(`${kind} "${ref.ref_name || ref.ref_id}" — ${ref.message}`);
          }
        } catch (err) {
          failures.push(`${label}: ${(err as Error).message}`);
        }
      }
      const lines = [`Imported ${created.length} of ${items.length} agent(s).`];
      if (created.length > 0) lines.push('', `Created: ${created.join(', ')}`);
      if (unresolved.length > 0) {
        lines.push('', `Skipped ${unresolved.length} unavailable reference(s):`, ...unresolved.map(u => `- ${u}`));
      }
      if (failures.length > 0) lines.push('', 'Failed:', ...failures.map(f => `- ${f}`));
      alert(lines.join('\n'));
      loadMyAgents();
    } catch {
      alert('Invalid JSON file');
    } finally {
      setImporting(false);
      e.target.value = '';
    }
  };

  const formatTime = (iso: string) => {
    if (!iso) return '-';
    const d = new Date(iso);
    const now = Date.now();
    const diff = now - d.getTime();
    if (diff < 60_000) return 'just now';
    if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}m ago`;
    if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)}h ago`;
    return d.toLocaleDateString();
  };

  const handleTabChange = (tab: 'my' | 'other') => {
    setActiveTab(tab);
    setSelectMode(false);
    setSelected(new Set());
    setQuery('');
    setTypeFilter('ALL');
    setMyOffset(0);
    setOtherOffset(0);
  };

  const handleTypeFilterChange = (type: AgentTypeFilter) => {
    setTypeFilter(type);
    setMyOffset(0);
    setOtherOffset(0);
  };

  return (
    <>
    <div className="p-6">
      <div className="flex items-center justify-between mb-6">
        <div>
          <h1 className="text-2xl font-semibold">Agents</h1>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Create and manage your AI agents, or browse shared agents from others
          </p>
        </div>
        <div className="flex items-center gap-2">
          {activeTab === 'my' && selectMode ? (
            <>
              <span className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>
                {selected.size} selected
              </span>
              <button onClick={toggleSelectAll}
                className="px-3 py-2 rounded-lg text-sm border cursor-pointer"
                style={{ borderColor: 'var(--color-border)' }}>
                {selected.size === currentAgents.length ? 'Deselect All' : 'Select All'}
              </button>
              <button onClick={handleExport} disabled={selected.size === 0}
                className="flex items-center gap-1.5 px-3 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-40"
                style={{ background: 'var(--color-primary)' }}>
                <Download size={14} /> Export ({selected.size})
              </button>
              <button onClick={() => { setSelectMode(false); setSelected(new Set()); }}
                className="px-3 py-2 rounded-lg text-sm border cursor-pointer"
                style={{ borderColor: 'var(--color-border)' }}>
                Cancel
              </button>
            </>
          ) : (
            <>
              {activeTab === 'my' && myTotal > 0 && (
                <button onClick={() => setSelectMode(true)}
                  className="flex items-center gap-1.5 px-3 py-2 rounded-lg text-sm border cursor-pointer"
                  style={{ borderColor: 'var(--color-border)' }}>
                  <Download size={14} /> Export
                </button>
              )}
              {activeTab === 'my' && (
                <label className="flex items-center gap-1.5 px-3 py-2 rounded-lg text-sm border cursor-pointer"
                  style={{ borderColor: 'var(--color-border)', opacity: importing ? 0.5 : 1 }}>
                  <FileUp size={14} /> {importing ? 'Importing...' : 'Import'}
                  <input ref={fileRef} type="file" accept=".json" className="hidden" onChange={handleImportFile} disabled={importing} />
                </label>
              )}
              {activeTab === 'my' && (
                <button onClick={handleCreate}
                  className="flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
                  style={{ background: 'var(--color-primary)' }}>
                  <Plus size={16} /> New Agent
                </button>
              )}
            </>
          )}
        </div>
      </div>

      <div className="mb-4 flex items-center justify-between">
        <div className="flex items-center gap-2">
          <div className="flex gap-1 p-1 rounded-lg" style={{ background: 'var(--color-bg-secondary)' }}>
            <button
              onClick={() => handleTabChange('my')}
              className="flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium transition-colors cursor-pointer"
              style={{
                background: activeTab === 'my' ? 'var(--color-bg-tertiary)' : 'transparent',
                color: activeTab === 'my' ? 'var(--color-text)' : 'var(--color-text-secondary)',
              }}>
              <Bot size={14} />
              My Agents
              <span className="px-1.5 py-0.5 rounded text-xs" style={{ background: 'var(--color-bg)', color: 'var(--color-text-secondary)' }}>
                {myTotal}
              </span>
            </button>
            <button
              onClick={() => handleTabChange('other')}
              className="flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium transition-colors cursor-pointer"
              style={{
                background: activeTab === 'other' ? 'var(--color-bg-tertiary)' : 'transparent',
                color: activeTab === 'other' ? 'var(--color-text)' : 'var(--color-text-secondary)',
              }}>
              <Star size={14} />
              Shared Agents
              <span className="px-1.5 py-0.5 rounded text-xs" style={{ background: 'var(--color-bg)', color: 'var(--color-text-secondary)' }}>
                {otherTotal}
              </span>
            </button>
          </div>
          <div className="flex gap-1 p-1 rounded-lg" style={{ background: 'var(--color-bg-secondary)' }}>
            <button
              onClick={() => handleTypeFilterChange('ALL')}
              className="px-3 py-1.5 rounded-lg text-xs font-medium transition-colors cursor-pointer"
              style={{
                background: typeFilter === 'ALL' ? 'var(--color-bg-tertiary)' : 'transparent',
                color: typeFilter === 'ALL' ? 'var(--color-text)' : 'var(--color-text-secondary)',
              }}>
              All
            </button>
            <button
              onClick={() => handleTypeFilterChange('AGENT')}
              className="px-3 py-1.5 rounded-lg text-xs font-medium transition-colors cursor-pointer"
              style={{
                background: typeFilter === 'AGENT' ? 'var(--color-bg-tertiary)' : 'transparent',
                color: typeFilter === 'AGENT' ? 'var(--color-text)' : 'var(--color-text-secondary)',
              }}>
              Agents
            </button>
            <button
              onClick={() => handleTypeFilterChange('LLM_CALL')}
              className="px-3 py-1.5 rounded-lg text-xs font-medium transition-colors cursor-pointer"
              style={{
                background: typeFilter === 'LLM_CALL' ? '#ec4899' : 'transparent',
                color: typeFilter === 'LLM_CALL' ? 'white' : 'var(--color-text-secondary)',
              }}>
              LLM Calls
            </button>
          </div>
        </div>
        <div className="flex items-center gap-2">
          <div className="relative w-64">
            <Search size={14} className="absolute left-3 top-1/2 -translate-y-1/2"
              style={{ color: 'var(--color-text-secondary)' }} />
            <input type="text" value={query}
              onChange={e => { setQuery(e.target.value); setMyOffset(0); setOtherOffset(0); }}
              placeholder="Search by name, display name, or description..."
              className="w-full pl-9 pr-3 py-2 rounded-lg border text-sm outline-none"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }} />
          </div>
          <select value={sortBy}
            onChange={e => { setSortBy(e.target.value as 'updated_at' | 'created_at'); setMyOffset(0); setOtherOffset(0); }}
            className="px-3 py-2 rounded-lg border text-sm outline-none cursor-pointer"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
            <option value="updated_at">Sort: Updated ↓</option>
            <option value="created_at">Sort: Created ↓</option>
          </select>
        </div>
      </div>

      <div className="grid gap-4">
        {currentLoading ? (
          <div className="text-center py-12" style={{ color: 'var(--color-text-secondary)' }}>Loading...</div>
        ) : pagedAgents.length === 0 ? (
          <div className="text-center py-12 rounded-xl border"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
            {activeTab === 'my'
              ? 'No agents yet. Click "New Agent" to create one, or import from a JSON file.'
              : 'No shared agents available yet.'}
          </div>
        ) : pagedAgents.map(a => (
          <div key={a.id}
            onClick={() => activeTab === 'my' && selectMode ? toggleSelect(a.id, { stopPropagation: () => {} } as React.MouseEvent) : navigate(`/agents/${a.id}`)}
            className="rounded-xl border p-4 cursor-pointer transition-colors"
            style={{
              background: selected.has(a.id) ? 'var(--color-bg-tertiary)' : 'var(--color-bg-secondary)',
              borderColor: selected.has(a.id) ? 'var(--color-primary)' : 'var(--color-border)',
            }}
            onMouseEnter={e => { if (!selected.has(a.id)) e.currentTarget.style.background = 'var(--color-bg-tertiary)'; }}
            onMouseLeave={e => { if (!selected.has(a.id)) e.currentTarget.style.background = selected.has(a.id) ? 'var(--color-bg-tertiary)' : 'var(--color-bg-secondary)'; }}>
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-3">
                {activeTab === 'my' && selectMode ? (
                  <div className="w-5 h-5 rounded border flex items-center justify-center flex-shrink-0"
                    style={{
                      borderColor: selected.has(a.id) ? 'var(--color-primary)' : 'var(--color-border)',
                      background: selected.has(a.id) ? 'var(--color-primary)' : 'transparent',
                    }}>
                    {selected.has(a.id) && <Check size={12} color="white" />}
                  </div>
                ) : (
                  <Bot size={18} style={{ color: 'var(--color-primary)' }} />
                )}
                <span className="font-medium">{a.display_name || a.name}</span>
                {a.display_name && a.display_name !== a.name && (
                  <span className="text-xs font-mono" style={{ color: 'var(--color-text-secondary)' }}>{a.name}</span>
                )}
                {needsAttention(a.health) && (
                  <span
                    role="img"
                    aria-label={`Agent needs attention: ${healthIssueCount(a.health)} issue${healthIssueCount(a.health) === 1 ? '' : 's'}`}
                    title={healthTooltip(a.health)}
                    className="inline-flex items-center gap-0.5 flex-shrink-0"
                    style={{ color: '#d97706' }}>
                    <AlertTriangle size={15} />
                    {healthIssueCount(a.health) > 1 && (
                      <span className="text-[10px] px-1 rounded-full"
                        style={{ background: 'rgba(217,119,6,0.15)', color: '#b45309' }}>
                        {healthIssueCount(a.health)}
                      </span>
                    )}
                  </span>
                )}
                <StatusBadge status={a.status} />
                {a.has_unpublished_changes && (
                  <span className="px-2 py-0.5 rounded text-xs whitespace-nowrap"
                    title="Scheduled and triggered runs still execute the published version"
                    style={{ background: 'rgba(217,119,6,0.12)', color: '#b45309' }}>
                    Unpublished changes
                  </span>
                )}
                <span className="px-2 py-0.5 rounded text-xs"
                  style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                  {a.type}
                </span>
              </div>
              <div className="flex items-center gap-2">
                <button onClick={e => { e.stopPropagation(); navigate(`/agents/${a.id}/memories`); }}
                  className="flex items-center gap-1 px-3 py-1.5 rounded-lg text-xs border cursor-pointer"
                  style={{ borderColor: 'var(--color-primary)', color: 'var(--color-primary)' }}
                  title="Agent Memory">
                  <Brain size={13} /> Memory
                </button>
                <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                  Updated {formatTime(a.updated_at)}{a.updated_by ? ` by ${a.updated_by}` : ''}
                </span>
              </div>
            </div>
            {a.description && (
              <p className="text-sm mt-1 ml-8" style={{ color: 'var(--color-text-secondary)' }}>{a.description}</p>
            )}
            <div className="flex items-center gap-4 mt-2 ml-8 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              {a.model && <span>Model: {a.model}</span>}
              {a.max_turns && <span>Max turns: {a.max_turns}</span>}
              {a.created_by && <span>Created by: {a.created_by}</span>}
            </div>
          </div>
        ))}
      </div>

      {currentTotal > 0 && (
        <div className="flex items-center justify-between mt-4">
          <div className="flex items-center gap-3">
            <span className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>
              Showing {currentOffset + 1}-{Math.min(currentOffset + limit, currentTotal)} of {currentTotal}
            </span>
            <select value={limit}
              onChange={e => { setLimit(Number(e.target.value)); setMyOffset(0); setOtherOffset(0); }}
              className="px-2 py-1 rounded-lg border text-xs"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
              {[10, 20, 50].map(n => <option key={n} value={n}>{n} / page</option>)}
            </select>
          </div>
          <div className="flex gap-2">
            <button onClick={() => setCurrentOffset(Math.max(0, currentOffset - limit))} disabled={currentOffset === 0}
              className="px-3 py-1.5 rounded-lg border text-sm flex items-center gap-1 disabled:opacity-40 cursor-pointer"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
              <ChevronLeft size={14} /> Prev
            </button>
            <button onClick={() => setCurrentOffset(currentOffset + limit)} disabled={currentOffset + limit >= currentTotal}
              className="px-3 py-1.5 rounded-lg border text-sm flex items-center gap-1 disabled:opacity-40 cursor-pointer"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
              Next <ChevronRight size={14} />
            </button>
          </div>
        </div>
      )}
    </div>
    {showCreateDialog && (
      <div className="fixed inset-0 z-50 flex items-center justify-center"
        style={{ background: 'rgba(0,0,0,0.5)' }}
        onClick={() => setShowCreateDialog(false)}>
        <div className="rounded-2xl shadow-2xl w-[480px] p-6"
          style={{ background: 'var(--color-bg)' }}
          onClick={e => e.stopPropagation()}>
          <h2 className="text-xl font-semibold mb-2">Create New Agent</h2>
          <p className="text-sm mb-6" style={{ color: 'var(--color-text-secondary)' }}>
            Choose how you want to create your agent
          </p>
          <div className="grid grid-cols-2 gap-4">
            <button
              onClick={() => { setShowCreateDialog(false); navigate('/agents/new'); }}
              className="flex flex-col items-center gap-3 p-5 rounded-xl border cursor-pointer transition-all hover:border-[var(--color-primary)] hover:shadow-md"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
              <div className="w-12 h-12 rounded-xl flex items-center justify-center"
                style={{ background: 'var(--color-bg-tertiary)' }}>
                <Pencil size={22} style={{ color: 'var(--color-primary)' }} />
              </div>
              <div className="text-center">
                <div className="font-medium text-sm">Manual</div>
                <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Configure all settings yourself in the editor
                </div>
              </div>
            </button>
            <button
              onClick={() => { setShowCreateDialog(false); navigate('/chat?agent=agent-builder&auto=help'); }}
              className="flex flex-col items-center gap-3 p-5 rounded-xl border cursor-pointer transition-all hover:border-[var(--color-primary)] hover:shadow-md"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
              <div className="w-12 h-12 rounded-xl flex items-center justify-center"
                style={{ background: 'var(--color-primary)' + '18' }}>
                <Sparkles size={22} style={{ color: 'var(--color-primary)' }} />
              </div>
              <div className="text-center">
                <div className="font-medium text-sm">Auto (AI-assisted)</div>
                <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Chat with Agent Builder to create your agent
                </div>
              </div>
            </button>
          </div>
          <button
            onClick={() => setShowCreateDialog(false)}
            className="w-full mt-4 py-2 rounded-lg text-sm border cursor-pointer"
            style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
            Cancel
          </button>
        </div>
      </div>
    )}
  </>
  );
}
