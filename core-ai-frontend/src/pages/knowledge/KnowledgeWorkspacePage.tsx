import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import rehypeSanitize from 'rehype-sanitize';
import {
  Activity,
  AlertTriangle,
  Archive,
  ArrowLeft,
  BarChart3,
  BookOpen,
  Bot,
  Check,
  ChevronDown,
  ChevronRight,
  Clock,
  Copy,
  ExternalLink,
  FileText,
  Folder,
  FolderOpen,
  History,
  Inbox,
  Link2,
  Loader2,
  MoreHorizontal,
  PanelLeft,
  Pencil,
  Pin,
  Plus,
  Search,
  Settings,
  SlidersHorizontal,
  Sparkles,
  X,
} from 'lucide-react';
import { ApiRequestError, api } from '../../api/client';
import { useAuth } from '../../api/auth';
import {
  KNOWLEDGE_DOC_TYPES,
  knowledgeApi,
  type KnowledgeBaseView,
  type KnowledgeDocStatus,
  type KnowledgeDocumentSummaryView,
  type KnowledgeDocumentView,
  type KnowledgeRevisionView,
  type SearchKnowledgeResponse,
} from '../../api/knowledge';
import { chatSanitizeSchema } from '../chat/markdownSanitizeSchema';
import type { EditorSyntaxMode } from './MarkdownWysiwygEditor';
import KnowledgeInboxPanel from './KnowledgeInboxPanel';

const MarkdownWysiwygEditor = lazy(() => import('./MarkdownWysiwygEditor'));
import KnowledgeMetricsPanel from './KnowledgeMetricsPanel';
import KnowledgeSettingsPanel from './KnowledgeSettingsPanel';
import {
  buildKnowledgeTree,
  buildLineDiffPreview,
  canAdminKnowledge,
  canEditKnowledge,
  computeSpaceHealth,
  extractHandbookRegistryRef,
  formatCitationRef,
  normalizeDocPath,
  slugifyTitleToPath,
  stripLeadingMatchingH1,
  type KnowledgeTreeFolder,
  type KnowledgeTreeNode,
} from './tree';

type WorkspaceView = 'doc' | 'inbox' | 'metrics' | 'settings';
type RightDrawerTab = 'insights' | 'history' | null;

interface LiveRegistryStatus {
  kind: 'agent' | 'skill';
  name: string;
  found: boolean;
  id?: string;
  detail?: string;
}

interface EditDraft {
  isNew: boolean;
  folderPrefix: string;
  pathTouched: boolean;
  path: string;
  title: string;
  content: string;
  docType: string;
  status: KnowledgeDocStatus;
  staleAfter: string;
  pinned: boolean;
  changeNote: string;
}

function formatDateTime(iso?: string): string {
  if (!iso) return '-';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString();
}

function formatRelative(iso?: string): string {
  if (!iso) return '-';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const diff = Date.now() - d.getTime();
  if (diff < 60_000) return 'just now';
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}m ago`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)}h ago`;
  return d.toLocaleDateString();
}

