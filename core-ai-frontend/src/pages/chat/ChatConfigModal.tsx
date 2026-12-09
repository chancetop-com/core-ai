import { useState, useEffect, useCallback } from 'react';
import { X, Search, Check, Loader2, Wrench, Sparkles, Users, Database, BookOpen, Globe, Lock, ChevronDown, ChevronRight, Plus, Trash2 } from 'lucide-react';
import { api } from '../../api/client';
import type { ToolRegistryView, SkillDefinition, AgentDefinition, DatasetView, ApiAppView, ApiServiceView, McpToolInfo, AgentDatasetConfig, AgentKnowledgeConfig } from '../../api/client';
import { knowledgeApi, type KnowledgeBaseView } from '../../api/knowledge';

type TabKey = 'tools' | 'skills' | 'subagents' | 'dataset' | 'knowledge';

export interface DatasetConfigDraft extends AgentDatasetConfig {
  // extends AgentDatasetConfig with runtime-only key for React reconciliation
  _key: string;
}

interface ChatConfigModalProps {
  // Tools
  availableTools: ToolRegistryView[];
  toolsLoading: boolean;
  loadedToolIds: Set<string>;
  preToolIds: Set<string>;
  selectedToolIds: Set<string>;
  onToggleTool: (id: string) => void;
  onLoadTools: () => void;
  fetchTools: () => void;

  // Skills
  availableSkills: SkillDefinition[];
  skillsLoading: boolean;
  loadedSkillIds: Set<string>;
  preSkillIds: Set<string>;
  selectedSkillIds: Set<string>;
  onToggleSkill: (id: string) => void;
  onLoadSkills: () => void;

  // Subagents
  agents: AgentDefinition[];
  selectedAgentId: string;
  loadedSubAgentIds: Set<string>;
  preSubAgentIds: Set<string>;
  selectedAgentIds: Set<string>;
  onToggleAgent: (id: string) => void;
  onLoadAgents: () => void;

  // Datasets — full editor for session-level override
  draftDatasetConfigs: DatasetConfigDraft[];
  onUpdateDatasetConfigs: (configs: DatasetConfigDraft[]) => void;

  // Knowledge spaces mounted on the chat session
  selectedKnowledgeConfigs?: AgentKnowledgeConfig[];
  onToggleKnowledge?: (id: string) => void;
  onToggleKnowledgePropose?: (id: string) => void;
  knowledgeReadOnly?: boolean;

  onClose: () => void;
}

const TABS: { key: TabKey; label: string; icon: React.ReactNode; color: string; count: number }[] = [
  { key: 'tools', label: 'Tools', icon: <Wrench size={16} />, color: '#f59e0b', count: 0 },
  { key: 'skills', label: 'Skills', icon: <Sparkles size={16} />, color: '#f59e0b', count: 0 },
  { key: 'subagents', label: 'Subagents', icon: <Users size={16} />, color: '#8b5cf6', count: 0 },
  { key: 'dataset', label: 'Dataset', icon: <Database size={16} />, color: '#3b82f6', count: 0 },
  { key: 'knowledge', label: 'Knowledge', icon: <BookOpen size={16} />, color: '#6366f1', count: 0 },
];

function countUniqueIds(...sets: Set<string>[]): number {
  const ids = new Set<string>();
  for (const set of sets) {
    for (const id of set) ids.add(id);
  }
  return ids.size;
}

