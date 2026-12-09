import { useCallback, useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Archive, BookOpen, Globe, Loader2, Lock, Plus, Search, Terminal, X } from 'lucide-react';
import {
  knowledgeApi,
  type CreateKnowledgeBaseRequest,
  type KnowledgeBaseView,
  type KnowledgeVisibility,
} from '../../api/knowledge';
import { usePermission } from '../../api/permissions';

function formatRelativeDate(iso?: string): string {
  if (!iso) return '-';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const diff = Date.now() - d.getTime();
  if (diff < 60_000) return 'just now';
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}m ago`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)}h ago`;
  return d.toLocaleDateString();
}

export default function KnowledgeSpacesPage() {
  const navigate = useNavigate();
  const canManage = usePermission('knowledge.manage');

  const [bases, setBases] = useState<KnowledgeBaseView[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [showArchived, setShowArchived] = useState(false);

  const [createOpen, setCreateOpen] = useState(false);
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [visibility, setVisibility] = useState<KnowledgeVisibility>('PRIVATE');
  const [allowCliAccess, setAllowCliAccess] = useState(false);
  const [defaultStaleDays, setDefaultStaleDays] = useState('');
  const [pinnedBudget, setPinnedBudget] = useState('4000');
  const [creating, setCreating] = useState(false);
  const [createError, setCreateError] = useState('');

  const load = useCallback(() => {
    setLoading(true);
    setError('');
    knowledgeApi.listBases()
      .then(res => setBases(res.bases || []))
      .catch(err => setError(err instanceof Error ? err.message : 'Failed to load knowledge spaces'))
      .finally(() => setLoading(false));
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return bases.filter(base => {
      if (!showArchived && base.status === 'ARCHIVED') return false;
      if (!q) return true;
      return base.name.toLowerCase().includes(q)
        || (base.description || '').toLowerCase().includes(q)
        || base.owner_user_id.toLowerCase().includes(q);
    });
  }, [bases, query, showArchived]);

  const publicBases = useMemo(() => filtered.filter(b => b.visibility === 'PUBLIC'), [filtered]);
  const privateBases = useMemo(() => filtered.filter(b => b.visibility !== 'PUBLIC'), [filtered]);
  const archivedCount = useMemo(() => bases.filter(b => b.status === 'ARCHIVED').length, [bases]);

  const handleVisibilityChange = (next: KnowledgeVisibility) => {
    setVisibility(next);
    setAllowCliAccess(next === 'PUBLIC');
  };

  const resetCreateForm = () => {
    setName('');
    setDescription('');
    setVisibility('PRIVATE');
    setAllowCliAccess(false);
    setDefaultStaleDays('');
    setPinnedBudget('4000');
    setCreateError('');
  };

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = name.trim();
    if (!trimmed) {
      setCreateError('Space name is required.');
      return;
    }
    const payload: CreateKnowledgeBaseRequest = {
      name: trimmed,
      description: description.trim() || undefined,
      visibility,
      allow_cli_access: allowCliAccess,
    };
    const parsedBudget = Number(pinnedBudget);
    if (pinnedBudget.trim() && Number.isFinite(parsedBudget) && parsedBudget > 0) {
      payload.pinned_budget = Math.floor(parsedBudget);
    }
    const parsedStale = Number(defaultStaleDays);
    if (defaultStaleDays.trim() && Number.isFinite(parsedStale) && parsedStale > 0) {
      payload.default_stale_days = Math.floor(parsedStale);
    }

    setCreating(true);
    setCreateError('');
    try {
      const created = await knowledgeApi.createBase(payload);
      setCreateOpen(false);
      resetCreateForm();
      navigate(`/knowledge/${encodeURIComponent(created.id)}`);
    } catch (err) {
      setCreateError(err instanceof Error ? err.message : 'Failed to create knowledge space');
    } finally {
      setCreating(false);
    }
  };

  const renderCard = (base: KnowledgeBaseView) => {
    const isArchived = base.status === 'ARCHIVED';
    return (
      <button
        key={base.id}
        type="button"
        onClick={() => navigate(`/knowledge/${encodeURIComponent(base.id)}`)}
        className="text-left p-4 rounded-xl border transition-colors cursor-pointer flex flex-col justify-between gap-3 hover:border-[var(--color-primary)]"
        style={{
          background: 'var(--color-bg-secondary)',
          borderColor: 'var(--color-border)',
          opacity: isArchived ? 0.7 : 1,
        }}
      >
        <div className="space-y-1.5">
          <div className="flex items-start justify-between gap-2">
            <div className="flex items-center gap-2 min-w-0">
              {base.visibility === 'PUBLIC'
                ? <Globe size={15} className="shrink-0" style={{ color: 'var(--color-primary)' }} />
                : <Lock size={15} className="shrink-0" style={{ color: 'var(--color-text-secondary)' }} />}
              <span className="font-semibold text-sm truncate" style={{ color: 'var(--color-text)' }}>
                {base.name}
              </span>
            </div>
            <div className="flex items-center gap-1 shrink-0">
              {isArchived && (
                <span className="px-2 py-0.5 rounded-full text-[11px] flex items-center gap-1"
                  style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                  <Archive size={11} /> Archived
                </span>
              )}
              {base.my_role && (
                <span className="px-2 py-0.5 rounded-full text-[11px] border"
                  style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                  {base.my_role}
                </span>
              )}
            </div>
          </div>
          <p className="text-xs line-clamp-2 min-h-[2rem]" style={{ color: 'var(--color-text-secondary)' }}>
            {base.description || 'No description'}
          </p>
        </div>

        <div className="flex items-center justify-between pt-2.5 border-t text-[11px]"
          style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-muted)' }}>
          <div className="flex items-center gap-2.5">
            {base.allow_cli_access && (
              <span className="inline-flex items-center gap-1" title="CLI access enabled">
                <Terminal size={12} /> CLI
              </span>
            )}
            {base.default_stale_days ? (
              <span>Verify every {base.default_stale_days}d</span>
            ) : (
              <span>{base.visibility === 'PUBLIC' ? 'All internal users' : 'Invited members'}</span>
            )}
          </div>
          <span>Updated {formatRelativeDate(base.updated_at)}</span>
        </div>
      </button>
    );
  };

  return (
    <div className="p-6 max-w-6xl mx-auto space-y-6">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold flex items-center gap-2">
            <BookOpen size={20} style={{ color: 'var(--color-primary)' }} />
            Knowledge
          </h1>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Business processes, Agent &amp; Skill usage handbooks, engineering docs, and brand truths.
          </p>
        </div>
        {canManage && (
          <button
            type="button"
            onClick={() => { resetCreateForm(); setCreateOpen(true); }}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg text-sm font-medium text-white cursor-pointer hover:opacity-90"
            style={{ background: 'var(--color-primary)' }}
          >
            <Plus size={16} /> New Space
          </button>
        )}
      </div>

      {/* Filter Bar */}
      <div className="flex flex-wrap items-center gap-3">
        <div className="flex-1 min-w-[240px] flex items-center gap-2 px-3 py-2 rounded-xl border"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <Search size={15} style={{ color: 'var(--color-text-muted)' }} />
          <input
            value={query}
            onChange={e => setQuery(e.target.value)}
            placeholder="Filter spaces by name, description, or owner..."
            className="flex-1 text-sm bg-transparent outline-none"
            style={{ color: 'var(--color-text)' }}
          />
          {query && (
            <button type="button" onClick={() => setQuery('')} className="cursor-pointer" style={{ color: 'var(--color-text-muted)' }}>
              <X size={14} />
            </button>
          )}
        </div>
        {archivedCount > 0 && (
          <label className="inline-flex items-center gap-2 text-xs cursor-pointer select-none px-3 py-2 rounded-lg border"
            style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)', background: 'var(--color-bg-secondary)' }}>
            <input type="checkbox" checked={showArchived} onChange={e => setShowArchived(e.target.checked)} />
            Show archived ({archivedCount})
          </label>
        )}
      </div>

      {/* Content */}
      {error && (
        <div className="p-3.5 rounded-xl border text-sm"
          style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
          {error}
        </div>
      )}

      {loading ? (
        <div className="py-16 flex items-center justify-center gap-2 text-sm" style={{ color: 'var(--color-text-secondary)' }}>
          <Loader2 size={16} className="animate-spin" /> Loading knowledge spaces...
        </div>
      ) : filtered.length === 0 ? (
        <div className="py-16 px-6 rounded-xl border text-center space-y-3"
          style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
          <BookOpen size={28} className="mx-auto opacity-50" style={{ color: 'var(--color-text-secondary)' }} />
          <div className="text-sm font-medium">
            {bases.length === 0 ? 'No knowledge spaces yet' : 'No spaces match your filter'}
          </div>
          <p className="text-xs max-w-md mx-auto" style={{ color: 'var(--color-text-secondary)' }}>
            {bases.length === 0
              ? 'Create a space to organize business processes, Agent/Skill usage handbooks, or Git-synced docs.'
              : 'Try a different search keyword or toggle archived spaces.'}
          </p>
          {bases.length === 0 && canManage && (
            <button
              type="button"
              onClick={() => { resetCreateForm(); setCreateOpen(true); }}
              className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
              style={{ background: 'var(--color-primary)' }}
            >
              <Plus size={15} /> Create First Space
            </button>
          )}
        </div>
      ) : (
        <div className="space-y-6">
          {publicBases.length > 0 && (
            <section className="space-y-2.5">
              <div className="text-xs font-medium uppercase tracking-wide" style={{ color: 'var(--color-text-secondary)' }}>
                Public Spaces ({publicBases.length})
              </div>
              <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3.5">
                {publicBases.map(renderCard)}
              </div>
            </section>
          )}

          {privateBases.length > 0 && (
            <section className="space-y-2.5">
              <div className="text-xs font-medium uppercase tracking-wide" style={{ color: 'var(--color-text-secondary)' }}>
                Private Spaces ({privateBases.length})
              </div>
              <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3.5">
                {privateBases.map(renderCard)}
              </div>
            </section>
          )}
        </div>
      )}

      {/* Create Space Modal */}
      {createOpen && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center p-4"
          style={{ background: 'rgba(0,0,0,0.5)' }}
          onClick={() => !creating && setCreateOpen(false)}
        >
          <form
            onSubmit={handleCreate}
            onClick={e => e.stopPropagation()}
            className="w-full max-w-lg rounded-2xl border shadow-2xl overflow-hidden"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
          >
            <div className="px-5 py-4 border-b flex items-center justify-between" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="text-base font-semibold">New Knowledge Space</h2>
              <button type="button" onClick={() => setCreateOpen(false)} className="p-1 rounded-lg cursor-pointer" style={{ color: 'var(--color-text-secondary)' }}>
                <X size={18} />
              </button>
            </div>

            <div className="p-5 space-y-4 text-sm">
              {createError && (
                <div className="p-2.5 rounded-lg text-xs border"
                  style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
                  {createError}
                </div>
              )}

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Name *
                </label>
                <input
                  required
                  value={name}
                  onChange={e => setName(e.target.value)}
                  placeholder="e.g. Biz Processes, Platform Guide, Client · Acme"
                  className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Description
                </label>
                <textarea
                  rows={2}
                  value={description}
                  onChange={e => setDescription(e.target.value)}
                  placeholder="What belongs in this space?"
                  className="w-full px-3 py-2 rounded-lg border text-sm outline-none resize-none"
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </div>

              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Visibility
                  </label>
                  <select
                    value={visibility}
                    onChange={e => handleVisibilityChange(e.target.value as KnowledgeVisibility)}
                    className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                    style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                  >
                    <option value="PRIVATE">Private (invited members)</option>
                    <option value="PUBLIC">Public (all internal users)</option>
                  </select>
                </div>
                <div>
                  <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Default Verification Cycle (days)
                  </label>
                  <input
                    type="number"
                    min={1}
                    max={3650}
                    value={defaultStaleDays}
                    onChange={e => setDefaultStaleDays(e.target.value)}
                    placeholder="Optional (e.g. 90)"
                    className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                    style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                  />
                </div>
              </div>

              <div className="grid grid-cols-2 gap-3 items-center">
                <label className="flex items-start gap-2 text-xs cursor-pointer">
                  <input
                    type="checkbox"
                    checked={allowCliAccess}
                    onChange={e => setAllowCliAccess(e.target.checked)}
                    className="mt-0.5"
                  />
                  <span>
                    <span className="font-medium block" style={{ color: 'var(--color-text)' }}>Allow core-ai-cli access</span>
                    <span style={{ color: 'var(--color-text-secondary)' }}>Keep off for sensitive client data.</span>
                  </span>
                </label>
                <div>
                  <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Pinned Budget (chars)
                  </label>
                  <input
                    type="number"
                    min={100}
                    max={50000}
                    value={pinnedBudget}
                    onChange={e => setPinnedBudget(e.target.value)}
                    className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                    style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                  />
                </div>
              </div>
            </div>

            <div className="px-5 py-3.5 border-t flex justify-end gap-2" style={{ borderColor: 'var(--color-border)' }}>
              <button
                type="button"
                disabled={creating}
                onClick={() => setCreateOpen(false)}
                className="px-3.5 py-2 rounded-lg border text-sm cursor-pointer"
                style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={creating}
                className="inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-60"
                style={{ background: 'var(--color-primary)' }}
              >
                {creating && <Loader2 size={14} className="animate-spin" />}
                Create Space
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}