export default function KnowledgeWorkspacePage() {
  const { kbId } = useParams<{ kbId: string }>();
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const { user } = useAuth();
  const isPlatformAdmin = user?.role === 'admin' || (user?.permissions || []).includes('*');

  const [allBases, setAllBases] = useState<KnowledgeBaseView[]>([]);
  const [base, setBase] = useState<KnowledgeBaseView | null>(null);
  const [documents, setDocuments] = useState<KnowledgeDocumentSummaryView[]>([]);
  const [pendingProposalCount, setPendingProposalCount] = useState(0);
  const [loadingSpace, setLoadingSpace] = useState(true);
  const [spaceError, setSpaceError] = useState('');

  const [treeOpen, setTreeOpen] = useState(true);
  const [switcherOpen, setSwitcherOpen] = useState(false);
  const [treeFilter, setTreeFilter] = useState('');
  const [searchResult, setSearchResult] = useState<SearchKnowledgeResponse | null>(null);
  const [searching, setSearching] = useState(false);
  const [searchError, setSearchError] = useState('');
  const [collapsedFolders, setCollapsedFolders] = useState<Record<string, boolean>>({});

  const viewParam = searchParams.get('view') as WorkspaceView | null;
  const activeView: WorkspaceView =
    viewParam === 'inbox' || viewParam === 'metrics' || viewParam === 'settings' ? viewParam : 'doc';
  const selectedDocId = searchParams.get('doc') || '';
  const versionParam = searchParams.get('version');
  const requestedVersion = versionParam && Number.isFinite(Number(versionParam)) ? Number(versionParam) : undefined;

  const [activeDoc, setActiveDoc] = useState<KnowledgeDocumentView | null>(null);
  const [docLoading, setDocLoading] = useState(false);
  const [docError, setDocError] = useState('');
  const [viewingVersion, setViewingVersion] = useState<number | null>(null);

  const [rightDrawer, setRightDrawer] = useState<RightDrawerTab>(null);
  const [revisions, setRevisions] = useState<KnowledgeRevisionView[]>([]);
  const [revisionsLoading, setRevisionsLoading] = useState(false);

  const [draft, setDraft] = useState<EditDraft | null>(null);
  const [editorSyntax, setEditorSyntax] = useState<EditorSyntaxMode>('wysiwyg');
  const [showDocProps, setShowDocProps] = useState(false);
  const [savingDoc, setSavingDoc] = useState(false);
  const [saveError, setSaveError] = useState('');
  const [conflictServerDoc, setConflictServerDoc] = useState<KnowledgeDocumentView | null>(null);

  const [moreMenuOpen, setMoreMenuOpen] = useState(false);
  const [copiedCitation, setCopiedCitation] = useState(false);
  const [verifying, setVerifying] = useState(false);
  const [liveRegistry, setLiveRegistry] = useState<LiveRegistryStatus | null>(null);

  const switcherRef = useRef<HTMLDivElement>(null);
  const moreRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const closePopovers = (e: MouseEvent) => {
      if (switcherRef.current && !switcherRef.current.contains(e.target as Node)) setSwitcherOpen(false);
      if (moreRef.current && !moreRef.current.contains(e.target as Node)) setMoreMenuOpen(false);
    };
    document.addEventListener('mousedown', closePopovers);
    return () => document.removeEventListener('mousedown', closePopovers);
  }, []);

  const loadSpace = useCallback(async () => {
    if (!kbId) return;
    setLoadingSpace(true);
    setSpaceError('');
    try {
      const [baseRes, docsRes, listRes, proposalsRes] = await Promise.all([
        knowledgeApi.getBase(kbId),
        knowledgeApi.listDocuments(kbId),
        knowledgeApi.listBases().catch(() => ({ bases: [] as KnowledgeBaseView[] })),
        knowledgeApi.listProposals(kbId, { status: 'PENDING', limit: 100 }).catch(() => ({ proposals: [] })),
      ]);
      setBase(baseRes);
      setDocuments(docsRes.documents || []);
      setAllBases(listRes.bases || []);
      setPendingProposalCount((proposalsRes.proposals || []).length);
    } catch (err) {
      setSpaceError(err instanceof Error ? err.message : 'Failed to load knowledge space');
      setBase(null);
    } finally {
      setLoadingSpace(false);
    }
  }, [kbId]);

  useEffect(() => {
    setDraft(null);
    setActiveDoc(null);
    setRightDrawer(null);
    setConflictServerDoc(null);
    setSearchResult(null);
    setSearchError('');
    loadSpace();
  }, [loadSpace]);

  // Auto-select first document when landing in doc view with no selected doc
  useEffect(() => {
    if (loadingSpace || !kbId || activeView !== 'doc' || draft?.isNew) return;
    if (selectedDocId) return;
    if (documents.length > 0) {
      const first = documents.find(d => d.pinned) || documents[0];
      setSearchParams({ doc: first.id }, { replace: true });
    }
  }, [loadingSpace, kbId, activeView, selectedDocId, documents, draft?.isNew, setSearchParams]);

  // Load selected document content
  const loadDocument = useCallback(async (docId: string, version?: number) => {
    if (!kbId || !docId) return;
    setDocLoading(true);
    setDocError('');
    try {
      const full = await knowledgeApi.getDocument(kbId, docId, version);
      setActiveDoc(full);
      setViewingVersion(version ?? null);
    } catch (err) {
      setDocError(err instanceof Error ? err.message : 'Failed to load document');
      setActiveDoc(null);
    } finally {
      setDocLoading(false);
    }
  }, [kbId]);

  useEffect(() => {
    if (activeView !== 'doc' || !selectedDocId) return;
    if (draft && !draft.isNew && activeDoc?.id === selectedDocId) return;
    setDraft(null);
    setConflictServerDoc(null);
    loadDocument(selectedDocId, requestedVersion);
  }, [activeView, selectedDocId, requestedVersion, loadDocument]); // eslint-disable-line react-hooks/exhaustive-deps

  // Load revisions when history drawer opens
  useEffect(() => {
    if (rightDrawer !== 'history' || !kbId || !activeDoc) return;
    setRevisionsLoading(true);
    knowledgeApi.listRevisions(kbId, activeDoc.id)
      .then(res => setRevisions(res.revisions || []))
      .catch(() => setRevisions([]))
      .finally(() => setRevisionsLoading(false));
  }, [rightDrawer, kbId, activeDoc]);

  // Look up live Registry Agent/Skill status if this document is a usage handbook
  useEffect(() => {
    if (!activeDoc || draft) {
      setLiveRegistry(null);
      return;
    }
    const ref = extractHandbookRegistryRef(activeDoc.path, activeDoc.content || '');
    if (!ref) {
      setLiveRegistry(null);
      return;
    }
    let cancelled = false;
    if (ref.kind === 'agent') {
      api.agents.list(false, ref.name, 20)
        .then(res => {
          if (cancelled) return;
          const match = (res.agents || []).find(a => a.name.toLowerCase() === ref.name.toLowerCase());
          if (match) {
            setLiveRegistry({
              kind: 'agent',
              name: match.name,
              found: true,
              id: match.id,
              detail: [match.model, match.status].filter(Boolean).join(' · '),
            });
          } else {
            setLiveRegistry({ kind: 'agent', name: ref.name, found: false });
          }
        })
        .catch(() => {
          if (!cancelled) setLiveRegistry(null);
        });
    } else {
      api.skills.list(undefined, undefined, ref.name, undefined, 0, 20)
        .then(res => {
          if (cancelled) return;
          const match = (res.skills || []).find(
            s => s.name.toLowerCase() === ref.name.toLowerCase()
              || (s.qualified_name || '').toLowerCase() === ref.name.toLowerCase(),
          );
          if (match) {
            setLiveRegistry({
              kind: 'skill',
              name: match.qualified_name || match.name,
              found: true,
              id: match.id,
              detail: [match.version ? `v${match.version}` : '', match.source_type].filter(Boolean).join(' · '),
            });
          } else {
            setLiveRegistry({ kind: 'skill', name: ref.name, found: false });
          }
        })
        .catch(() => {
          if (!cancelled) setLiveRegistry(null);
        });
    }
    return () => {
      cancelled = true;
    };
  }, [activeDoc, draft]);

  const canEdit = canEditKnowledge(base?.my_role, isPlatformAdmin) && base?.status === 'ACTIVE';
  const canAdmin = canAdminKnowledge(base?.my_role, isPlatformAdmin);
  const isOwnerOrPlatformAdmin = isPlatformAdmin || base?.my_role === 'OWNER';

  const filteredDocs = useMemo(() => {
    const q = treeFilter.trim().toLowerCase();
    if (!q) return documents;
    return documents.filter(
      d => (d.title || '').toLowerCase().includes(q) || d.path.toLowerCase().includes(q),
    );
  }, [documents, treeFilter]);

  const treeNodes = useMemo(() => buildKnowledgeTree(filteredDocs), [filteredDocs]);
  const spaceHealth = useMemo(() => computeSpaceHealth(documents), [documents]);
  const activeSummary = useMemo(
    () => documents.find(d => d.id === activeDoc?.id) || null,
    [documents, activeDoc?.id],
  );

  const setView = (view: WorkspaceView, docId?: string) => {
    setDraft(null);
    setConflictServerDoc(null);
    setMoreMenuOpen(false);
    if (view === 'doc') {
      const target = docId || selectedDocId || documents[0]?.id;
      setSearchParams(target ? { doc: target } : {});
    } else {
      setRightDrawer(null);
      setSearchParams({ view });
    }
  };

  const openDocument = (docId: string, editImmediately = false) => {
    setSearchParams({ doc: docId });
    setRightDrawer(null);
    setConflictServerDoc(null);
    if (editImmediately && kbId) {
      knowledgeApi.getDocument(kbId, docId).then(full => {
        setActiveDoc(full);
        setViewingVersion(null);
        beginEditExisting(full);
      }).catch(() => {});
    }
  };

  const beginEditExisting = (doc: KnowledgeDocumentView) => {
    setSaveError('');
    setConflictServerDoc(null);
    setMoreMenuOpen(false);
    setRightDrawer(null);
    setEditorSyntax('wysiwyg');
    setShowDocProps(false);
    setDraft({
      isNew: false,
      folderPrefix: doc.path.slice(0, doc.path.lastIndexOf('/') + 1) || '/',
      pathTouched: true,
      path: doc.path,
      title: doc.title,
      content: doc.content,
      docType: doc.doc_type || 'Note',
      status: doc.status === 'DRAFT' ? 'DRAFT' : 'PUBLISHED',
      staleAfter: doc.stale_after || '',
      pinned: doc.pinned,
      changeNote: '',
    });
  };

  const beginNewDocument = (folderPrefix = '/') => {
    if (!canEdit) return;
    setSearchParams({});
    setRightDrawer(null);
    setSaveError('');
    setConflictServerDoc(null);
    setEditorSyntax('wysiwyg');
    setShowDocProps(false);
    const defaultType = folderPrefix.startsWith('/processes/')
      ? 'Process'
      : folderPrefix.startsWith('/rules/')
        ? 'Rule'
        : folderPrefix.startsWith('/agents/') || folderPrefix.startsWith('/skills/')
          ? 'Guide'
          : 'Note';
    setDraft({
      isNew: true,
      folderPrefix,
      pathTouched: false,
      path: slugifyTitleToPath('Untitled', folderPrefix),
      title: '',
      content: '',
      docType: defaultType,
      status: 'PUBLISHED',
      staleAfter: '',
      pinned: false,
      changeNote: '',
    });
  };

  const refreshDocList = useCallback(async () => {
    if (!kbId) return;
    const docsRes = await knowledgeApi.listDocuments(kbId);
    setDocuments(docsRes.documents || []);
  }, [kbId]);

  const handleSaveDraft = async (overrideBaseVersion?: number) => {
    if (!kbId || !draft) return;
    const title = draft.title.trim() || 'Untitled';
    const path = normalizeDocPath(draft.pathTouched ? draft.path : slugifyTitleToPath(title, draft.folderPrefix));

    setSavingDoc(true);
    setSaveError('');
    try {
      let saved: KnowledgeDocumentView;
      if (draft.isNew) {
        saved = await knowledgeApi.createDocument(kbId, {
          path,
          title,
          content: draft.content,
          doc_type: draft.docType,
          status: draft.status,
          stale_after: draft.staleAfter || undefined,
          pinned: canAdmin ? draft.pinned : undefined,
          change_note: draft.changeNote.trim() || undefined,
        });
      } else if (activeDoc) {
        saved = await knowledgeApi.updateDocument(kbId, activeDoc.id, {
          base_version: overrideBaseVersion ?? activeDoc.version,
          path,
          title,
          content: draft.content,
          doc_type: draft.docType,
          status: draft.status,
          stale_after: draft.staleAfter || undefined,
          clear_stale_after: !draft.staleAfter && Boolean(activeDoc.stale_after) ? true : undefined,
          pinned: canAdmin ? draft.pinned : undefined,
          change_note: draft.changeNote.trim() || undefined,
        });
      } else {
        return;
      }

      setActiveDoc(saved);
      setViewingVersion(null);
      setDraft(null);
      setConflictServerDoc(null);
      await refreshDocList();
      setSearchParams({ doc: saved.id }, { replace: true });
    } catch (err) {
      if (err instanceof ApiRequestError && err.status === 409 && !draft.isNew && activeDoc) {
        try {
          const latest = await knowledgeApi.getDocument(kbId, activeDoc.id);
          setConflictServerDoc(latest);
        } catch {
          // fallback to error banner only
        }
        setSaveError('Version conflict: someone else updated this document while you were editing.');
      } else {
        setSaveError(err instanceof Error ? err.message : 'Failed to save document');
      }
    } finally {
      setSavingDoc(false);
    }
  };

  const handleVerifyDoc = async (docId: string) => {
    if (!kbId) return;
    setVerifying(true);
    try {
      const updated = await knowledgeApi.verifyDocument(kbId, docId);
      if (activeDoc?.id === docId) setActiveDoc(updated);
      await refreshDocList();
    } finally {
      setVerifying(false);
    }
  };

  const handleArchiveDoc = async (docId: string) => {
    if (!kbId) return;
    if (!window.confirm('Archive this document? It will be hidden from search and regular browsing.')) return;
    await knowledgeApi.archiveDocument(kbId, docId);
    setMoreMenuOpen(false);
    const docsRes = await knowledgeApi.listDocuments(kbId);
    const nextDocs = docsRes.documents || [];
    setDocuments(nextDocs);
    if (activeDoc?.id === docId) {
      setActiveDoc(null);
      setDraft(null);
      if (nextDocs.length > 0) {
        setSearchParams({ doc: nextDocs[0].id }, { replace: true });
      } else {
        setSearchParams({}, { replace: true });
      }
    }
  };

  const handleTogglePin = async () => {
    if (!kbId || !activeDoc || !canAdmin) return;
    setMoreMenuOpen(false);
    try {
      const updated = await knowledgeApi.updateDocument(kbId, activeDoc.id, {
        base_version: activeDoc.version,
        pinned: !activeDoc.pinned,
        change_note: activeDoc.pinned ? 'Unpinned document' : 'Pinned as required reading',
      });
      setActiveDoc(updated);
      await refreshDocList();
    } catch (err) {
      setDocError(err instanceof Error ? err.message : 'Failed to update pinned flag');
    }
  };

  const handleCopyCitation = () => {
    if (!kbId || !activeDoc) return;
    navigator.clipboard.writeText(formatCitationRef(kbId, activeDoc.id, activeDoc.version));
    setCopiedCitation(true);
    setMoreMenuOpen(false);
    setTimeout(() => setCopiedCitation(false), 1800);
  };

  const handleInternalLinkClick = (href: string, e: React.MouseEvent) => {
    if (!href.startsWith('/')) return;
    const normalized = normalizeDocPath(href);
    const match = documents.find(d => d.path.toLowerCase() === normalized.toLowerCase());
    if (match) {
      e.preventDefault();
      openDocument(match.id);
    }
  };

  const runFullTextSearch = async (e?: React.FormEvent) => {
    e?.preventDefault();
    if (!kbId) return;
    const q = treeFilter.trim();
    if (!q) {
      setSearchResult(null);
      setSearchError('');
      return;
    }
    setSearching(true);
    setSearchError('');
    try {
      const res = await knowledgeApi.search(kbId, { q, limit: 12 });
      setSearchResult(res);
    } catch (err) {
      setSearchError(err instanceof Error ? err.message : 'Search failed');
      setSearchResult(null);
    } finally {
      setSearching(false);
    }
  };

  const clearSearch = () => {
    setTreeFilter('');
    setSearchResult(null);
    setSearchError('');
  };

  const renderTreeNodes = (nodes: KnowledgeTreeNode[], depth = 0) =>
    nodes.map(node => {
      if (node.kind === 'folder') {
        const folder: KnowledgeTreeFolder = node;
        const isCollapsed = Boolean(collapsedFolders[folder.path]) && !treeFilter.trim();
        return (
          <div key={folder.path}>
            <div
              className="group flex items-center justify-between gap-1 py-1.5 pr-1.5 rounded-lg text-xs cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
              style={{ paddingLeft: `${8 + depth * 12}px`, color: 'var(--color-text-secondary)' }}
              onClick={() => setCollapsedFolders(prev => ({ ...prev, [folder.path]: !prev[folder.path] }))}
            >
              <div className="flex items-center gap-1.5 min-w-0">
                {isCollapsed ? <ChevronRight size={13} className="shrink-0" /> : <ChevronDown size={13} className="shrink-0" />}
                {isCollapsed ? <Folder size={13} className="shrink-0 opacity-75" /> : <FolderOpen size={13} className="shrink-0 opacity-75" />}
                <span className="truncate font-medium">{folder.name}</span>
              </div>
              <div className="flex items-center gap-1 shrink-0">
                {folder.staleCount > 0 && (
                  <span className="w-1.5 h-1.5 rounded-full" style={{ background: 'var(--color-warning)' }} title={`${folder.staleCount} stale`} />
                )}
                {canEdit && (
                  <button
                    type="button"
                    onClick={e => {
                      e.stopPropagation();
                      beginNewDocument(folder.path);
                    }}
                    className="opacity-0 group-hover:opacity-100 p-0.5 rounded hover:bg-[var(--color-bg-secondary)] cursor-pointer"
                    title={`New doc in ${folder.path}`}
                  >
                    <Plus size={12} />
                  </button>
                )}
              </div>
            </div>
            {!isCollapsed && renderTreeNodes(folder.children, depth + 1)}
          </div>
        );
      }

      const { doc } = node;
      const isSelected = activeView === 'doc' && !draft?.isNew && selectedDocId === doc.id;
      return (
        <button
          key={doc.id}
          type="button"
          onClick={() => openDocument(doc.id)}
          className="w-full flex items-center justify-between gap-1.5 py-1.5 pr-2 rounded-lg text-xs text-left cursor-pointer transition-colors hover:bg-[var(--color-bg-tertiary)]"
          style={{
            paddingLeft: `${18 + depth * 12}px`,
            background: isSelected ? 'var(--color-primary-bg)' : undefined,
            color: isSelected ? 'var(--color-primary)' : 'var(--color-text)',
            fontWeight: isSelected ? 500 : 400,
          }}
        >
          <span className="flex items-center gap-1.5 min-w-0">
            <FileText size={13} className="shrink-0 opacity-65" />
            <span className="truncate">{doc.title || node.name}</span>
          </span>
          <span className="flex items-center gap-1 shrink-0">
            {doc.status === 'DRAFT' && (
              <span className="text-[10px] px-1 rounded" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-muted)' }}>
                Draft
              </span>
            )}
            {doc.pinned && <Pin size={11} style={{ color: 'var(--color-primary)' }} aria-label="Pinned" />}
            {doc.managed_by === 'EXTERNAL' && <Link2 size={11} style={{ color: 'var(--color-text-muted)' }} aria-label="Git synced" />}
            {doc.stale && <span className="w-2 h-2 rounded-full" style={{ background: 'var(--color-warning)' }} title="Stale — needs verification" />}
          </span>
        </button>
      );
    });

  if (loadingSpace) {
    return (
      <div className="h-full flex items-center justify-center gap-2 text-sm" style={{ color: 'var(--color-text-secondary)' }}>
        <Loader2 size={16} className="animate-spin" /> Loading space...
      </div>
    );
  }

  if (spaceError || !base) {
    return (
      <div className="p-8 max-w-lg mx-auto text-center space-y-4">
        <div className="text-sm" style={{ color: 'var(--color-error)' }}>{spaceError || 'Knowledge space not found'}</div>
        <button
          type="button"
          onClick={() => navigate('/knowledge')}
          className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
          style={{ background: 'var(--color-primary)' }}
        >
          <ArrowLeft size={14} /> Back to Knowledge Spaces
        </button>
      </div>
    );
  }

  const isViewingHistorical = viewingVersion !== null && activeDoc !== null && viewingVersion !== activeDoc.current_version;
  const conflictLines = conflictServerDoc && draft
    ? buildLineDiffPreview(conflictServerDoc.content, draft.content)
    : [];

  return (
    <div className="flex h-full overflow-hidden">
      {/* Left Document Tree Sidebar */}
      {treeOpen && (
        <aside
          data-testid="knowledge-tree-sidebar"
          className="w-[252px] shrink-0 border-r flex flex-col"
          style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}
        >
          {/* Space Switcher Header */}
          <div className="h-12 px-3 border-b flex items-center justify-between gap-1 shrink-0 relative"
            style={{ borderColor: 'var(--color-border)' }}
            ref={switcherRef}>
            <button
              type="button"
              onClick={() => setSwitcherOpen(prev => !prev)}
              className="flex items-center gap-1.5 min-w-0 text-sm font-semibold cursor-pointer hover:opacity-80"
              title="Switch knowledge space"
            >
              <span className="truncate">{base.name}</span>
              <ChevronDown size={14} className="shrink-0 opacity-60" />
            </button>
            {canEdit && (
              <button
                type="button"
                onClick={() => beginNewDocument('/')}
                className="w-7 h-7 rounded-lg flex items-center justify-center shrink-0 cursor-pointer hover:opacity-80"
                style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
                title="New document"
                aria-label="New document"
              >
                <Plus size={15} />
              </button>
            )}

            {switcherOpen && (
              <div
                className="absolute left-2 top-full mt-1 w-60 rounded-xl border shadow-xl z-30 overflow-hidden"
                style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
              >
                <div className="p-1.5 border-b" style={{ borderColor: 'var(--color-border)' }}>
                  <button
                    type="button"
                    onClick={() => { setSwitcherOpen(false); navigate('/knowledge'); }}
                    className="w-full flex items-center gap-2 px-2.5 py-1.5 rounded-lg text-xs cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
                    style={{ color: 'var(--color-text-secondary)' }}
                  >
                    <ArrowLeft size={13} /> All Knowledge Spaces
                  </button>
                </div>
                <div className="max-h-60 overflow-y-auto p-1.5 space-y-0.5">
                  {allBases.filter(b => b.status === 'ACTIVE' || b.id === base.id).map(item => (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => {
                        setSwitcherOpen(false);
                        if (item.id !== base.id) navigate(`/knowledge/${encodeURIComponent(item.id)}`);
                      }}
                      className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-lg text-xs text-left cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
                      style={{
                        background: item.id === base.id ? 'var(--color-primary-bg)' : undefined,
                        color: item.id === base.id ? 'var(--color-primary)' : 'var(--color-text)',
                      }}
                    >
                      <span className="truncate">{item.name}</span>
                      {item.id === base.id && <Check size={12} />}
                    </button>
                  ))}
                </div>
              </div>
            )}
          </div>

          {/* Filter & Full-Text Search Input */}
          <form onSubmit={runFullTextSearch} className="p-2.5 border-b shrink-0 space-y-1.5" style={{ borderColor: 'var(--color-border)' }}>
            <div className="flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg border text-xs"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
              <Search size={13} style={{ color: 'var(--color-text-muted)' }} />
              <input
                value={treeFilter}
                onChange={e => {
                  const next = e.target.value;
                  setTreeFilter(next);
                  if (!next.trim()) {
                    setSearchResult(null);
                    setSearchError('');
                  }
                }}
                placeholder="Filter or press Enter to search..."
                className="flex-1 bg-transparent outline-none min-w-0"
                style={{ color: 'var(--color-text)' }}
              />
              {searching && <Loader2 size={12} className="animate-spin shrink-0" style={{ color: 'var(--color-primary)' }} />}
              {treeFilter && !searching && (
                <button type="button" onClick={clearSearch} className="cursor-pointer" style={{ color: 'var(--color-text-muted)' }} aria-label="Clear search">
                  <X size={12} />
                </button>
              )}
            </div>
            {searchError && (
              <div className="text-[11px] px-1" style={{ color: 'var(--color-error)' }}>{searchError}</div>
            )}
          </form>

          {/* Search Hits or Folder Tree */}
          <div className="flex-1 overflow-y-auto p-2 space-y-0.5">
            {searchResult ? (
              <div className="space-y-2 text-xs">
                <div className="flex items-center justify-between px-1.5 text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>
                  <span>{searchResult.hits.length} hit(s)</span>
                  <button type="button" onClick={() => setSearchResult(null)} className="underline cursor-pointer" style={{ color: 'var(--color-primary)' }}>
                    Back to tree
                  </button>
                </div>
                {searchResult.hint && (
                  <div className="p-2 rounded-lg text-[11px] border" style={{ borderColor: 'var(--color-warning)', background: 'var(--color-warning-bg)' }}>
                    {searchResult.hint}
                  </div>
                )}
                {searchResult.hits.map(hit => (
                  <button
                    key={`${hit.doc_id}:${hit.snippet_start_line}`}
                    type="button"
                    onClick={() => openDocument(hit.doc_id)}
                    className="w-full text-left p-2 rounded-lg border space-y-1 cursor-pointer hover:border-[var(--color-primary)]"
                    style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}
                  >
                    <div className="font-medium truncate">{hit.title}</div>
                    <div className="font-mono text-[10px] truncate" style={{ color: 'var(--color-text-muted)' }}>
                      {hit.path} · L{hit.snippet_start_line}-{hit.snippet_end_line}
                    </div>
                    {hit.snippet && (
                      <div className="text-[11px] line-clamp-2" style={{ color: 'var(--color-text-secondary)' }}>
                        {hit.snippet}
                      </div>
                    )}
                  </button>
                ))}
              </div>
            ) : treeNodes.length === 0 ? (
              <div className="py-8 px-3 text-center text-xs space-y-2" style={{ color: 'var(--color-text-muted)' }}>
                <div>{documents.length === 0 ? 'No documents yet' : 'No matching documents'}</div>
                {documents.length === 0 && canEdit && (
                  <button
                    type="button"
                    onClick={() => beginNewDocument('/')}
                    className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-xs font-medium text-white cursor-pointer"
                    style={{ background: 'var(--color-primary)' }}
                  >
                    <Plus size={12} /> Create Doc
                  </button>
                )}
              </div>
            ) : (
              renderTreeNodes(treeNodes)
            )}
          </div>

          {/* Bottom Lightweight Governance Entries */}
          <div className="p-2 border-t space-y-0.5 text-xs shrink-0" style={{ borderColor: 'var(--color-border)' }}>
            <button
              type="button"
              onClick={() => setView('inbox')}
              className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-lg cursor-pointer transition-colors hover:bg-[var(--color-bg-tertiary)]"
              style={{
                background: activeView === 'inbox' ? 'var(--color-primary-bg)' : undefined,
                color: activeView === 'inbox' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
              }}
            >
              <span className="flex items-center gap-2"><Inbox size={14} /> Inbox</span>
              {(spaceHealth.staleDocs.length + pendingProposalCount) > 0 && (
                <span className="px-1.5 py-0.5 rounded-full text-[10px] font-semibold"
                  style={{ background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
                  {spaceHealth.staleDocs.length + pendingProposalCount}
                </span>
              )}
            </button>
            <button
              type="button"
              onClick={() => setView('metrics')}
              className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-lg cursor-pointer transition-colors hover:bg-[var(--color-bg-tertiary)]"
              style={{
                background: activeView === 'metrics' ? 'var(--color-primary-bg)' : undefined,
                color: activeView === 'metrics' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
              }}
            >
              <span className="flex items-center gap-2"><BarChart3 size={14} /> Evaluation &amp; Insights</span>
              {(spaceHealth.staleDocs.length > 0 || spaceHealth.zombieDocs.length > 0) && (
                <span className="w-2 h-2 rounded-full" style={{ background: 'var(--color-warning)' }} />
              )}
            </button>
            <button
              type="button"
              onClick={() => setView('settings')}
              className="w-full flex items-center justify-between px-2.5 py-1.5 rounded-lg cursor-pointer transition-colors hover:bg-[var(--color-bg-tertiary)]"
              style={{
                background: activeView === 'settings' ? 'var(--color-primary-bg)' : undefined,
                color: activeView === 'settings' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
              }}
            >
              <span className="flex items-center gap-2"><Settings size={14} /> Space Settings</span>
              {base.allow_cli_access && (
                <span className="text-[10px]" style={{ color: 'var(--color-text-muted)' }}>CLI</span>
              )}
            </button>
          </div>
        </aside>
      )}

      {/* Main Content Area */}
      <div className="flex-1 min-w-0 flex overflow-hidden">
        <div className="flex-1 min-w-0 flex flex-col overflow-hidden">
          {activeView === 'inbox' && kbId && (
            <div className="flex-1 overflow-y-auto">
              <KnowledgeInboxPanel
                kbId={kbId}
                documents={documents}
                canEdit={canEdit}
                onOpenDoc={openDocument}
                onVerifyDoc={handleVerifyDoc}
                onArchiveDoc={handleArchiveDoc}
                onPendingCountChange={setPendingProposalCount}
                onProposalApproved={async docId => {
                  await refreshDocList();
                  if (docId && activeDoc?.id === docId) {
                    const fresh = await knowledgeApi.getDocument(kbId, docId);
                    setActiveDoc(fresh);
                  }
                }}
              />
            </div>
          )}

          {activeView === 'metrics' && (
            <div className="flex-1 overflow-y-auto">
              <KnowledgeMetricsPanel
                base={base}
                documents={documents}
                canEdit={canEdit}
                onOpenDoc={openDocument}
                onVerifyDoc={handleVerifyDoc}
                onArchiveDoc={handleArchiveDoc}
              />
            </div>
          )}

          {activeView === 'settings' && (
            <div className="flex-1 overflow-y-auto">
              <KnowledgeSettingsPanel
                base={base}
                canAdmin={canAdmin}
                isOwnerOrPlatformAdmin={isOwnerOrPlatformAdmin}
                onBaseUpdated={updated => setBase(updated)}
                onBaseDeleted={() => navigate('/knowledge')}
              />
            </div>
          )}

          {activeView === 'doc' && (
            <>
              {/* Minimal Top Bar */}
              <div className="h-12 px-5 border-b flex items-center justify-between gap-2 shrink-0"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
                <div className="flex items-center gap-2 min-w-0 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                  <button
                    type="button"
                    onClick={() => setTreeOpen(prev => !prev)}
                    className="w-7 h-7 rounded-md flex items-center justify-center shrink-0 cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
                    title={treeOpen ? 'Hide document tree' : 'Show document tree'}
                  >
                    <PanelLeft size={15} />
                  </button>
                  <span className="truncate font-mono">
                    {draft
                      ? (draft.pathTouched ? draft.path : slugifyTitleToPath(draft.title || 'untitled', draft.folderPrefix))
                      : (activeDoc?.path || base.name)}
                  </span>
                </div>

                {/* Right Bar Actions: Read Mode vs Edit Mode */}
                {draft ? (
                  <div className="flex items-center gap-2 shrink-0 text-xs">
                    <button
                      type="button"
                      onClick={() => setShowDocProps(prev => !prev)}
                      className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border cursor-pointer"
                      style={{
                        borderColor: showDocProps ? 'var(--color-primary)' : 'var(--color-border)',
                        color: showDocProps ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                      }}
                    >
                      <SlidersHorizontal size={13} /> Properties
                    </button>
                    <select
                      value={draft.status}
                      onChange={e => setDraft({ ...draft, status: e.target.value as KnowledgeDocStatus })}
                      className="px-2 py-1.5 rounded-lg border text-xs outline-none"
                      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                    >
                      <option value="PUBLISHED">Published</option>
                      <option value="DRAFT">Draft</option>
                    </select>
                    <input
                      value={draft.changeNote}
                      onChange={e => setDraft({ ...draft, changeNote: e.target.value })}
                      placeholder="Change note (optional)"
                      className="hidden xl:block w-44 px-2.5 py-1.5 rounded-lg border text-xs outline-none"
                      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                    />
                    <button
                      type="button"
                      disabled={savingDoc}
                      onClick={() => {
                        setDraft(null);
                        setConflictServerDoc(null);
                        setSaveError('');
                      }}
                      className="px-2.5 py-1.5 rounded-lg border cursor-pointer"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                    >
                      Cancel
                    </button>
                    <button
                      type="button"
                      disabled={savingDoc}
                      onClick={() => handleSaveDraft()}
                      className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg font-medium text-white cursor-pointer disabled:opacity-60"
                      style={{ background: 'var(--color-primary)' }}
                    >
                      {savingDoc && <Loader2 size={13} className="animate-spin" />}
                      {draft.isNew ? 'Create' : 'Save'}
                    </button>
                  </div>
                ) : activeDoc ? (
                  <div className="flex items-center gap-1.5 shrink-0 text-xs">
                    {copiedCitation && (
                      <span className="text-[11px] font-medium px-2" style={{ color: 'var(--color-success)' }}>
                        Copied citation
                      </span>
                    )}
                    <button
                      type="button"
                      onClick={() => setRightDrawer(prev => prev === 'insights' ? null : 'insights')}
                      className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border cursor-pointer"
                      style={{
                        borderColor: rightDrawer === 'insights' ? 'var(--color-primary)' : 'var(--color-border)',
                        color: rightDrawer === 'insights' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                      }}
                    >
                      <Activity size={13} /> Insights
                    </button>
                    <button
                      type="button"
                      onClick={() => setRightDrawer(prev => prev === 'history' ? null : 'history')}
                      className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border cursor-pointer"
                      style={{
                        borderColor: rightDrawer === 'history' ? 'var(--color-primary)' : 'var(--color-border)',
                        color: rightDrawer === 'history' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                      }}
                    >
                      <History size={13} /> v{activeDoc.version}
                    </button>
                    {canEdit && activeDoc.managed_by === 'NATIVE' && !isViewingHistorical && (
                      <button
                        type="button"
                        onClick={() => beginEditExisting(activeDoc)}
                        className="inline-flex items-center gap-1 px-3 py-1.5 rounded-lg font-medium text-white cursor-pointer"
                        style={{ background: 'var(--color-primary)' }}
                      >
                        <Pencil size={13} /> Edit
                      </button>
                    )}
                    <div className="relative" ref={moreRef}>
                      <button
                        type="button"
                        onClick={() => setMoreMenuOpen(prev => !prev)}
                        className="p-1.5 rounded-lg border cursor-pointer"
                        style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                        aria-label="More document actions"
                      >
                        <MoreHorizontal size={15} />
                      </button>
                      {moreMenuOpen && (
                        <div
                          className="absolute right-0 top-full mt-1 w-48 rounded-xl border shadow-xl z-30 p-1 text-xs"
                          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
                        >
                          <button
                            type="button"
                            onClick={handleCopyCitation}
                            className="w-full flex items-center gap-2 px-2.5 py-1.5 rounded-lg hover:bg-[var(--color-bg-tertiary)] cursor-pointer text-left"
                          >
                            <Copy size={13} /> Copy Citation Ref
                          </button>
                          {canAdmin && activeDoc.managed_by === 'NATIVE' && !isViewingHistorical && (
                            <button
                              type="button"
                              onClick={handleTogglePin}
                              className="w-full flex items-center gap-2 px-2.5 py-1.5 rounded-lg hover:bg-[var(--color-bg-tertiary)] cursor-pointer text-left"
                            >
                              <Pin size={13} /> {activeDoc.pinned ? 'Unpin Document' : 'Pin as Required Reading'}
                            </button>
                          )}
                          {canEdit && activeDoc.managed_by === 'NATIVE' && (
                            <button
                              type="button"
                              onClick={() => handleArchiveDoc(activeDoc.id)}
                              className="w-full flex items-center gap-2 px-2.5 py-1.5 rounded-lg hover:bg-[var(--color-bg-tertiary)] cursor-pointer text-left"
                              style={{ color: 'var(--color-error)' }}
                            >
                              <Archive size={13} /> Archive Document
                            </button>
                          )}
                        </div>
                      )}
                    </div>
                  </div>
                ) : null}
              </div>

              {/* Document Canvas */}
              <div className="flex-1 overflow-y-auto px-6 sm:px-10 py-7">
                <div className="max-w-[780px] mx-auto space-y-4">
                  {/* Empty State (no docs in space and not creating) */}
                  {!draft && !docLoading && !activeDoc && !docError && (
                    <div className="py-20 text-center space-y-3">
                      <BookOpen size={30} className="mx-auto opacity-45" style={{ color: 'var(--color-text-secondary)' }} />
                      <div className="text-base font-medium">This space has no documents yet</div>
                      <p className="text-xs max-w-md mx-auto" style={{ color: 'var(--color-text-secondary)' }}>
                        Create a NATIVE document right here, or sync a Git repository using <code>core-ai-cli knowledge sync</code> from Space Settings.
                      </p>
                      {canEdit && (
                        <button
                          type="button"
                          onClick={() => beginNewDocument('/')}
                          className="inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
                          style={{ background: 'var(--color-primary)' }}
                        >
                          <Plus size={15} /> New Document
                        </button>
                      )}
                    </div>
                  )}

                  {docLoading && (
                    <div className="py-16 flex items-center justify-center gap-2 text-sm" style={{ color: 'var(--color-text-secondary)' }}>
                      <Loader2 size={16} className="animate-spin" /> Loading document...
                    </div>
                  )}

                  {docError && (
                    <div className="p-3.5 rounded-xl border text-sm"
                      style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
                      {docError}
                    </div>
                  )}

                  {/* IN-PLACE EDIT / CREATE MODE */}
                  {draft && (
                    <div className="space-y-4">
                      {saveError && (
                        <div className="p-3.5 rounded-xl border text-xs space-y-2.5"
                          style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
                          <div className="font-medium flex items-center gap-1.5">
                            <AlertTriangle size={14} /> {saveError}
                          </div>
                          {conflictServerDoc && (
                            <div className="space-y-2 text-[var(--color-text)]">
                              <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>
                                Server is now at <strong>v{conflictServerDoc.version}</strong> (updated by {conflictServerDoc.updated_by}).
                                Review differences below before deciding:
                              </div>
                              <div className="max-h-48 overflow-y-auto rounded-lg border p-2.5 font-mono text-[11px] leading-5"
                                style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
                                {conflictLines.slice(0, 80).map((line, idx) => (
                                  <div
                                    key={idx}
                                    className="px-1 rounded"
                                    style={{
                                      background: line.kind === 'server'
                                        ? 'var(--color-error-bg)'
                                        : line.kind === 'yours'
                                          ? 'var(--color-success-bg)'
                                          : undefined,
                                    }}
                                  >
                                    {line.kind === 'server' ? '- [server] ' : line.kind === 'yours' ? '+ [yours]  ' : '  '}
                                    {line.text}
                                  </div>
                                ))}
                              </div>
                              <div className="flex gap-2">
                                <button
                                  type="button"
                                  onClick={() => {
                                    setActiveDoc(conflictServerDoc);
                                    beginEditExisting(conflictServerDoc);
                                  }}
                                  className="px-3 py-1.5 rounded-lg border text-xs cursor-pointer"
                                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}
                                >
                                  Discard &amp; Reload v{conflictServerDoc.version}
                                </button>
                                <button
                                  type="button"
                                  disabled={savingDoc}
                                  onClick={() => handleSaveDraft(conflictServerDoc.version)}
                                  className="px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer"
                                  style={{ background: 'var(--color-primary)' }}
                                >
                                  Save My Version Over v{conflictServerDoc.version}
                                </button>
                              </div>
                            </div>
                          )}
                        </div>
                      )}

                      {/* Inline Document Title */}
                      <input
                        autoFocus={draft.isNew}
                        value={draft.title}
                        onChange={e => {
                          const nextTitle = e.target.value;
                          setDraft(prev => prev ? {
                            ...prev,
                            title: nextTitle,
                            path: prev.pathTouched ? prev.path : slugifyTitleToPath(nextTitle, prev.folderPrefix),
                          } : prev);
                        }}
                        placeholder="Document title..."
                        className="w-full text-2xl font-bold tracking-tight bg-transparent outline-none pb-2 border-b"
                        style={{ borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                      />

                      {/* Collapsible Document Properties (Path, Type, Stale Date, Pinned) */}
                      {showDocProps && (
                        <div className="p-3.5 rounded-xl border grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 text-xs"
                          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
                          <div className="sm:col-span-2">
                            <label className="block mb-1 font-medium" style={{ color: 'var(--color-text-secondary)' }}>Path</label>
                            <input
                              value={draft.path}
                              onChange={e => setDraft({ ...draft, path: e.target.value, pathTouched: true })}
                              className="w-full px-2.5 py-1.5 rounded-lg border font-mono text-xs outline-none"
                              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                            />
                          </div>
                          <div>
                            <label className="block mb-1 font-medium" style={{ color: 'var(--color-text-secondary)' }}>Type</label>
                            <select
                              value={draft.docType}
                              onChange={e => setDraft({ ...draft, docType: e.target.value })}
                              className="w-full px-2.5 py-1.5 rounded-lg border text-xs outline-none"
                              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                            >
                              {KNOWLEDGE_DOC_TYPES.map(t => <option key={t} value={t}>{t}</option>)}
                            </select>
                          </div>
                          <div>
                            <label className="block mb-1 font-medium" style={{ color: 'var(--color-text-secondary)' }}>Verify By</label>
                            <input
                              type="date"
                              value={draft.staleAfter}
                              onChange={e => setDraft({ ...draft, staleAfter: e.target.value })}
                              className="w-full px-2.5 py-1.5 rounded-lg border text-xs outline-none"
                              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                            />
                          </div>
                          {canAdmin && (
                            <label className="sm:col-span-4 flex items-center gap-2 pt-1 cursor-pointer">
                              <input
                                type="checkbox"
                                checked={draft.pinned}
                                onChange={e => setDraft({ ...draft, pinned: e.target.checked })}
                              />
                              <Pin size={12} style={{ color: 'var(--color-primary)' }} />
                              <span>Pin as required reading (injected into Server Chat within space pinned budget)</span>
                            </label>
                          )}
                        </div>
                      )}

                      {/* WYSIWYG + Markdown Source Editor */}
                      <Suspense fallback={
                        <div className="py-12 text-center text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                          Loading editor...
                        </div>
                      }>
                        <MarkdownWysiwygEditor
                          docKey={draft.isNew ? 'new' : `${activeDoc?.id}:${activeDoc?.version}`}
                          value={draft.content}
                          onChange={md => setDraft(prev => prev ? { ...prev, content: md } : prev)}
                          mode={editorSyntax}
                          onModeChange={setEditorSyntax}
                          documents={documents}
                        />
                      </Suspense>
                    </div>
                  )}

                  {/* READING MODE */}
                  {!draft && !docLoading && activeDoc && (
                    <div className="space-y-4">
                      {/* Historical Revision Banner */}
                      {isViewingHistorical && (
                        <div className="px-3.5 py-2.5 rounded-xl border text-xs flex flex-wrap items-center justify-between gap-2"
                          style={{ borderColor: 'var(--color-primary)', background: 'var(--color-primary-bg)' }}>
                          <span>Viewing historical revision <strong>v{activeDoc.version}</strong> (latest is v{activeDoc.current_version}).</span>
                          <button
                            type="button"
                            onClick={() => loadDocument(activeDoc.id)}
                            className="underline font-medium cursor-pointer"
                            style={{ color: 'var(--color-primary)' }}
                          >
                            Return to latest v{activeDoc.current_version}
                          </button>
                        </div>
                      )}

                      {/* EXTERNAL Read-Only Banner */}
                      {activeDoc.managed_by === 'EXTERNAL' && (
                        <div className="px-3.5 py-2.5 rounded-xl border text-xs flex flex-wrap items-center justify-between gap-2"
                          style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
                          <span className="flex items-center gap-1.5">
                            <Link2 size={13} style={{ color: 'var(--color-text-secondary)' }} />
                            Synced read-only mirror ({activeDoc.source_ref || 'EXTERNAL'}
                            {activeDoc.source_version ? ` · sync #${activeDoc.source_version}` : ''})
                          </span>
                          {activeDoc.source_url && (
                            <a
                              href={activeDoc.source_url}
                              target="_blank"
                              rel="noopener noreferrer"
                              className="inline-flex items-center gap-1 underline"
                              style={{ color: 'var(--color-primary)' }}
                            >
                              Edit in source <ExternalLink size={12} />
                            </a>
                          )}
                        </div>
                      )}

                      {/* Stale Warning Banner */}
                      {activeDoc.stale && !isViewingHistorical && (
                        <div className="px-3.5 py-2.5 rounded-xl border text-xs flex flex-wrap items-center justify-between gap-2"
                          style={{ borderColor: 'var(--color-warning)', background: 'var(--color-warning-bg)' }}>
                          <span className="flex items-center gap-1.5">
                            <Clock size={14} style={{ color: 'var(--color-warning)' }} />
                            Past verification date ({activeDoc.stale_after}). Confirm if still accurate to extend without creating noise edits.
                          </span>
                          {canEdit && (
                            <button
                              type="button"
                              disabled={verifying}
                              onClick={() => handleVerifyDoc(activeDoc.id)}
                              className="px-2.5 py-1 rounded-lg font-medium cursor-pointer"
                              style={{ background: 'var(--color-warning)', color: 'var(--color-on-warning)' }}
                            >
                              {verifying ? 'Verifying...' : 'Confirm Still Valid'}
                            </button>
                          )}
                        </div>
                      )}

                      {/* Document Title */}
                      <div className="flex items-center gap-2 flex-wrap">
                        <h1 className="text-2xl font-bold tracking-tight">{activeDoc.title}</h1>
                        {activeDoc.pinned && (
                          <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-medium"
                            style={{ background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }}>
                            <Pin size={11} /> Pinned
                          </span>
                        )}
                        {activeDoc.status === 'DRAFT' && (
                          <span className="px-2 py-0.5 rounded-full text-[11px]"
                            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                            Draft
                          </span>
                        )}
                      </div>

                      {/* Conditional 1-Line Live Registry Status Bar */}
                      {liveRegistry && (
                        <div
                          className="px-3 py-2 rounded-xl border text-xs flex flex-wrap items-center justify-between gap-2"
                          style={{
                            borderColor: liveRegistry.found ? 'var(--color-border)' : 'var(--color-warning)',
                            background: liveRegistry.found ? 'var(--color-bg-secondary)' : 'var(--color-warning-bg)',
                          }}
                        >
                          <div className="flex items-center gap-2 flex-wrap">
                            {liveRegistry.kind === 'agent' ? <Bot size={14} /> : <Sparkles size={14} />}
                            {liveRegistry.found ? (
                              <>
                                <span className="px-1.5 py-0.5 rounded-full text-[10px] font-medium"
                                  style={{ background: 'var(--color-success-bg)', color: 'var(--color-success)' }}>
                                  Live in Registry
                                </span>
                                <span className="font-mono font-medium">{liveRegistry.name}</span>
                                {liveRegistry.detail && (
                                  <span style={{ color: 'var(--color-text-secondary)' }}>· {liveRegistry.detail}</span>
                                )}
                              </>
                            ) : (
                              <span>
                                <strong>{liveRegistry.name}</strong> was not found in the live Registry — this handbook may be outdated.
                              </span>
                            )}
                          </div>
                          {liveRegistry.found && liveRegistry.id && (
                            <button
                              type="button"
                              onClick={() => navigate(`/${liveRegistry.kind === 'agent' ? 'agents' : 'skills'}/${encodeURIComponent(liveRegistry.id!)}`)}
                              className="underline cursor-pointer shrink-0"
                              style={{ color: 'var(--color-primary)' }}
                            >
                              Open {liveRegistry.kind === 'agent' ? 'Agent' : 'Skill'} →
                            </button>
                          )}
                        </div>
                      )}

                      {/* Compact 1-Line Metadata + Micro Insights Link */}
                      <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xs pb-3 border-b"
                        style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                        <span>Updated {formatRelative(activeDoc.updated_at)} by {activeDoc.updated_by}</span>
                        <span>·</span>
                        <span>v{activeDoc.version}</span>
                        <span>·</span>
                        <span>{activeSummary?.read_count ?? 0} reads</span>
                        <span>·</span>
                        <button
                          type="button"
                          onClick={() => setRightDrawer('insights')}
                          className="underline cursor-pointer"
                          style={{ color: 'var(--color-primary)' }}
                        >
                          Document insights
                        </button>
                      </div>

                      {/* Rendered Markdown Body */}
                      <article className="knowledge-prose">
                        <ReactMarkdown
                          remarkPlugins={[remarkGfm]}
                          rehypePlugins={[[rehypeSanitize, chatSanitizeSchema]]}
                          components={{
                            a: ({ href, children, ...props }) => {
                              const linkHref = href || '';
                              const isAgent = linkHref.startsWith('/agents/');
                              const isSkill = linkHref.startsWith('/skills/');
                              if (isAgent || isSkill) {
                                return (
                                  <a
                                    href={linkHref}
                                    onClick={e => handleInternalLinkClick(linkHref, e)}
                                    className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-xs no-underline border align-baseline mx-0.5"
                                    style={{
                                      borderColor: 'var(--color-border)',
                                      background: 'var(--color-bg-tertiary)',
                                      color: 'var(--color-text)',
                                    }}
                                  >
                                    {isAgent ? <Bot size={11} /> : <Sparkles size={11} />}
                                    {children}
                                  </a>
                                );
                              }
                              const isInternal = linkHref.startsWith('/');
                              return (
                                <a
                                  href={linkHref}
                                  target={isInternal ? undefined : '_blank'}
                                  rel={isInternal ? undefined : 'noopener noreferrer'}
                                  onClick={e => isInternal && handleInternalLinkClick(linkHref, e)}
                                  {...props}
                                >
                                  {children}
                                </a>
                              );
                            },
                          }}
                        >
                          {stripLeadingMatchingH1(activeDoc.title, activeDoc.content || '') || '*Empty document.*'}
                        </ReactMarkdown>
                      </article>
                    </div>
                  )}
                </div>
              </div>
            </>
          )}
        </div>

        {/* Slide-over Right Drawer (Insights / Revision History — hidden by default) */}
        {rightDrawer && activeDoc && (
          <aside
            data-testid="knowledge-right-drawer"
            className="w-[320px] shrink-0 border-l flex flex-col overflow-hidden"
            style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}
          >
            <div className="h-12 px-4 border-b flex items-center justify-between shrink-0" style={{ borderColor: 'var(--color-border)' }}>
              <span className="text-xs font-semibold">
                {rightDrawer === 'insights' ? 'Document Insights' : 'Revision History'}
              </span>
              <button
                type="button"
                onClick={() => setRightDrawer(null)}
                className="p-1 rounded cursor-pointer"
                style={{ color: 'var(--color-text-secondary)' }}
                aria-label="Close drawer"
              >
                <X size={15} />
              </button>
            </div>

            {rightDrawer === 'insights' ? (
              <div className="flex-1 overflow-y-auto p-4 space-y-4 text-xs">
                <div className="p-3 rounded-xl border space-y-1.5" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
                  <div className="font-semibold">Live Usage &amp; Freshness</div>
                  <div className="flex justify-between">
                    <span style={{ color: 'var(--color-text-secondary)' }}>Reads (L2)</span>
                    <strong>{activeSummary?.read_count ?? 0}</strong>
                  </div>
                  <div className="flex justify-between">
                    <span style={{ color: 'var(--color-text-secondary)' }}>Last Read</span>
                    <span>{activeSummary?.last_read_at ? formatRelative(activeSummary.last_read_at) : 'Never'}</span>
                  </div>
                  <div className="flex justify-between">
                    <span style={{ color: 'var(--color-text-secondary)' }}>Verified At</span>
                    <span>{activeDoc.verified_at ? new Date(activeDoc.verified_at).toLocaleDateString() : 'Not verified'}</span>
                  </div>
                  <div className="flex justify-between">
                    <span style={{ color: 'var(--color-text-secondary)' }}>Stale After</span>
                    <span style={{ color: activeDoc.stale ? 'var(--color-warning)' : undefined }}>
                      {activeDoc.stale_after || 'Never'}
                    </span>
                  </div>
                  <div className="flex justify-between">
                    <span style={{ color: 'var(--color-text-secondary)' }}>Size</span>
                    <span>{activeDoc.char_count} chars</span>
                  </div>
                  {canEdit && (
                    <button
                      type="button"
                      disabled={verifying}
                      onClick={() => handleVerifyDoc(activeDoc.id)}
                      className="mt-2 w-full py-1.5 rounded-lg border font-medium cursor-pointer hover:border-[var(--color-primary)]"
                      style={{ borderColor: 'var(--color-border)' }}
                    >
                      {verifying ? 'Verifying...' : 'Confirm Content Still Valid'}
                    </button>
                  )}
                </div>

                <div className="p-3 rounded-xl border space-y-1.5" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
                  <div className="font-semibold">Citation Reference</div>
                  <div className="font-mono text-[11px] break-all p-2 rounded border"
                    style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
                    {formatCitationRef(base.id, activeDoc.id, activeDoc.version)}
                  </div>
                  <button
                    type="button"
                    onClick={handleCopyCitation}
                    className="w-full py-1.5 rounded-lg border cursor-pointer"
                    style={{ borderColor: 'var(--color-border)' }}
                  >
                    Copy Citation
                  </button>
                </div>

                <div className="p-3 rounded-xl border space-y-1.5" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
                  <div className="flex items-center justify-between">
                    <span className="font-semibold">Attribution &amp; Funnel</span>
                    <span className="text-[10px] px-1.5 py-0.5 rounded-full"
                      style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                      Phase 4
                    </span>
                  </div>
                  <p className="leading-relaxed" style={{ color: 'var(--color-text-secondary)' }}>
                    Per-version L1 Surfaced → L2 Read → L3 Cited → L4 Clicked funnel, SessionFeedback thumbs up/down,
                    and sampled LLM attribution (grounded / used / helpful) populate here once retrieval telemetry is active.
                  </p>
                </div>
              </div>
            ) : (
              <div className="flex-1 overflow-y-auto p-3 space-y-2 text-xs">
                {revisionsLoading ? (
                  <div className="py-8 text-center" style={{ color: 'var(--color-text-secondary)' }}>Loading revisions...</div>
                ) : revisions.length === 0 ? (
                  <div className="py-8 text-center" style={{ color: 'var(--color-text-muted)' }}>No revisions recorded.</div>
                ) : (
                  revisions.map(rev => {
                    const isCurrentViewed = activeDoc.version === rev.version;
                    return (
                      <button
                        key={rev.version}
                        type="button"
                        onClick={() => loadDocument(activeDoc.id, rev.version === activeDoc.current_version ? undefined : rev.version)}
                        className="w-full text-left p-3 rounded-xl border space-y-1 cursor-pointer transition-colors"
                        style={{
                          borderColor: isCurrentViewed ? 'var(--color-primary)' : 'var(--color-border)',
                          background: isCurrentViewed ? 'var(--color-primary-bg)' : 'var(--color-bg)',
                        }}
                      >
                        <div className="flex items-center justify-between">
                          <strong>v{rev.version}{rev.version === activeDoc.current_version ? ' (latest)' : ''}</strong>
                          <span style={{ color: 'var(--color-text-muted)' }}>{formatDateTime(rev.changed_at)}</span>
                        </div>
                        <div style={{ color: 'var(--color-text-secondary)' }}>
                          {rev.changed_by}{rev.change_note ? ` · ${rev.change_note}` : ''}
                        </div>
                        {rev.source_ref && (
                          <div className="font-mono text-[10px]" style={{ color: 'var(--color-text-muted)' }}>
                            {rev.source_ref}
                          </div>
                        )}
                      </button>
                    );
                  })
                )}
              </div>
            )}
          </aside>
        )}
      </div>
    </div>
  );
}
