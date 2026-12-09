import { useCallback, useEffect, useState } from 'react';
import { Archive, Check, Copy, Loader2, ShieldAlert, Terminal, Trash2, UserPlus, Users } from 'lucide-react';
import {
  knowledgeApi,
  type KnowledgeBaseView,
  type KnowledgeMemberView,
  type KnowledgeVisibility,
} from '../../api/knowledge';

interface Props {
  base: KnowledgeBaseView;
  canAdmin: boolean;
  isOwnerOrPlatformAdmin: boolean;
  onBaseUpdated: (updated: KnowledgeBaseView) => void;
  onBaseDeleted: () => void;
}

export default function KnowledgeSettingsPanel({
  base,
  canAdmin,
  isOwnerOrPlatformAdmin,
  onBaseUpdated,
  onBaseDeleted,
}: Props) {
  const [name, setName] = useState(base.name);
  const [description, setDescription] = useState(base.description || '');
  const [visibility, setVisibility] = useState<KnowledgeVisibility>(base.visibility);
  const [allowCliAccess, setAllowCliAccess] = useState(base.allow_cli_access);
  const [defaultStaleDays, setDefaultStaleDays] = useState(base.default_stale_days ? String(base.default_stale_days) : '');
  const [pinnedBudget, setPinnedBudget] = useState(String(base.pinned_budget));
  const [saving, setSaving] = useState(false);
  const [savedMsg, setSavedMsg] = useState('');
  const [error, setError] = useState('');

  const [members, setMembers] = useState<KnowledgeMemberView[]>([]);
  const [membersLoading, setMembersLoading] = useState(false);
  const [newUserId, setNewUserId] = useState('');
  const [newRole, setNewRole] = useState<'VIEWER' | 'EDITOR' | 'ADMIN'>('EDITOR');
  const [memberBusy, setMemberBusy] = useState(false);

  const [transferUserId, setTransferUserId] = useState('');
  const [deleteConfirmName, setDeleteConfirmName] = useState('');
  const [copiedCmd, setCopiedCmd] = useState(false);

  useEffect(() => {
    setName(base.name);
    setDescription(base.description || '');
    setVisibility(base.visibility);
    setAllowCliAccess(base.allow_cli_access);
    setDefaultStaleDays(base.default_stale_days ? String(base.default_stale_days) : '');
    setPinnedBudget(String(base.pinned_budget));
  }, [base]);

  const loadMembers = useCallback(() => {
    if (!canAdmin) return;
    setMembersLoading(true);
    knowledgeApi.listMembers(base.id)
      .then(res => setMembers(res.members || []))
      .catch(() => {})
      .finally(() => setMembersLoading(false));
  }, [base.id, canAdmin]);

  useEffect(() => {
    loadMembers();
  }, [loadMembers]);

  const isArchived = base.status === 'ARCHIVED';
  const quotedName = JSON.stringify(base.name);
  const syncSnippet = [
    `# Sync a local/Git directory into read-only EXTERNAL mirrors`,
    `core-ai-cli knowledge sync ${quotedName} ./docs --prefix /docs/ --dry-run`,
    `core-ai-cli knowledge sync ${quotedName} ./docs --prefix /docs/`,
  ].join('\n');

  const handleCopyCli = () => {
    navigator.clipboard.writeText(syncSnippet);
    setCopiedCmd(true);
    setTimeout(() => setCopiedCmd(false), 1800);
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setError('');
    setSavedMsg('');
    try {
      const updated = await knowledgeApi.updateBase(base.id, {
        name: name.trim(),
        description: description.trim(),
        visibility,
        allow_cli_access: allowCliAccess,
        pinned_budget: Number(pinnedBudget) || base.pinned_budget,
        default_stale_days: defaultStaleDays.trim() ? Number(defaultStaleDays) : undefined,
      });
      onBaseUpdated(updated);
      setSavedMsg('Saved');
      setTimeout(() => setSavedMsg(''), 2000);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to update space settings');
    } finally {
      setSaving(false);
    }
  };

  const handleAddMember = async (e: React.FormEvent) => {
    e.preventDefault();
    const uid = newUserId.trim();
    if (!uid) return;
    setMemberBusy(true);
    setError('');
    try {
      await knowledgeApi.putMember(base.id, uid, newRole);
      setNewUserId('');
      loadMembers();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to add member');
    } finally {
      setMemberBusy(false);
    }
  };

  const handleRoleChange = async (userId: string, role: 'VIEWER' | 'EDITOR' | 'ADMIN') => {
    setError('');
    try {
      await knowledgeApi.putMember(base.id, userId, role);
      loadMembers();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to update member role');
    }
  };

  const handleRemoveMember = async (userId: string) => {
    setError('');
    try {
      await knowledgeApi.deleteMember(base.id, userId);
      loadMembers();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to remove member');
    }
  };

  const handleTransferOwner = async () => {
    const uid = transferUserId.trim();
    if (!uid) return;
    if (!window.confirm(`Transfer ownership of "${base.name}" to ${uid}?`)) return;
    setError('');
    try {
      const updated = await knowledgeApi.transferOwner(base.id, uid);
      setTransferUserId('');
      onBaseUpdated(updated);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to transfer ownership');
    }
  };

  const handleArchive = async () => {
    if (!window.confirm(`Archive "${base.name}"? Documents become read-only and hidden from regular members.`)) return;
    setError('');
    try {
      const updated = await knowledgeApi.archiveBase(base.id);
      onBaseUpdated(updated);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to archive space');
    }
  };

  const handleHardDelete = async () => {
    if (deleteConfirmName !== base.name) return;
    setError('');
    try {
      await knowledgeApi.deleteBase(base.id);
      onBaseDeleted();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to permanently delete space');
    }
  };

  return (
    <div className="p-6 max-w-5xl mx-auto space-y-5 text-sm">
      {error && (
        <div className="p-3 rounded-xl border text-xs"
          style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
          {error}
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        {/* General Settings */}
        <form onSubmit={handleSave} className="p-5 rounded-xl border space-y-4"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="flex items-center justify-between">
            <h3 className="font-semibold">Space Configuration</h3>
            {savedMsg && <span className="text-xs font-medium" style={{ color: 'var(--color-success)' }}>{savedMsg}</span>}
          </div>

          <div>
            <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Name</label>
            <input
              disabled={!canAdmin || isArchived}
              value={name}
              onChange={e => setName(e.target.value)}
              className="w-full px-3 py-2 rounded-lg border text-sm outline-none disabled:opacity-60"
              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
            />
          </div>

          <div>
            <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Description</label>
            <textarea
              rows={2}
              disabled={!canAdmin || isArchived}
              value={description}
              onChange={e => setDescription(e.target.value)}
              className="w-full px-3 py-2 rounded-lg border text-sm outline-none resize-none disabled:opacity-60"
              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
            />
          </div>

          <div className="grid grid-cols-2 gap-3">
            <div>
              <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Visibility</label>
              <select
                disabled={!canAdmin || isArchived}
                value={visibility}
                onChange={e => setVisibility(e.target.value as KnowledgeVisibility)}
                className="w-full px-3 py-2 rounded-lg border text-sm outline-none disabled:opacity-60"
                style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
              >
                <option value="PRIVATE">PRIVATE</option>
                <option value="PUBLIC">PUBLIC</option>
              </select>
            </div>
            <div>
              <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Default Stale Days</label>
              <input
                type="number"
                min={1}
                max={3650}
                disabled={!canAdmin || isArchived}
                value={defaultStaleDays}
                onChange={e => setDefaultStaleDays(e.target.value)}
                placeholder="Never"
                className="w-full px-3 py-2 rounded-lg border text-sm outline-none disabled:opacity-60"
                style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
              />
            </div>
          </div>

          <div className="grid grid-cols-2 gap-3 items-center">
            <label className="flex items-start gap-2 text-xs cursor-pointer">
              <input
                type="checkbox"
                disabled={!canAdmin || isArchived}
                checked={allowCliAccess}
                onChange={e => setAllowCliAccess(e.target.checked)}
                className="mt-0.5"
              />
              <span>
                <span className="font-medium block">Allow core-ai-cli access</span>
                <span style={{ color: 'var(--color-text-secondary)' }}>Enables local PC CLI sync &amp; read.</span>
              </span>
            </label>
            <div>
              <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Pinned Budget (chars)</label>
              <input
                type="number"
                min={100}
                max={50000}
                disabled={!canAdmin || isArchived}
                value={pinnedBudget}
                onChange={e => setPinnedBudget(e.target.value)}
                className="w-full px-3 py-2 rounded-lg border text-sm outline-none disabled:opacity-60"
                style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
              />
            </div>
          </div>

          {canAdmin && !isArchived && (
            <div className="pt-1 flex justify-end">
              <button
                type="submit"
                disabled={saving}
                className="inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-60"
                style={{ background: 'var(--color-primary)' }}
              >
                {saving && <Loader2 size={13} className="animate-spin" />}
                Save Settings
              </button>
            </div>
          )}
        </form>

        {/* CLI & Git Sync + Members */}
        <div className="space-y-4">
          <div className="p-5 rounded-xl border space-y-3"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <div className="flex items-center justify-between">
              <h3 className="font-semibold flex items-center gap-1.5">
                <Terminal size={15} style={{ color: 'var(--color-primary)' }} />
                Git Sync &amp; core-ai-cli
              </h3>
              <button
                type="button"
                onClick={handleCopyCli}
                className="inline-flex items-center gap-1 px-2 py-1 rounded-md border text-xs cursor-pointer"
                style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
              >
                {copiedCmd ? <><Check size={12} /> Copied</> : <><Copy size={12} /> Copy</>}
              </button>
            </div>
            <pre className="p-3 rounded-lg border text-[11px] font-mono overflow-x-auto leading-5"
              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
              {syncSnippet}
            </pre>
            <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              {base.allow_cli_access
                ? 'CLI access is enabled for authorized members.'
                : 'CLI access is currently disabled for this space. Enable it on the left to allow local PC CLI / CI access.'}
            </div>
          </div>

          <div className="p-5 rounded-xl border space-y-3"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-semibold flex items-center gap-1.5">
              <Users size={15} style={{ color: 'var(--color-primary)' }} />
              Members &amp; Roles
            </h3>
            <div className="text-xs flex items-center justify-between py-1.5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <span className="font-mono">{base.owner_user_id}</span>
              <span className="px-2 py-0.5 rounded-full text-[11px] font-medium"
                style={{ background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }}>
                OWNER
              </span>
            </div>

            {canAdmin ? (
              <>
                {membersLoading ? (
                  <div className="text-xs py-2" style={{ color: 'var(--color-text-secondary)' }}>Loading members...</div>
                ) : members.length === 0 ? (
                  <div className="text-xs py-1" style={{ color: 'var(--color-text-muted)' }}>No additional members yet.</div>
                ) : (
                  <div className="divide-y text-xs" style={{ borderColor: 'var(--color-border)' }}>
                    {members.map(m => (
                      <div key={m.user_id} className="py-2 flex items-center justify-between gap-2">
                        <span className="font-mono truncate">{m.user_id}</span>
                        <div className="flex items-center gap-1.5 shrink-0">
                          <select
                            disabled={isArchived}
                            value={m.role}
                            onChange={e => handleRoleChange(m.user_id, e.target.value as 'VIEWER' | 'EDITOR' | 'ADMIN')}
                            className="px-2 py-1 rounded border text-xs outline-none"
                            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                          >
                            <option value="VIEWER">VIEWER</option>
                            <option value="EDITOR">EDITOR</option>
                            <option value="ADMIN">ADMIN</option>
                          </select>
                          {!isArchived && (
                            <button
                              type="button"
                              onClick={() => handleRemoveMember(m.user_id)}
                              className="p-1 rounded hover:opacity-80 cursor-pointer"
                              style={{ color: 'var(--color-text-muted)' }}
                              title="Remove member"
                            >
                              <Trash2 size={13} />
                            </button>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                )}

                {!isArchived && (
                  <form onSubmit={handleAddMember} className="flex gap-2 pt-1">
                    <input
                      value={newUserId}
                      onChange={e => setNewUserId(e.target.value)}
                      placeholder="User ID..."
                      className="flex-1 px-2.5 py-1.5 rounded-lg border text-xs outline-none"
                      style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                    />
                    <select
                      value={newRole}
                      onChange={e => setNewRole(e.target.value as 'VIEWER' | 'EDITOR' | 'ADMIN')}
                      className="px-2 py-1.5 rounded-lg border text-xs outline-none"
                      style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                    >
                      <option value="VIEWER">VIEWER</option>
                      <option value="EDITOR">EDITOR</option>
                      <option value="ADMIN">ADMIN</option>
                    </select>
                    <button
                      type="submit"
                      disabled={memberBusy || !newUserId.trim()}
                      className="inline-flex items-center gap-1 px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-60"
                      style={{ background: 'var(--color-primary)' }}
                    >
                      <UserPlus size={13} /> Add
                    </button>
                  </form>
                )}
              </>
            ) : (
              <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                Only space Owners and Admins can manage members.
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Ownership Transfer & Danger Zone */}
      {isOwnerOrPlatformAdmin && (
        <div className="p-5 rounded-xl border space-y-4"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-error)' }}>
          <h3 className="font-semibold flex items-center gap-1.5 text-sm" style={{ color: 'var(--color-error)' }}>
            <ShieldAlert size={16} /> Danger Zone
          </h3>

          {!isArchived && (
            <div className="flex flex-wrap items-center justify-between gap-3 text-xs pb-3 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <div>
                <div className="font-medium">Transfer Ownership</div>
                <div style={{ color: 'var(--color-text-secondary)' }}>Hand over space ownership to another internal user ID.</div>
              </div>
              <div className="flex items-center gap-2">
                <input
                  value={transferUserId}
                  onChange={e => setTransferUserId(e.target.value)}
                  placeholder="New owner user_id"
                  className="px-2.5 py-1.5 rounded-lg border text-xs outline-none w-44"
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <button
                  type="button"
                  disabled={!transferUserId.trim()}
                  onClick={handleTransferOwner}
                  className="px-3 py-1.5 rounded-lg border text-xs cursor-pointer disabled:opacity-50"
                  style={{ borderColor: 'var(--color-border)' }}
                >
                  Transfer
                </button>
              </div>
            </div>
          )}

          {!isArchived ? (
            <div className="flex flex-wrap items-center justify-between gap-3 text-xs">
              <div>
                <div className="font-medium">Archive Space</div>
                <div style={{ color: 'var(--color-text-secondary)' }}>
                  Hides space from regular members and blocks edits. Required before permanent deletion.
                </div>
              </div>
              <button
                type="button"
                onClick={handleArchive}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border text-xs cursor-pointer"
                style={{ borderColor: 'var(--color-error)', color: 'var(--color-error)' }}
              >
                <Archive size={13} /> Archive Space
              </button>
            </div>
          ) : (
            <div className="flex flex-wrap items-center justify-between gap-3 text-xs">
              <div>
                <div className="font-medium" style={{ color: 'var(--color-error)' }}>Permanently Delete Space</div>
                <div style={{ color: 'var(--color-text-secondary)' }}>
                  Irreversibly deletes all documents, revisions, sections, proposals, and search logs. Type <strong>{base.name}</strong> to confirm.
                </div>
              </div>
              <div className="flex items-center gap-2">
                <input
                  value={deleteConfirmName}
                  onChange={e => setDeleteConfirmName(e.target.value)}
                  placeholder={base.name}
                  className="px-2.5 py-1.5 rounded-lg border text-xs outline-none w-48"
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <button
                  type="button"
                  disabled={deleteConfirmName !== base.name}
                  onClick={handleHardDelete}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-40"
                  style={{ background: 'var(--color-error)' }}
                >
                  <Trash2 size={13} /> Delete Forever
                </button>
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
