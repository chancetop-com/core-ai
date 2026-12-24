import { useEffect, useState, useRef } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { ArrowLeft, Save, Sparkles, FileText, FolderOpen, Plus, Trash2, Upload, X, ChevronRight, ChevronDown, RefreshCw, Download, ShieldCheck, Shield, Activity } from 'lucide-react';
import { api, ApiRequestError, type SkillDefinition } from '../../api/client';
import { useAuth } from '../../api/auth';
import { ApiError as QualityApiError, skillQualityApi, type QualityReport } from '../../api/quality';
import JSZip from 'jszip';
import CodeMirrorEditor from '../../components/CodeMirrorEditor';
import QualityReportPanel from '../agents/QualityReportPanel';
import { parseFrontmatter, buildSkillMdContent, type FrontmatterKey } from './skillFrontmatter';
import SkillHealthPanel from './SkillHealthPanel';
import SkillTierBadge from './SkillTierBadge';
import SkillTierModal from './SkillTierModal';

interface SkillFile {
  path: string;
  content?: string;
  kind?: 'text' | 'blob';
  size?: number;
}

const SKILL_MD = 'SKILL.md';
const MAX_REQUEST_BYTES = 10_000_000;

function formatSize(size?: number): string {
  if (!size) return 'unknown size';
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${(size / (1024 * 1024)).toFixed(1)} MB`;
}

function formatMegabytes(bytes: number): string {
  return `${(bytes / 1_000_000).toFixed(1)} MB`;
}

function utf8Bytes(value: string): number {
  return new TextEncoder().encode(value).length;
}

function groupResources(resources: SkillFile[]): { folders: Array<{ name: string; files: SkillFile[] }>; rootFiles: SkillFile[] } {
  const byFolder = new Map<string, SkillFile[]>();
  const rootFiles: SkillFile[] = [];
  for (const r of resources) {
    const slash = r.path.indexOf('/');
    if (slash < 0) {
      rootFiles.push(r);
    } else {
      const folder = r.path.slice(0, slash);
      const list = byFolder.get(folder) ?? [];
      list.push(r);
      byFolder.set(folder, list);
    }
  }
  const folders = Array.from(byFolder.entries())
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([name, files]) => ({ name, files }));
  rootFiles.sort((a, b) => a.path.localeCompare(b.path));
  return { folders, rootFiles };
}

export default function SkillEditor() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const { user } = useAuth();
  const isAdmin = user?.role === 'admin';
  const [skillRecord, setSkillRecord] = useState<SkillDefinition | null>(null);
  const [showTierModal, setShowTierModal] = useState(false);
  const [activeTab, setActiveTab] = useState<'editor' | 'health'>('editor');

  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [checking, setChecking] = useState(false);
  const [saveError, setSaveError] = useState('');
  const [saveReport, setSaveReport] = useState<QualityReport | null>(null);
  const [reportNote, setReportNote] = useState('');

  const [name, setName] = useState('');
  const [namespace, setNamespace] = useState('');
  const [sourceType, setSourceType] = useState<'UPLOAD' | 'REPO'>('UPLOAD');
  const [description, setDescription] = useState('');
  const [allowedTools, setAllowedTools] = useState<string[]>([]);
  const [newTool, setNewTool] = useState('');
  const [uiEvents, setUiEvents] = useState<string[]>([]);
  const [newUiEvent, setNewUiEvent] = useState('');
  const [version, setVersion] = useState('');

  const [skillBody, setSkillBody] = useState('');
  const [resources, setResources] = useState<SkillFile[]>([]);
  const [selectedFile, setSelectedFile] = useState<string>(SKILL_MD);

  const [expandedFolders, setExpandedFolders] = useState<Record<string, boolean>>({});

  const [showNewFile, setShowNewFile] = useState(false);
  const [newFileName, setNewFileName] = useState('');
  const [newFileDir, setNewFileDir] = useState<string>('scripts');

  const uploadRef = useRef<HTMLInputElement>(null);
  const parsedRef = useRef<{ keys: FrontmatterKey[] } | null>(null);
  const originalTextsRef = useRef<Map<string, string>>(new Map());

  useEffect(() => {
    if (!id) return;
    setActiveTab('editor');
    setLoading(true);
    Promise.all([api.skills.get(id), api.skills.download(id)])
      .then(([skill, downloaded]) => {
        setSkillRecord(skill);
        setNamespace(skill.namespace);
        setSourceType(skill.source_type);
        setVersion(skill.version || '');

        const parsed = parseFrontmatter(downloaded.content);
        parsedRef.current = parsed;
        const fm: Record<string, string> = {};
        for (const item of parsed.keys) fm[item.key] = item.value;
        setName(fm.name || skill.name);
        setDescription(fm.description || skill.description || '');
        const tools = fm['allowed-tools'];
        if (tools) {
          setAllowedTools(tools.split(/\s+/).filter(Boolean));
        } else {
          setAllowedTools(skill.allowed_tools || []);
        }
        const events = fm['ui-events'];
        if (events) {
          setUiEvents(events.split(/\s+/).filter(Boolean));
        } else {
          setUiEvents(skill.ui_events || []);
        }
        setSkillBody(parsed.body);
        setResources(downloaded.resources || []);
        const originals = new Map<string, string>();
        for (const r of downloaded.resources || []) {
          if (r.content != null) originals.set(r.path, r.content);
        }
        originalTextsRef.current = originals;
      })
      .catch(console.error)
      .finally(() => setLoading(false));
  }, [id]);

  const { folders, rootFiles } = groupResources(resources);
  const toggleFolder = (name: string) =>
    setExpandedFolders(prev => ({ ...prev, [name]: prev[name] === false }));
  const isFolderExpanded = (name: string) => expandedFolders[name] !== false;

  const selectedContent = selectedFile === SKILL_MD
    ? skillBody
    : resources.find(r => r.path === selectedFile)?.content || '';
  const selectedResource = resources.find(r => r.path === selectedFile);
  const selectedIsBlob = selectedResource?.kind === 'blob';

  const handleContentChange = (value: string) => {
    if (selectedFile === SKILL_MD) {
      setSkillBody(value);
    } else {
      setResources(prev => prev.map(r => r.path === selectedFile ? { ...r, content: value } : r));
    }
  };

  const buildDraft = () => {
    const fullContent = buildSkillMdContent(parsedRef.current?.keys ?? [], { name, description, allowedTools, uiEvents, version }, skillBody);

    // stored binaries and untouched text files are kept server-side instead of being re-sent;
    // only changed or new files travel in the request body
    const resourcePayload = resources.map(r => {
      if (r.kind === 'blob') return { path: r.path, keep: true };
      const original = originalTextsRef.current.get(r.path);
      if (original !== undefined && original === (r.content ?? '')) return { path: r.path, keep: true };
      return { path: r.path, content: r.content ?? '' };
    });

    const payload = {
      description,
      content: fullContent,
      allowed_tools: allowedTools.length > 0 ? allowedTools : [],
      resources: resourcePayload,
    };
    const bodyBytes = utf8Bytes(JSON.stringify(payload));
    if (bodyBytes > MAX_REQUEST_BYTES) {
      throw new Error(`This request is ${formatMegabytes(bodyBytes)} — over the 10 MB request limit (the server would reject it with a 400). Reduce the modified files and retry.`);
    }
    return payload;
  };

  const handleSave = async () => {
    if (!id) return;
    setSaving(true);
    setSaveError('');
    setSaveReport(null);
    try {
      await api.skills.update(id, buildDraft());

      const saved = new Map<string, string>();
      for (const r of resources) {
        if (r.kind !== 'blob') saved.set(r.path, r.content ?? '');
      }
      originalTextsRef.current = saved;
    } catch (e) {
      if (e instanceof ApiRequestError && e.qualityReport) {
        setReportNote('');
        setSaveReport(e.qualityReport);
      } else {
        setSaveError(e instanceof Error ? e.message : 'Save failed');
      }
    } finally {
      setSaving(false);
    }
  };

  const handleCheck = async () => {
    if (!id) return;
    setChecking(true);
    setSaveError('');
    setSaveReport(null);
    try {
      const report = await skillQualityApi.check(id, buildDraft());
      setReportNote('precheck — nothing saved');
      setSaveReport(report);
    } catch (e) {
      if (e instanceof QualityApiError && e.qualityReport) {
        setReportNote('precheck — nothing saved');
        setSaveReport(e.qualityReport);
      } else {
        setSaveError(e instanceof Error ? e.message : 'Quality check failed');
      }
    } finally {
      setChecking(false);
    }
  };

  const handleAddTool = () => {
    const t = newTool.trim();
    if (t && !allowedTools.includes(t)) {
      setAllowedTools([...allowedTools, t]);
    }
    setNewTool('');
  };

  const handleAddUiEvent = () => {
    const event = newUiEvent.trim();
    if (event && !uiEvents.includes(event)) {
      setUiEvents([...uiEvents, event]);
    }
    setNewUiEvent('');
  };

  const handleNewFile = () => {
    const fname = newFileName.trim();
    if (!fname) return;
    const dir = newFileDir.trim().replace(/^\/+|\/+$/g, '');
    const path = dir ? `${dir}/${fname}` : fname;
    if (resources.some(r => r.path === path)) {
      alert(`File "${path}" already exists`);
      return;
    }
    setResources([...resources, { path, content: '' }]);
    setSelectedFile(path);
    setShowNewFile(false);
    setNewFileName('');
  };

  const handleUploadFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      const content = reader.result as string;
      if (content.includes('\uFFFD')) {
        alert('This looks like a binary file, which cannot be edited in the browser. Add it with "core-ai-cli skill push" instead.');
        return;
      }
      const dir = newFileDir.trim().replace(/^\/+|\/+$/g, '');
      const path = dir ? `${dir}/${file.name}` : file.name;
      if (resources.some(r => r.path === path)) {
        if (!confirm(`File "${path}" already exists. Overwrite?`)) return;
        setResources(prev => prev.map(r => r.path === path ? { ...r, content } : r));
      } else {
        setResources(prev => [...prev, { path, content }]);
      }
      setSelectedFile(path);
    };
    reader.readAsText(file);
    e.target.value = '';
  };

  const handleDeleteFile = (path: string) => {
    if (!confirm(`Delete "${path}"?`)) return;
    setResources(prev => prev.filter(r => r.path !== path));
    if (selectedFile === path) setSelectedFile(SKILL_MD);
  };

  const handleDelete = async () => {
    if (!id || !confirm('Delete this skill?')) return;
    await api.skills.delete(id);
    navigate('/skills');
  };

  const handleSync = async () => {
    if (!id) return;
    await api.skills.sync(id);
    window.location.reload();
  };

  const handleExport = async () => {
    const fullContent = buildSkillMdContent(parsedRef.current?.keys ?? [], { name, description, allowedTools, uiEvents, version }, skillBody);

    const blobCount = resources.filter(r => r.kind === 'blob').length;
    if (blobCount > 0) {
      alert(`${blobCount} binary or large file(s) are not included in the export. Use "core-ai-cli skill pull" to get the full skill.`);
    }

    const zip = new JSZip();
    const folder = zip.folder(name) !;
    folder.file('SKILL.md', fullContent);
    for (const r of resources) {
      if (r.kind === 'blob') continue;
      folder.file(r.path, r.content ?? '');
    }
    const blob = await zip.generateAsync({ type: 'blob' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `${name.replace(/\s+/g, '-').toLowerCase()}.zip`;
    link.click();
    URL.revokeObjectURL(url);
  };

  const inputStyle = {
    background: 'var(--color-bg-tertiary)',
    borderColor: 'var(--color-border)',
    color: 'var(--color-text)',
  };

  if (loading) return <div className="p-6" style={{ color: 'var(--color-text-secondary)' }}>Loading...</div>;

  return (
    <div className="p-6 h-full flex flex-col" style={{ maxHeight: 'calc(100vh - 2rem)' }}>
      {showTierModal && skillRecord && (
        <SkillTierModal
          skill={skillRecord}
          onClose={() => setShowTierModal(false)}
          onUpdated={updated => setSkillRecord(updated)}
        />
      )}
      {/* Header */}
      <div className="flex items-center justify-between mb-4">
        <div className="flex items-center gap-3">
          <button onClick={() => navigate('/skills')}
            className="flex items-center gap-1 text-sm cursor-pointer"
            style={{ color: 'var(--color-primary)' }}>
            <ArrowLeft size={16} /> Back to Skills
          </button>
          <Sparkles size={20} style={{ color: 'var(--color-primary)' }} />
          <h1 className="text-xl font-semibold">{name}</h1>
          <SkillTierBadge tier={skillRecord?.tier || (sourceType === 'REPO' ? 'IMPORTED' : 'DOMAIN')} />
          <span className="px-2 py-0.5 rounded text-xs"
            style={{ background: sourceType === 'REPO' ? '#064e3b' : 'var(--color-bg-tertiary)', color: sourceType === 'REPO' ? '#6ee7b7' : 'var(--color-text-secondary)' }}>
            {sourceType}
          </span>
        </div>
        <div className="flex items-center gap-2">
          {isAdmin && skillRecord && (
            <button onClick={() => setShowTierModal(true)}
              className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
              style={{ borderColor: 'var(--color-primary)', color: 'var(--color-primary)' }}>
              <Shield size={14} /> Manage Tier
            </button>
          )}
          <button onClick={handleDelete}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
            style={{ borderColor: 'var(--color-border)', color: 'var(--color-error)' }}>
            <Trash2 size={14} /> Delete
          </button>
          <button onClick={handleExport}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
            style={{ borderColor: 'var(--color-border)' }}>
            <Download size={14} /> Export
          </button>
          {sourceType === 'REPO' && (
            <button onClick={handleSync}
              className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
              style={{ borderColor: 'var(--color-border)' }}>
              <RefreshCw size={14} /> Sync
            </button>
          )}
          <button onClick={handleCheck} disabled={saving || checking}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer disabled:opacity-50"
            style={{ borderColor: 'var(--color-border)' }}>
            <ShieldCheck size={14} /> {checking ? 'Checking...' : 'Check quality'}
          </button>
          <button onClick={handleSave} disabled={saving || checking}
            className="flex items-center gap-1 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
            style={{ background: 'var(--color-primary)' }}>
            <Save size={14} /> {saving ? 'Saving...' : 'Save'}
          </button>
        </div>
      </div>

      {/* Tabs */}
      <div className="flex items-center gap-4 border-b mb-4" style={{ borderColor: 'var(--color-border)' }}>
        <button
          type="button"
          data-testid="skill-editor-tab"
          onClick={() => setActiveTab('editor')}
          className="pb-2 text-sm font-medium cursor-pointer"
          style={{
            borderBottom: activeTab === 'editor' ? '2px solid var(--color-primary)' : '2px solid transparent',
            color: activeTab === 'editor' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
          }}
        >
          Editor
        </button>
        <button
          type="button"
          data-testid="skill-health-tab"
          onClick={() => setActiveTab('health')}
          className="flex items-center gap-1.5 pb-2 text-sm font-medium cursor-pointer"
          style={{
            borderBottom: activeTab === 'health' ? '2px solid var(--color-primary)' : '2px solid transparent',
            color: activeTab === 'health' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
          }}
        >
          <Activity size={14} /> Runtime Health
        </button>
      </div>

      {activeTab === 'health' && skillRecord ? (
        <div className="flex-1 overflow-auto">
          <SkillHealthPanel
            skillId={skillRecord.id}
            canManage={isAdmin || user?.userId === skillRecord.user_id}
          />
        </div>
      ) : (
        <>
          {saveReport && (
            <QualityReportPanel report={saveReport} note={reportNote} onClose={() => setSaveReport(null)} />
          )}

          {saveError && (
            <div className="mb-3 p-3 rounded-lg text-sm" style={{ background: 'rgba(239,68,68,0.1)', color: 'var(--color-error)' }}>
              {saveError}
            </div>
          )}

          {/* Metadata form */}
          <div className="rounded-xl border p-4 mb-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <div className="grid grid-cols-3 gap-3 mb-3">
              <div>
                <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>Name</label>
                <input value={name} onChange={e => setName(e.target.value)}
                  className="w-full px-3 py-1.5 rounded-lg border text-sm" style={inputStyle} />
              </div>
              <div>
                <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>Namespace</label>
                <input value={namespace} readOnly
                  className="w-full px-3 py-1.5 rounded-lg border text-sm opacity-60" style={inputStyle} />
              </div>
              <div>
                <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>Version</label>
                <input value={version} onChange={e => setVersion(e.target.value)}
                  className="w-full px-3 py-1.5 rounded-lg border text-sm" style={inputStyle}
                  placeholder="e.g. 1.0" />
              </div>
            </div>
            <div className="mb-3">
              <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>Description</label>
              <input value={description} onChange={e => setDescription(e.target.value)}
                className="w-full px-3 py-1.5 rounded-lg border text-sm" style={inputStyle} />
            </div>
            <div>
              <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>Allowed Tools</label>
              <div className="flex flex-wrap items-center gap-2">
                {allowedTools.map(t => (
                  <span key={t} className="flex items-center gap-1 px-2 py-0.5 rounded text-xs"
                    style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                    {t}
                    <button onClick={() => setAllowedTools(allowedTools.filter(x => x !== t))}
                      className="cursor-pointer hover:opacity-70"><X size={10} /></button>
                  </span>
                ))}
                <div className="flex items-center gap-1">
                  <input value={newTool} onChange={e => setNewTool(e.target.value)}
                    onKeyDown={e => e.key === 'Enter' && handleAddTool()}
                    className="px-2 py-0.5 rounded border text-xs w-36" style={inputStyle}
                    placeholder="Add tool..." />
                  <button onClick={handleAddTool}
                    className="px-2 py-0.5 rounded text-xs border cursor-pointer"
                    style={{ borderColor: 'var(--color-border)' }}>
                    <Plus size={12} />
                  </button>
                </div>
              </div>
            </div>
            <div>
              <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>UI Events</label>
              <div className="flex flex-wrap items-center gap-2">
                {uiEvents.map(event => (
                  <span key={event} className="flex items-center gap-1 px-2 py-0.5 rounded text-xs"
                    style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                    {event}
                    <button onClick={() => setUiEvents(uiEvents.filter(x => x !== event))}
                      className="cursor-pointer hover:opacity-70"><X size={10} /></button>
                  </span>
                ))}
                <div className="flex items-center gap-1">
                  <input value={newUiEvent} onChange={e => setNewUiEvent(e.target.value)}
                    onKeyDown={e => e.key === 'Enter' && handleAddUiEvent()}
                    className="px-2 py-0.5 rounded border text-xs w-36" style={inputStyle}
                    placeholder="Add event..." />
                  <button onClick={handleAddUiEvent}
                    className="px-2 py-0.5 rounded text-xs border cursor-pointer"
                    style={{ borderColor: 'var(--color-border)' }}>
                    <Plus size={12} />
                  </button>
                </div>
              </div>
            </div>
          </div>

          {/* IDE area: file tree + editor */}
          <div className="flex-1 flex rounded-xl border overflow-hidden" style={{ borderColor: 'var(--color-border)', minHeight: 0 }}>
            {/* File tree */}
            <div className="w-56 flex-shrink-0 border-r flex flex-col"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <div className="px-3 py-2 text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>FILES</div>
              <div className="flex-1 overflow-auto">
                <FileItem name={SKILL_MD} icon={<FileText size={14} />}
                  selected={selectedFile === SKILL_MD}
                  onClick={() => setSelectedFile(SKILL_MD)} />

                {rootFiles.map(f => (
                  <FileItem key={f.path} name={f.path} icon={<FileText size={14} />}
                    selected={selectedFile === f.path}
                    onClick={() => setSelectedFile(f.path)}
                    onDelete={() => handleDeleteFile(f.path)} />
                ))}

                {folders.map(folder => (
                  <div key={folder.name}>
                    <FolderItem name={folder.name} expanded={isFolderExpanded(folder.name)}
                      onToggle={() => toggleFolder(folder.name)} count={folder.files.length} />
                    {isFolderExpanded(folder.name) && folder.files.map(f => (
                      <FileItem key={f.path} name={f.path.slice(folder.name.length + 1)} indent
                        selected={selectedFile === f.path}
                        onClick={() => setSelectedFile(f.path)}
                        onDelete={() => handleDeleteFile(f.path)} />
                    ))}
                  </div>
                ))}
              </div>

              <div className="border-t p-2 flex flex-col gap-1" style={{ borderColor: 'var(--color-border)' }}>
                <button onClick={() => setShowNewFile(true)}
                  className="flex items-center gap-1.5 px-2 py-1.5 rounded text-xs w-full cursor-pointer"
                  style={{ color: 'var(--color-text-secondary)' }}
                  onMouseEnter={e => e.currentTarget.style.background = 'var(--color-bg-tertiary)'}
                  onMouseLeave={e => e.currentTarget.style.background = 'transparent'}>
                  <Plus size={12} /> New File
                </button>
                <label
                  className="flex items-center gap-1.5 px-2 py-1.5 rounded text-xs w-full cursor-pointer"
                  style={{ color: 'var(--color-text-secondary)' }}
                  onMouseEnter={e => e.currentTarget.style.background = 'var(--color-bg-tertiary)'}
                  onMouseLeave={e => e.currentTarget.style.background = 'transparent'}>
                  <Upload size={12} /> Upload File
                  <input ref={uploadRef} type="file" className="hidden" onChange={handleUploadFile} />
                </label>
              </div>
            </div>

            {/* Editor */}
            <div className="flex-1 flex flex-col min-w-0">
              <div className="flex items-center px-3 py-1.5 border-b text-xs"
                style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                <span>{selectedFile}</span>
              </div>
              <div className="flex-1" style={{ minHeight: 0 }}>
                {selectedIsBlob ? (
                  <div className="h-full flex flex-col items-center justify-center gap-2 px-6 text-center text-sm"
                    style={{ color: 'var(--color-text-secondary)' }}>
                    <FileText size={28} />
                    <div>{selectedFile}</div>
                    <div>Binary or large file ({formatSize(selectedResource?.size)}) — stored in object storage and read-only here.</div>
                    <div>Pull or push it with the core-ai CLI.</div>
                  </div>
                ) : (
                  <CodeMirrorEditor
                    key={selectedFile}
                    value={selectedContent}
                    filename={selectedFile}
                    onChange={handleContentChange} />
                )}
              </div>
            </div>
          </div>
        </>
      )}

      {/* New file dialog */}
      {showNewFile && (
        <div className="fixed inset-0 z-50 flex items-center justify-center" style={{ background: 'rgba(0,0,0,0.5)' }}>
          <div className="rounded-xl p-5 w-96" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
            <h3 className="text-sm font-semibold mb-3">New File</h3>
            <div className="mb-3">
              <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>Directory (optional, e.g. scripts, references, eval)</label>
              <input value={newFileDir} onChange={e => setNewFileDir(e.target.value)}
                placeholder="leave empty for root"
                className="w-full px-3 py-1.5 rounded-lg border text-sm" style={inputStyle} />
            </div>
            <div className="mb-4">
              <label className="text-xs mb-1 block" style={{ color: 'var(--color-text-secondary)' }}>File Name</label>
              <input value={newFileName} onChange={e => setNewFileName(e.target.value)}
                onKeyDown={e => e.key === 'Enter' && handleNewFile()}
                className="w-full px-3 py-1.5 rounded-lg border text-sm" style={inputStyle}
                placeholder="e.g. run.sh" autoFocus />
            </div>
            <div className="flex justify-end gap-2">
              <button onClick={() => { setShowNewFile(false); setNewFileName(''); }}
                className="px-3 py-1.5 rounded-lg text-sm border cursor-pointer"
                style={{ borderColor: 'var(--color-border)' }}>
                Cancel
              </button>
              <button onClick={handleNewFile} disabled={!newFileName.trim()}
                className="px-3 py-1.5 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-40"
                style={{ background: 'var(--color-primary)' }}>
                Create
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function FileItem({ name, icon, selected, indent, onClick, onDelete }: {
  name: string;
  icon?: React.ReactNode;
  selected?: boolean;
  indent?: boolean;
  onClick: () => void;
  onDelete?: () => void;
}) {
  return (
    <div className="group flex items-center gap-1.5 px-2 py-1 cursor-pointer text-xs"
      style={{
        paddingLeft: indent ? '1.75rem' : '0.5rem',
        background: selected ? 'var(--color-bg-tertiary)' : 'transparent',
        color: selected ? 'var(--color-text)' : 'var(--color-text-secondary)',
      }}
      onClick={onClick}
      onMouseEnter={e => { if (!selected) e.currentTarget.style.background = 'var(--color-bg-tertiary)'; }}
      onMouseLeave={e => { if (!selected) e.currentTarget.style.background = 'transparent'; }}>
      {icon || <FileText size={13} />}
      <span className="flex-1 truncate">{name}</span>
      {onDelete && (
        <button onClick={e => { e.stopPropagation(); onDelete(); }}
          className="opacity-0 group-hover:opacity-100 cursor-pointer p-0.5 rounded hover:bg-[var(--color-bg-secondary)]">
          <Trash2 size={11} style={{ color: 'var(--color-error)' }} />
        </button>
      )}
    </div>
  );
}

function FolderItem({ name, expanded, onToggle, count }: {
  name: string;
  expanded: boolean;
  onToggle: () => void;
  count: number;
}) {
  return (
    <div className="flex items-center gap-1.5 px-2 py-1 cursor-pointer text-xs"
      style={{ color: 'var(--color-text-secondary)' }}
      onClick={onToggle}
      onMouseEnter={e => e.currentTarget.style.background = 'var(--color-bg-tertiary)'}
      onMouseLeave={e => e.currentTarget.style.background = 'transparent'}>
      {expanded ? <ChevronDown size={13} /> : <ChevronRight size={13} />}
      <FolderOpen size={13} />
      <span className="flex-1">{name}/</span>
      {count > 0 && <span className="text-[10px] opacity-60">{count}</span>}
    </div>
  );
}