export default function ChatConfigModal(props: ChatConfigModalProps) {
  const { onClose } = props;
  const [activeTab, setActiveTab] = useState<TabKey>('tools');

  useEffect(() => {
    const handler = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [onClose]);

  const tabCounts: Record<TabKey, number> = {
    tools: countUniqueIds(props.loadedToolIds, props.preToolIds, props.selectedToolIds),
    skills: countUniqueIds(props.loadedSkillIds, props.preSkillIds, props.selectedSkillIds),
    subagents: countUniqueIds(props.loadedSubAgentIds, props.preSubAgentIds, props.selectedAgentIds),
    dataset: props.draftDatasetConfigs.length,
    knowledge: (props.selectedKnowledgeConfigs ?? []).length,
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center" style={{ background: 'rgba(0,0,0,0.5)' }}
      onClick={onClose}>
      <div className="rounded-2xl shadow-2xl flex flex-col overflow-hidden"
        style={{ width: 'min(640px, 92vw)', maxHeight: '85vh', background: 'var(--color-bg)', border: '1px solid var(--color-border)' }}
        onClick={e => e.stopPropagation()}>

        {/* Header */}
        <div className="flex items-center justify-between px-5 py-3 border-b" style={{ borderColor: 'var(--color-border)' }}>
          <h2 className="text-base font-semibold">Agent Configuration</h2>
          <button onClick={onClose} className="p-1.5 rounded-lg cursor-pointer" style={{ color: 'var(--color-text-secondary)' }}>
            <X size={18} />
          </button>
        </div>

        {/* Tabs */}
        <div className="flex border-b" style={{ borderColor: 'var(--color-border)' }}>
          {TABS.map(tab => (
            <button
              key={tab.key}
              onClick={() => setActiveTab(tab.key)}
              className="flex items-center gap-1.5 px-4 py-2.5 text-sm font-medium cursor-pointer transition-colors relative"
              style={{
                color: activeTab === tab.key ? 'var(--color-text)' : 'var(--color-text-secondary)',
                borderBottom: activeTab === tab.key ? `2px solid var(--color-primary)` : '2px solid transparent',
              }}>
              {tab.icon}
              <span>{tab.label}</span>
              {tabCounts[tab.key] > 0 && (
                <span className="text-[10px] px-1.5 py-0.5 rounded-full" style={{
                  background: activeTab === tab.key ? 'var(--color-primary)' + '20' : 'var(--color-bg-tertiary)',
                  color: activeTab === tab.key ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                }}>{tabCounts[tab.key]}</span>
              )}
            </button>
          ))}
        </div>

        {/* Tab Content */}
        <div className="flex-1 overflow-auto" style={{ maxHeight: '60vh' }}>
          {activeTab === 'tools' && <ToolsTab {...props} />}
          {activeTab === 'skills' && <SkillsTab {...props} />}
          {activeTab === 'subagents' && <SubAgentsTab {...props} />}
          {activeTab === 'dataset' && <DatasetTab {...props} />}
          {activeTab === 'knowledge' && (
            <KnowledgeTab
              selectedConfigs={props.selectedKnowledgeConfigs ?? []}
              onToggle={props.onToggleKnowledge}
              onTogglePropose={props.onToggleKnowledgePropose}
              readOnly={Boolean(props.knowledgeReadOnly)}
            />
          )}
        </div>

        {/* Footer */}
        <div className="flex items-center justify-between px-5 py-3 border-t"
          style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
          <span className="text-xs" style={{ color: 'var(--color-text-muted)' }}>
            {tabCounts[activeTab] > 0 ? `${tabCounts[activeTab]} selected` : `Configure ${activeTab}`}
          </span>
          <div className="flex gap-2">
            <button onClick={onClose}
              className="px-4 py-2 rounded-lg text-sm cursor-pointer"
              style={{ background: 'transparent', color: 'var(--color-text-secondary)', border: '1px solid var(--color-border)' }}>
              Done
            </button>
            {activeTab !== 'dataset' && activeTab !== 'knowledge' && (
              <button
                onClick={() => {
                  if (activeTab === 'tools') props.onLoadTools();
                  else if (activeTab === 'skills') props.onLoadSkills();
                  else if (activeTab === 'subagents') props.onLoadAgents();
                }}
                disabled={
                  (activeTab === 'tools' && props.selectedToolIds.size === 0) ||
                  (activeTab === 'skills' && props.selectedSkillIds.size === 0) ||
                  (activeTab === 'subagents' && props.selectedAgentIds.size === 0)
                }
                className="px-4 py-2 rounded-lg text-sm font-medium cursor-pointer disabled:opacity-40"
                style={{ background: 'var(--color-primary)', color: 'white' }}>
                Load
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

/* ======================== Tools Tab ======================== */

function ToolsTab(props: ChatConfigModalProps) {
  const [showBuiltin, setShowBuiltin] = useState(false);
  const [showSelfHarness, setShowSelfHarness] = useState(false);
  const [showMcp, setShowMcp] = useState(false);
  const [showApi, setShowApi] = useState(false);
  const [apiApps, setApiApps] = useState<ApiAppView[]>([]);
  const [apiAppsLoaded, setApiAppsLoaded] = useState(false);
  const [expandedApp, setExpandedApp] = useState<string | null>(null);
  const [expandedService, setExpandedService] = useState<string | null>(null);
  const [appServices, setAppServices] = useState<Record<string, ApiServiceView[]>>({});
  const [mcpServerTools, setMcpServerTools] = useState<Record<string, McpToolInfo[]>>({});
  const [expandedMcpServer, setExpandedMcpServer] = useState<string | null>(null);

  const isIdActive = (id: string) => props.selectedToolIds.has(id) || props.loadedToolIds.has(id) || props.preToolIds.has(id);

  // A MCP server is active if itself or any of its sub-tools (mcp-tool:serverId:name) is active.
  const isMcpServerActive = (serverId: string) =>
    isIdActive(serverId)
    || Array.from(props.selectedToolIds).some(id => id.startsWith(`mcp-tool:${serverId}:`))
    || Array.from(props.loadedToolIds).some(id => id.startsWith(`mcp-tool:${serverId}:`))
    || Array.from(props.preToolIds).some(id => id.startsWith(`mcp-tool:${serverId}:`));

  // Prioritize active tools/servers so they show first; sort is stable.
  const builtinTools = props.availableTools
    .filter(t => t.type === 'BUILTIN' && t.id !== 'builtin-service-api' && t.category !== 'Self Harness')
    .sort((a, b) => Number(isIdActive(b.id)) - Number(isIdActive(a.id)));
  const selfHarnessTools = props.availableTools
    .filter(t => t.category === 'Self Harness')
    .sort((a, b) => Number(isIdActive(b.id)) - Number(isIdActive(a.id)));
  const mcpTools = props.availableTools
    .filter(t => t.type === 'MCP')
    .sort((a, b) => Number(isMcpServerActive(b.id)) - Number(isMcpServerActive(a.id)));

  const loadApiApps = useCallback(async () => {
    if (apiAppsLoaded) return;
    try {
      const res = await api.tools.listApiApps();
      setApiApps(res.apps || []);
      setApiAppsLoaded(true);
    } catch (e) { console.error('Failed to load API apps:', e); }
  }, [apiAppsLoaded]);

  const loadAppServices = useCallback(async (appName: string) => {
    if (appServices[appName]) return;
    try {
      const res = await api.tools.listApiAppServices(appName);
      setAppServices(prev => ({ ...prev, [appName]: res.services || [] }));
    } catch (e) { console.error('Failed to load services:', e); }
  }, [appServices]);

  const loadMcpServerTools = async (serverId: string) => {
    if (mcpServerTools[serverId]) return;
    try {
      const res = await api.tools.listMcpServerTools(serverId);
      setMcpServerTools(prev => ({ ...prev, [serverId]: res.tools || [] }));
    } catch (e) { console.error('Failed to load MCP server tools:', serverId, e); }
  };

  useEffect(() => { props.fetchTools(); }, []); // eslint-disable-line react-hooks/exhaustive-deps

  if (props.toolsLoading) {
    return (
      <div className="flex items-center justify-center py-12 gap-2" style={{ color: 'var(--color-text-secondary)' }}>
        <Loader2 size={18} className="animate-spin" /> <span className="text-sm">Loading tools...</span>
      </div>
    );
  }

  return (
    <div className="p-4 space-y-2">
      {/* Builtin */}
      <ToolGroupSection title="Builtin" color="#f59e0b"
        count={builtinTools.filter(t => isIdActive(t.id)).length} total={builtinTools.length}
        open={showBuiltin} onToggle={() => setShowBuiltin(!showBuiltin)}>
        {builtinTools.map(t => (
          <ToolCheckItem key={t.id} name={t.name} description={t.description}
            state={props.loadedToolIds.has(t.id) ? 'loaded' : props.preToolIds.has(t.id) ? 'pending' : props.selectedToolIds.has(t.id) ? 'selected' : 'none'}
            color="#f59e0b"
            onToggle={() => !props.loadedToolIds.has(t.id) && props.onToggleTool(t.id)} />
        ))}
      </ToolGroupSection>

      {/* Self Harness */}
      <ToolGroupSection title="Self Harness" color="#06b6d4"
        count={selfHarnessTools.filter(t => isIdActive(t.id)).length} total={selfHarnessTools.length}
        open={showSelfHarness} onToggle={() => setShowSelfHarness(!showSelfHarness)}>
        {selfHarnessTools.map(t => (
          <ToolCheckItem key={t.id} name={t.name} description={t.description}
            state={props.loadedToolIds.has(t.id) ? 'loaded' : props.preToolIds.has(t.id) ? 'pending' : props.selectedToolIds.has(t.id) ? 'selected' : 'none'}
            color="#06b6d4"
            onToggle={() => !props.loadedToolIds.has(t.id) && props.onToggleTool(t.id)} />
        ))}
      </ToolGroupSection>

      {/* MCP */}
      <ToolGroupSection title="MCP" color="#8b5cf6"
        count={
          mcpTools.filter(t => isIdActive(t.id)).length +
          Array.from(props.selectedToolIds).filter(id => id.startsWith('mcp-tool:')).length +
          Array.from(props.loadedToolIds).filter(id => id.startsWith('mcp-tool:')).length +
          Array.from(props.preToolIds).filter(id => id.startsWith('mcp-tool:')).length
        }
        total={mcpTools.length}
        open={showMcp} onToggle={() => setShowMcp(!showMcp)}>
        {mcpTools.length === 0 ? (
          <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>No MCP tools available</div>
        ) : mcpTools.map(server => {
          const serverActive = isIdActive(server.id);
          return (
            <div key={server.id} className="border-t first:border-t-0" style={{ borderColor: 'var(--color-border)' }}>
              <div className="flex items-center px-3 py-1.5">
                <button className="flex-1 flex items-center gap-2 text-xs cursor-pointer text-left"
                  onClick={() => {
                    const nextExpanded = expandedMcpServer === server.id ? null : server.id;
                    setExpandedMcpServer(nextExpanded);
                    if (nextExpanded && server.config?.transport !== 'sandbox_hosted') {
                      loadMcpServerTools(server.id);
                    }
                  }}>
                  {expandedMcpServer === server.id ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
                  <span className="font-medium truncate">{server.name}</span>
                </button>
                <button className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                  style={{ background: serverActive ? 'var(--color-bg-tertiary)' : '#8b5cf620', color: serverActive ? 'var(--color-text-secondary)' : '#8b5cf6' }}
                  disabled={serverActive}
                  onClick={() => props.onToggleTool(server.id)}>
                  {props.loadedToolIds.has(server.id) ? 'Loaded' : props.preToolIds.has(server.id) ? 'Pending' : serverActive ? 'Selected' : 'Add All'}
                </button>
              </div>
              {expandedMcpServer === server.id && (
                <div className="pl-6 pb-1">
                  {server.config?.transport === 'sandbox_hosted' ? (
                    <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                      Dynamic MCP — individual tools are not listed here.
                      Use <strong>Add All</strong> to add the entire server.
                    </div>
                  ) : !mcpServerTools[server.id] ? (
                    <div className="px-3 py-1 text-xs flex items-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
                      <Loader2 size={10} className="animate-spin" /> Loading...
                    </div>
                  ) : mcpServerTools[server.id].map(tool => {
                    const toolId = `mcp-tool:${server.id}:${tool.name}`;
                    const toolActive = isIdActive(toolId) || serverActive;
                    return (
                      <div key={tool.name} className="flex items-center justify-between px-3 py-0.5 text-xs hover:bg-[var(--color-bg-tertiary)] rounded">
                        <span className="truncate flex-1">{tool.name}</span>
                        <button className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                          style={{ background: toolActive ? 'var(--color-bg-tertiary)' : '#8b5cf620', color: toolActive ? 'var(--color-text-secondary)' : '#8b5cf6' }}
                          disabled={toolActive}
                          onClick={() => props.onToggleTool(toolId)}>
                          {props.loadedToolIds.has(toolId) ? '✓' : props.preToolIds.has(toolId) ? 'Wait' : toolActive ? 'Added' : 'Add'}
                        </button>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          );
        })}
      </ToolGroupSection>

      {/* Service API */}
      <ToolGroupSection title="Service API" color="#10b981"
        count={
          Array.from(props.selectedToolIds).filter(id => id.startsWith('api-app:') || id.startsWith('api-service:') || id.startsWith('api-operation:')).length +
          Array.from(props.loadedToolIds).filter(id => id.startsWith('api-app:') || id.startsWith('api-service:') || id.startsWith('api-operation:')).length +
          Array.from(props.preToolIds).filter(id => id.startsWith('api-app:') || id.startsWith('api-service:') || id.startsWith('api-operation:')).length
        }
        total={apiApps.length}
        open={showApi} onToggle={() => { setShowApi(!showApi); if (!apiAppsLoaded) loadApiApps(); }}>
        {!apiAppsLoaded ? (
          <div className="px-3 py-2 text-xs flex items-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
            <Loader2 size={12} className="animate-spin" /> Loading...
          </div>
        ) : apiApps.length === 0 ? (
          <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>No API apps available</div>
        ) : apiApps.map(app => {
          const appId = `api-app:${app.name}`;
          const appActive = isIdActive(appId);
          return (
            <div key={app.name} className="border-t first:border-t-0" style={{ borderColor: 'var(--color-border)' }}>
              <div className="flex items-center px-3 py-1.5">
                <button className="flex-1 flex items-center gap-2 text-xs cursor-pointer text-left"
                  onClick={() => { setExpandedApp(expandedApp === app.name ? null : app.name); if (expandedApp !== app.name) loadAppServices(app.name); }}>
                  {expandedApp === app.name ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
                  <span className="font-medium">{app.name}</span>
                  {app.version && <span className="text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>v{app.version}</span>}
                </button>
                <button className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer"
                  style={{ background: appActive ? 'var(--color-bg-tertiary)' : '#10b98120', color: appActive ? 'var(--color-text-secondary)' : '#10b981' }}
                  disabled={appActive}
                  onClick={() => props.onToggleTool(appId)}>
                  {appActive ? 'Added' : 'Add All'}
                </button>
              </div>
              {expandedApp === app.name && (
                <div className="pl-6 pb-1">
                  {!appServices[app.name] ? (
                    <div className="px-3 py-1 text-xs flex items-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
                      <Loader2 size={10} className="animate-spin" /> Loading...
                    </div>
                  ) : appServices[app.name].map(svc => {
                    const svcId = `api-service:${app.name}:${svc.name}`;
                    const svcActive = isIdActive(svcId) || appActive;
                    const svcKey = `${app.name}:${svc.name}`;
                    return (
                      <div key={svc.name}>
                        <div className="flex items-center justify-between px-3 py-1 text-xs hover:bg-[var(--color-bg-tertiary)] rounded">
                          <button className="flex items-center gap-2 flex-1 min-w-0 cursor-pointer text-left"
                            onClick={() => setExpandedService(expandedService === svcKey ? null : svcKey)}>
                            {expandedService === svcKey ? <ChevronDown size={10} /> : <ChevronRight size={10} />}
                            <span className="font-medium truncate">{svc.name}</span>
                            <span className="text-[10px] flex-shrink-0" style={{ color: 'var(--color-text-secondary)' }}>{svc.operation_count} ops</span>
                          </button>
                          <button className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                            style={{ background: svcActive ? 'var(--color-bg-tertiary)' : '#10b98120', color: svcActive ? 'var(--color-text-secondary)' : '#10b981' }}
                            disabled={svcActive}
                            onClick={() => props.onToggleTool(svcId)}>
                            {appActive ? 'App added' : isIdActive(svcId) ? 'Added' : 'Add All'}
                          </button>
                        </div>
                        {expandedService === svcKey && svc.operations && (
                          <div className="pl-6 pb-0.5">
                            {svc.operations.map(op => {
                              const opId = `api-operation:${app.name}:${svc.name}:${op.name}`;
                              const opActive = isIdActive(opId) || svcActive;
                              return (
                                <div key={op.name} className="flex items-center justify-between px-3 py-0.5 text-xs hover:bg-[var(--color-bg-tertiary)] rounded">
                                  <div className="flex items-center gap-2 flex-1 min-w-0">
                                    {op.method && (
                                      <span className="text-[9px] font-mono px-1 rounded flex-shrink-0"
                                        style={{
                                          background: op.method === 'GET' ? '#3b82f615' : op.method === 'POST' ? '#10b98115' : op.method === 'PUT' ? '#f59e0b15' : '#ef444415',
                                          color: op.method === 'GET' ? '#3b82f6' : op.method === 'POST' ? '#10b981' : op.method === 'PUT' ? '#f59e0b' : '#ef4444',
                                        }}>{op.method}</span>
                                    )}
                                    <span className="truncate">{op.name}</span>
                                  </div>
                                  <button className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                                    style={{ background: opActive ? 'var(--color-bg-tertiary)' : '#10b98120', color: opActive ? 'var(--color-text-secondary)' : '#10b981' }}
                                    disabled={opActive}
                                    onClick={() => props.onToggleTool(opId)}>
                                    {opActive ? '✓' : 'Add'}
                                  </button>
                                </div>
                              );
                            })}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          );
        })}
      </ToolGroupSection>
    </div>
  );
}

/* ======================== Skills Tab ======================== */

function SkillsTab(props: ChatConfigModalProps) {
  const [search, setSearch] = useState('');
  const [showAll, setShowAll] = useState(false);
  const MAX_VISIBLE = 5;

  const isSkillActive = (id: string) =>
    props.loadedSkillIds.has(id) || props.preSkillIds.has(id) || props.selectedSkillIds.has(id);

  // Prioritize active (selected/pending/loaded) skills so they show first; sort is stable.
  const filtered = props.availableSkills.filter(s =>
    s.qualified_name.toLowerCase().includes(search.toLowerCase()) ||
    s.description.toLowerCase().includes(search.toLowerCase())
  ).sort((a, b) => Number(isSkillActive(b.id)) - Number(isSkillActive(a.id)));
  const visible = showAll ? filtered : filtered.slice(0, MAX_VISIBLE);

  useEffect(() => {
    if (props.availableSkills.length === 0 && !props.skillsLoading) {
      // trigger fetch via parent if needed
    }
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  if (props.skillsLoading) {
    return (
      <div className="flex items-center justify-center py-12 gap-2" style={{ color: 'var(--color-text-secondary)' }}>
        <Loader2 size={18} className="animate-spin" /> <span className="text-sm">Loading skills...</span>
      </div>
    );
  }

  return (
    <div className="flex flex-col h-full">
      <div className="px-4 py-3 border-b" style={{ borderColor: 'var(--color-border)' }}>
        <div className="flex items-center gap-2 px-3 py-2 rounded-lg"
          style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}>
          <Search size={14} style={{ color: 'var(--color-text-muted)' }} />
          <input
            value={search}
            onChange={e => { setSearch(e.target.value); setShowAll(false); }}
            placeholder="Search skills..."
            className="flex-1 text-sm outline-none"
            style={{ background: 'transparent', color: 'var(--color-text)' }}
          />
        </div>
      </div>
      <div className="flex-1 overflow-auto p-4">
        {filtered.length === 0 ? (
          <div className="text-center py-12 text-sm" style={{ color: 'var(--color-text-secondary)' }}>No skills found</div>
        ) : (
          <div className="flex flex-col gap-1">
            {visible.map(s => {
              const isLoaded = props.loadedSkillIds.has(s.id);
              const isPending = props.preSkillIds.has(s.id);
              const isSelected = props.selectedSkillIds.has(s.id);
              return (
                <button key={s.id}
                  onClick={() => !isLoaded && props.onToggleSkill(s.id)}
                  disabled={isLoaded}
                  className={`flex items-start gap-3 px-3 py-2.5 rounded-lg text-left transition-colors cursor-pointer ${isLoaded ? 'opacity-50 cursor-not-allowed' : 'hover:opacity-90'}`}
                  style={{
                    background: isSelected ? 'var(--color-primary)' + '18' : isPending ? 'var(--color-warning)' + '10' : isLoaded ? 'var(--color-success)' + '10' : 'transparent',
                    border: isSelected ? '1px solid var(--color-primary)' : isPending ? '1px dashed var(--color-warning)' : '1px solid transparent',
                  }}>
                  <div className="mt-0.5 shrink-0 w-4 flex items-center justify-center">
                    {isLoaded ? <span className="text-[10px] px-1 rounded" style={{ color: 'var(--color-success)', background: 'var(--color-success)' + '18' }}>✓</span>
                      : isPending ? <span className="text-[10px] px-1 rounded" style={{ color: 'var(--color-warning)', background: 'var(--color-warning)' + '18' }}>~</span>
                        : isSelected ? <Check size={16} style={{ color: 'var(--color-primary)' }} />
                          : <div className="w-4 h-4 rounded" style={{ border: '1.5px solid var(--color-border)' }} />}
                  </div>
                  <div className="flex-1 min-w-0">
                    <div className="text-sm font-medium" style={{ color: 'var(--color-text)' }}>{s.qualified_name}</div>
                    {s.description && <div className="text-xs mt-0.5 truncate" style={{ color: 'var(--color-text-secondary)' }}>{s.description}</div>}
                    {s.sdk_capabilities && s.sdk_capabilities.length > 0 && (
                      <div className="text-[11px] mt-0.5" style={{ color: 'var(--color-text-muted)' }}>
                        SDK: {s.sdk_capabilities.filter(c => c.supported).map(c => `${c.kind}:${c.path}`).join(' · ')}
                      </div>
                    )}
                  </div>
                </button>
              );
            })}
            {!showAll && filtered.length > MAX_VISIBLE && (
              <button onClick={() => setShowAll(true)}
                className="text-xs py-2 cursor-pointer hover:opacity-80" style={{ color: 'var(--color-primary)' }}>
                Show all {filtered.length} skills...
              </button>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

/* ======================== SubAgents Tab ======================== */

function SubAgentsTab(props: ChatConfigModalProps) {
  const [search, setSearch] = useState('');
  const [showAll, setShowAll] = useState(false);
  const MAX_VISIBLE = 5;

  const items = props.agents.filter(a => a.id !== props.selectedAgentId).map(a => ({
    id: a.id, name: a.name, description: a.description || '', type: a.type,
  }));

  const isAgentActive = (id: string) =>
    props.loadedSubAgentIds.has(id) || props.preSubAgentIds.has(id) || props.selectedAgentIds.has(id);

  // Prioritize active (selected/pending/loaded) agents so they show first; sort is stable.
  const filtered = items.filter(item =>
    item.name.toLowerCase().includes(search.toLowerCase()) ||
    item.description.toLowerCase().includes(search.toLowerCase())
  ).sort((a, b) => Number(isAgentActive(b.id)) - Number(isAgentActive(a.id)));
  const visible = showAll ? filtered : filtered.slice(0, MAX_VISIBLE);

  return (
    <div className="flex flex-col h-full">
      <div className="px-4 py-3 border-b" style={{ borderColor: 'var(--color-border)' }}>
        <div className="flex items-center gap-2 px-3 py-2 rounded-lg"
          style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}>
          <Search size={14} style={{ color: 'var(--color-text-muted)' }} />
          <input
            value={search}
            onChange={e => { setSearch(e.target.value); setShowAll(false); }}
            placeholder="Search agents..."
            className="flex-1 text-sm outline-none"
            style={{ background: 'transparent', color: 'var(--color-text)' }}
          />
        </div>
      </div>
      <div className="flex-1 overflow-auto p-4">
        {filtered.length === 0 ? (
          <div className="text-center py-12 text-sm" style={{ color: 'var(--color-text-secondary)' }}>No agents found</div>
        ) : (
          <div className="flex flex-col gap-1">
            {visible.map(item => {
              const isLoaded = props.loadedSubAgentIds.has(item.id);
              const isPending = props.preSubAgentIds.has(item.id);
              const isSelected = props.selectedAgentIds.has(item.id);
              return (
                <button key={item.id}
                  onClick={() => !isLoaded && props.onToggleAgent(item.id)}
                  disabled={isLoaded}
                  className={`flex items-start gap-3 px-3 py-2.5 rounded-lg text-left transition-colors cursor-pointer ${isLoaded ? 'opacity-50 cursor-not-allowed' : 'hover:opacity-90'}`}
                  style={{
                    background: isSelected ? '#8b5cf618' : isPending ? 'var(--color-warning)' + '10' : isLoaded ? 'var(--color-success)' + '10' : 'transparent',
                    border: isSelected ? '1px solid #8b5cf6' : isPending ? '1px dashed var(--color-warning)' : '1px solid transparent',
                  }}>
                  <div className="mt-0.5 shrink-0 w-4 flex items-center justify-center">
                    {isLoaded ? <span className="text-[10px] px-1 rounded" style={{ color: 'var(--color-success)', background: 'var(--color-success)' + '18' }}>✓</span>
                      : isPending ? <span className="text-[10px] px-1 rounded" style={{ color: 'var(--color-warning)', background: 'var(--color-warning)' + '18' }}>~</span>
                        : isSelected ? <Check size={16} style={{ color: '#8b5cf6' }} />
                          : <div className="w-4 h-4 rounded" style={{ border: '1.5px solid var(--color-border)' }} />}
                  </div>
                  <div className="flex-1 min-w-0">
                    <div className="text-sm font-medium">{item.name}</div>
                    {item.description && <div className="text-xs mt-0.5 truncate" style={{ color: 'var(--color-text-secondary)' }}>{item.description}</div>}
                  </div>
                </button>
              );
            })}
            {!showAll && filtered.length > MAX_VISIBLE && (
              <button onClick={() => setShowAll(true)}
                className="text-xs py-2 cursor-pointer hover:opacity-80" style={{ color: '#8b5cf6' }}>
                Show all {filtered.length} agents...
              </button>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

/* ======================== Dataset Tab ======================== */

function DatasetTab(props: ChatConfigModalProps) {
  const [datasets, setDatasets] = useState<DatasetView[]>([]);
  const [loading, setLoading] = useState(true);
  const [adding, setAdding] = useState(false);
  const [search, setSearch] = useState('');

  useEffect(() => {
    (async () => {
      try {
        const res = await api.datasets.list();
        setDatasets(res.datasets || []);
      } catch (e) { console.error('Failed to load datasets:', e); }
      finally { setLoading(false); }
    })();
  }, []);

  const configs = props.draftDatasetConfigs;
  const boundIds = new Set(configs.map(c => c.dataset_id));
  const availableDatasets = datasets.filter(d => !boundIds.has(d.id));
  const filteredAvailable = availableDatasets.filter(d =>
    d.name.toLowerCase().includes(search.toLowerCase())
  );

  const handleAdd = (datasetId: string) => {
    if (!datasetId) return;
    const newEntry: DatasetConfigDraft = {
      _key: crypto.randomUUID(),
      dataset_id: datasetId,
      permission: 'READ',
      is_output: false,
    };
    props.onUpdateDatasetConfigs([...configs, newEntry]);
    setAdding(false);
    setSearch('');
  };

  const handleRemove = (key: string) => {
    props.onUpdateDatasetConfigs(configs.filter(c => c._key !== key));
  };

  const handlePermissionChange = (key: string, permission: 'READ' | 'WRITE' | 'FULL') => {
    props.onUpdateDatasetConfigs(configs.map(c => c._key === key ? { ...c, permission } : c));
  };

  const handleSetOutput = (key: string) => {
    props.onUpdateDatasetConfigs(configs.map(c => ({
      ...c,
      is_output: c._key === key,
    })));
  };

  if (loading) {
    return (
      <div className="flex items-center justify-center py-12 gap-2" style={{ color: 'var(--color-text-secondary)' }}>
        <Loader2 size={18} className="animate-spin" /> <span className="text-sm">Loading datasets...</span>
      </div>
    );
  }

  return (
    <div className="flex flex-col h-full p-4">
      <div className="text-xs font-medium mb-3" style={{ color: 'var(--color-text-secondary)' }}>
        Session datasets {configs.length > 0 && `(${configs.length})`}
      </div>

      {configs.length > 0 && (
        <div className="space-y-1.5 mb-4">
          {configs.map(cfg => {
            const ds = datasets.find(d => d.id === cfg.dataset_id);
            const label = ds?.name || cfg.dataset_id;
            return (
              <div key={cfg._key} className="flex items-center gap-2 px-3 py-2 rounded-lg text-sm"
                style={{ background: 'var(--color-bg)', border: '1px solid var(--color-border)' }}>
                <span className="w-1.5 h-1.5 rounded-full flex-shrink-0" style={{ background: 'var(--color-primary)' }} />
                <span className="font-medium flex-1 truncate" style={{ color: 'var(--color-text)' }}>{label}</span>
                <select
                  value={cfg.permission}
                  onChange={e => handlePermissionChange(cfg._key, e.target.value as 'READ' | 'WRITE' | 'FULL')}
                  className="text-xs px-1.5 py-0.5 rounded flex-shrink-0 cursor-pointer outline-none"
                  style={{
                    background: 'var(--color-bg-tertiary)',
                    color: 'var(--color-text)',
                    border: '1px solid var(--color-border)',
                  }}>
                  <option value="READ">READ</option>
                  <option value="WRITE">WRITE</option>
                  <option value="FULL">FULL</option>
                </select>
                {cfg.is_output ? (
                  <button onClick={() => handleSetOutput(cfg._key)}
                    className="text-xs px-1.5 py-0.5 rounded flex-shrink-0 cursor-pointer border-none"
                    style={{ background: 'var(--color-primary)', color: '#fff' }}>output</button>
                ) : cfg.permission !== 'READ' ? (
                  <button onClick={() => handleSetOutput(cfg._key)}
                    className="text-xs px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0 bg-transparent border-none"
                    style={{ color: 'var(--color-text-secondary)', border: '1px dashed var(--color-border)' }}>output</button>
                ) : (
                  <span className="text-xs flex-shrink-0" style={{ color: 'var(--color-text-secondary)', opacity: 0.4 }}>—</span>
                )}
                <button onClick={() => handleRemove(cfg._key)}
                  className="flex-shrink-0 cursor-pointer p-0.5 rounded hover:opacity-70 bg-transparent border-none"
                  style={{ color: 'var(--color-text-muted)' }}>
                  <Trash2 size={14} />
                </button>
              </div>
            );
          })}
        </div>
      )}

      {!adding ? (
        <button
          onClick={() => setAdding(true)}
          className="flex items-center gap-1.5 text-xs cursor-pointer hover:opacity-80 px-3 py-2 rounded-lg border-dashed bg-transparent border-none"
          style={{ color: 'var(--color-text-secondary)', border: '1px dashed var(--color-border)' }}>
          <Plus size={14} />
          <span>Add dataset</span>
        </button>
      ) : (
        <div className="space-y-2">
          <div className="flex items-center gap-2 px-3 py-2 rounded-lg"
            style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}>
            <Search size={14} style={{ color: 'var(--color-text-muted)' }} />
            <input
              value={search}
              onChange={e => setSearch(e.target.value)}
              placeholder="Filter datasets..."
              className="flex-1 text-sm outline-none"
              style={{ background: 'transparent', color: 'var(--color-text)' }}
            />
          </div>
          {filteredAvailable.length > 0 ? (
            <div className="max-h-40 overflow-auto space-y-1">
              {filteredAvailable.slice(0, 20).map(ds => (
                <button key={ds.id}
                  onClick={() => handleAdd(ds.id)}
                  className="w-full text-left px-3 py-2 rounded-lg text-sm cursor-pointer hover:opacity-80 bg-transparent border-none"
                  style={{ color: 'var(--color-text)', background: 'var(--color-bg)', border: '1px solid var(--color-border)' }}>
                  <span className="font-medium">{ds.name}</span>
                  {ds.description && (
                    <span className="ml-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>{ds.description}</span>
                  )}
                </button>
              ))}
            </div>
          ) : (
            <div className="text-xs py-3 text-center" style={{ color: 'var(--color-text-muted)' }}>
              {availableDatasets.length === 0 ? 'All datasets already added.' : 'No datasets match your filter.'}
            </div>
          )}
          <button
            onClick={() => { setAdding(false); setSearch(''); }}
            className="text-xs cursor-pointer hover:opacity-80 bg-transparent border-none"
            style={{ color: 'var(--color-text-secondary)' }}>
            Cancel
          </button>
        </div>
      )}
    </div>
  );
}

/* ======================== Shared components ======================== */

function ToolGroupSection({ title, color, count, total, open, onToggle, children }: {
  title: string; color: string; count: number; total: number;
  open: boolean; onToggle: () => void; children: React.ReactNode;
}) {
  return (
    <div className="rounded-lg border" style={{ borderColor: 'var(--color-border)' }}>
      <button className="w-full flex items-center justify-between px-3 py-2 text-xs font-medium cursor-pointer hover:bg-[var(--color-bg-tertiary)] rounded-lg"
        onClick={onToggle}>
        <div className="flex items-center gap-2">
          <span className="w-2 h-2 rounded-full" style={{ background: color }} />
          <span>{title}</span>
          {count > 0 && (
            <span className="text-[10px] px-1 rounded-full" style={{ background: `${color}20`, color }}>{count}</span>
          )}
        </div>
        <div className="flex items-center gap-2">
          <span className="text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>{total} available</span>
          {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
        </div>
      </button>
      {open && (
        <div className="border-t max-h-[220px] overflow-auto" style={{ borderColor: 'var(--color-border)' }}>
          {children}
        </div>
      )}
    </div>
  );
}

function ToolCheckItem({ name, description, state, color, onToggle }: {
  name: string; description?: string; state: 'loaded' | 'pending' | 'selected' | 'none'; color: string; onToggle: () => void;
}) {
  const disabled = state === 'loaded';
  return (
    <label className={`flex items-center gap-2.5 px-3 py-1.5 text-xs ${disabled ? 'opacity-50' : 'cursor-pointer hover:bg-[var(--color-bg-tertiary)]'}`}
      style={{ borderBottom: '1px solid var(--color-border)' }}>
      {state === 'loaded' ? (
        <Check size={14} style={{ color: 'var(--color-success)' }} />
      ) : state === 'pending' ? (
        <Check size={14} style={{ color: 'var(--color-warning)' }} />
      ) : (
        <input type="checkbox" checked={state === 'selected'} onChange={onToggle}
          className="accent-current" style={{ accentColor: color }} />
      )}
      <span className="font-medium flex-1">{name}</span>
      {state === 'loaded' && <span className="text-[10px]" style={{ color: 'var(--color-success)' }}>loaded</span>}
      {state === 'pending' && <span className="text-[10px]" style={{ color: 'var(--color-warning)' }}>pending</span>}
      {description && <span className="text-[10px] truncate max-w-[160px]" style={{ color: 'var(--color-text-secondary)' }}>{description}</span>}
    </label>
  );
}

const MAX_SESSION_KNOWLEDGE_SPACES = 5;

function KnowledgeTab({ selectedConfigs, onToggle, onTogglePropose, readOnly }: {
  selectedConfigs: AgentKnowledgeConfig[];
  onToggle?: (id: string) => void;
  onTogglePropose?: (id: string) => void;
  readOnly: boolean;
}) {
  const [bases, setBases] = useState<KnowledgeBaseView[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [search, setSearch] = useState('');

  useEffect(() => {
    let active = true;
    knowledgeApi.listBases()
      .then(res => {
        if (active) setBases((res.bases || []).filter(b => b.status === 'ACTIVE'));
      })
      .catch(err => {
        if (active) setError(err instanceof Error ? err.message : 'Failed to load knowledge spaces');
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => { active = false; };
  }, []);

  const selectedMap = new Map(selectedConfigs.map(c => [c.knowledge_base_id, c]));
  const filtered = bases.filter(b => {
    const q = search.trim().toLowerCase();
    if (!q) return true;
    return b.name.toLowerCase().includes(q) || (b.description || '').toLowerCase().includes(q);
  });

  return (
    <div className="p-4 space-y-3">
      <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
        {readOnly
          ? 'Knowledge spaces are mounted when a chat starts. Start a new chat to change mounted spaces.'
          : `Mount up to ${MAX_SESSION_KNOWLEDGE_SPACES} knowledge spaces on this chat (in-process search, pinned rules injected each turn).`}
      </div>

      <div className="flex items-center gap-2 px-3 py-1.5 rounded-lg border text-xs"
        style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)' }}>
        <Search size={13} style={{ color: 'var(--color-text-muted)' }} />
        <input
          value={search}
          onChange={e => setSearch(e.target.value)}
          placeholder="Filter knowledge spaces..."
          className="flex-1 bg-transparent outline-none"
          style={{ color: 'var(--color-text)' }}
        />
      </div>

      {error && (
        <div className="text-xs p-2.5 rounded-lg border"
          style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
          {error}
        </div>
      )}

      {loading ? (
        <div className="py-8 flex items-center justify-center gap-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
          <Loader2 size={14} className="animate-spin" /> Loading spaces...
        </div>
      ) : filtered.length === 0 ? (
        <div className="py-8 text-center text-xs" style={{ color: 'var(--color-text-muted)' }}>
          No active knowledge spaces available.
        </div>
      ) : (
        <div className="rounded-lg border divide-y" style={{ borderColor: 'var(--color-border)' }}>
          {filtered.map(base => {
            const cfg = selectedMap.get(base.id);
            const checked = Boolean(cfg);
            const atLimit = !checked && selectedConfigs.length >= MAX_SESSION_KNOWLEDGE_SPACES;
            const disabled = readOnly || atLimit || !onToggle;
            return (
              <div
                key={base.id}
                className={`flex items-start gap-2.5 px-3 py-2.5 text-xs ${disabled ? 'opacity-60' : 'hover:bg-[var(--color-bg-tertiary)]'}`}
              >
                <input
                  type="checkbox"
                  checked={checked}
                  disabled={disabled}
                  onChange={() => onToggle?.(base.id)}
                  className="mt-0.5 cursor-pointer"
                />
                <div className="flex-1 min-w-0 cursor-pointer" onClick={() => !disabled && onToggle?.(base.id)}>
                  <div className="flex items-center gap-1.5 flex-wrap">
                    {base.visibility === 'PUBLIC'
                      ? <Globe size={12} style={{ color: 'var(--color-primary)' }} />
                      : <Lock size={12} style={{ color: 'var(--color-text-secondary)' }} />}
                    <span className="font-medium truncate">{base.name}</span>
                    {base.pinned_paths && base.pinned_paths.length > 0 && (
                      <span className="text-[10px] px-1.5 py-0.5 rounded-full"
                        style={{ background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }}>
                        {base.pinned_paths.length} pinned
                      </span>
                    )}
                  </div>
                  {base.description && (
                    <div className="text-[11px] truncate mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                      {base.description}
                    </div>
                  )}
                </div>
                {checked && (
                  <button
                    type="button"
                    disabled={readOnly || !onTogglePropose}
                    onClick={() => onTogglePropose?.(base.id)}
                    title="Allow the agent to submit partial-patch change proposals to this space (requires editor approval)"
                    className="shrink-0 px-2 py-0.5 rounded-full text-[10px] border cursor-pointer disabled:opacity-60"
                    style={{
                      borderColor: cfg?.allow_propose ? 'var(--color-primary)' : 'var(--color-border)',
                      background: cfg?.allow_propose ? 'var(--color-primary-bg)' : 'transparent',
                      color: cfg?.allow_propose ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                    }}
                  >
                    {cfg?.allow_propose ? 'Propose: ON' : 'Propose: OFF'}
                  </button>
                )}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
