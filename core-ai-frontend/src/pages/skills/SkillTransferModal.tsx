import { useEffect, useState } from 'react';
import { ArrowRightLeft, Plus, X } from 'lucide-react';
import { api, ApiRequestError, type SkillDefinition, type SkillNamespace, type TransferSkillNamespaceResponse } from '../../api/client';

interface Props {
  skill: SkillDefinition;
  onClose: () => void;
  onTransferred: (result: TransferSkillNamespaceResponse) => void;
}

export default function SkillTransferModal({ skill, onClose, onTransferred }: Props) {
  const [namespaces, setNamespaces] = useState<SkillNamespace[]>([]);
  const [loadingNamespaces, setLoadingNamespaces] = useState(true);
  const [targetNamespace, setTargetNamespace] = useState('');
  const [reason, setReason] = useState('');
  const [createAlias, setCreateAlias] = useState(true);
  const [showCreate, setShowCreate] = useState(false);
  const [newName, setNewName] = useState('');
  const [newDescription, setNewDescription] = useState('');
  const [creating, setCreating] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [errorMessage, setErrorMessage] = useState('');

  useEffect(() => {
    let active = true;
    api.skills.listNamespaces()
      .then(res => {
        if (active) setNamespaces(res.namespaces || []);
      })
      .catch(err => {
        if (active) setErrorMessage(err instanceof Error ? err.message : 'Failed to load namespaces');
      })
      .finally(() => {
        if (active) setLoadingNamespaces(false);
      });
    return () => { active = false; };
  }, []);

  const handleCreateNamespace = async () => {
    setErrorMessage('');
    const name = newName.trim();
    if (!name) {
      setErrorMessage('Namespace name is required.');
      return;
    }
    setCreating(true);
    try {
      const created = await api.skills.createNamespace({
        name,
        description: newDescription.trim() || undefined,
      });
      setNamespaces(prev => [...prev.filter(item => item.name !== created.name), created].sort((a, b) => a.name.localeCompare(b.name)));
      setTargetNamespace(created.name);
      setNewName('');
      setNewDescription('');
      setShowCreate(false);
    } catch (err) {
      setErrorMessage(err instanceof Error ? err.message : 'Failed to create namespace');
    } finally {
      setCreating(false);
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setErrorMessage('');
    if (!targetNamespace) {
      setErrorMessage('Choose a target namespace.');
      return;
    }
    if (targetNamespace === skill.namespace) {
      setErrorMessage('The skill is already in this namespace.');
      return;
    }
    setSubmitting(true);
    try {
      const result = await api.skills.transferNamespace(skill.id, {
        target_namespace: targetNamespace,
        reason: reason.trim() || undefined,
        create_alias: createAlias,
        expected_revision: skill.revision,
      });
      onTransferred(result);
      onClose();
    } catch (err) {
      if (err instanceof ApiRequestError && err.errorCode === 'SKILL_STALE_REVISION') {
        setErrorMessage('This skill changed since it was loaded. Close and reopen the page, then retry.');
      } else {
        setErrorMessage(err instanceof Error ? err.message : 'Failed to transfer skill');
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center p-4"
      style={{ background: 'rgba(0,0,0,0.6)' }}
      role="dialog"
      aria-modal="true"
      aria-label="Transfer Skill Namespace"
    >
      <div
        className="w-full max-w-lg rounded-xl border p-5"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
      >
        <div className="flex items-center justify-between mb-4">
          <div className="flex items-center gap-2">
            <ArrowRightLeft size={18} style={{ color: 'var(--color-primary)' }} />
            <h2 className="text-base font-semibold">Transfer Namespace</h2>
          </div>
          <button onClick={onClose} className="p-1 rounded cursor-pointer" aria-label="Close modal">
            <X size={16} />
          </button>
        </div>

        <p className="text-xs mb-4" style={{ color: 'var(--color-text-secondary)' }}>
          Skill: <span className="font-mono">{skill.qualified_name}</span>
        </p>

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label htmlFor="target-namespace-select" className="block text-xs font-medium mb-1">
              Target Namespace
            </label>
            <select
              id="target-namespace-select"
              value={targetNamespace}
              onChange={e => {
                setTargetNamespace(e.target.value);
                setErrorMessage('');
              }}
              disabled={loadingNamespaces}
              className="w-full px-3 py-2 rounded-lg border text-sm"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
            >
              <option value="">{loadingNamespaces ? 'Loading namespaces...' : 'Select a shared namespace'}</option>
              {namespaces.map(ns => (
                <option key={ns.name} value={ns.name} disabled={ns.name === skill.namespace}>
                  {ns.name}{ns.description ? ` — ${ns.description}` : ''}
                </option>
              ))}
            </select>
            <button
              type="button"
              onClick={() => setShowCreate(prev => !prev)}
              className="mt-2 flex items-center gap-1 text-xs cursor-pointer"
              style={{ color: 'var(--color-primary)' }}
            >
              <Plus size={12} /> Create a new namespace
            </button>
          </div>

          {showCreate && (
            <div className="p-3 rounded-lg border space-y-2" style={{ borderColor: 'var(--color-border)' }}>
              <input
                aria-label="New namespace name"
                value={newName}
                onChange={e => setNewName(e.target.value)}
                placeholder="team-name (lowercase letters, digits, . _ -)"
                className="w-full px-3 py-2 rounded-lg border text-sm"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
              />
              <input
                aria-label="New namespace description"
                value={newDescription}
                onChange={e => setNewDescription(e.target.value)}
                placeholder="Optional description"
                className="w-full px-3 py-2 rounded-lg border text-sm"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
              />
              <button
                type="button"
                onClick={handleCreateNamespace}
                disabled={creating}
                className="px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-40"
                style={{ background: 'var(--color-primary)' }}
              >
                {creating ? 'Creating...' : 'Create namespace'}
              </button>
            </div>
          )}

          <div>
            <label htmlFor="namespace-transfer-reason" className="block text-xs font-medium mb-1">
              Reason (optional)
            </label>
            <textarea
              id="namespace-transfer-reason"
              rows={3}
              value={reason}
              onChange={e => setReason(e.target.value)}
              placeholder="Why is this skill being moved?"
              className="w-full px-3 py-2 rounded-lg border text-sm"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
            />
          </div>

          <label className="flex items-start gap-2 text-xs cursor-pointer">
            <input
              type="checkbox"
              checked={createAlias}
              onChange={e => setCreateAlias(e.target.checked)}
              className="mt-0.5"
            />
            <span>
              Keep the old qualified name as a redirect alias, so existing agents and links keep resolving to this skill.
            </span>
          </label>

          {errorMessage && (
            <div role="alert" className="text-xs p-2 rounded border"
              style={{ color: '#f87171', borderColor: '#ef4444', background: 'rgba(220,38,38,0.12)' }}>
              {errorMessage}
            </div>
          )}

          <div className="flex justify-end gap-2 pt-1">
            <button type="button" onClick={onClose}
              className="px-3 py-2 rounded-lg text-sm border cursor-pointer"
              style={{ borderColor: 'var(--color-border)' }}>
              Cancel
            </button>
            <button type="submit" disabled={submitting}
              className="px-3 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-40"
              style={{ background: 'var(--color-primary)' }}>
              {submitting ? 'Transferring...' : 'Transfer'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
