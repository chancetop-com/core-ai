import { useEffect, useState, useRef, useCallback } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import { ArrowLeft, Save, Trash2, Upload, Play, Copy, Check, Code, Download, FileUp, Maximize2, Minimize2, Square, Loader2, ChevronDown, ChevronRight, X, Wrench, Search, Link, Trash, Users, Sparkles, Plus, Database, BookOpen, Globe, Lock, Braces, SlidersHorizontal, Brain, HelpCircle, History, AlertTriangle } from 'lucide-react';
import { api } from '../../api/client';
import type { AgentDefinition, SandboxConfig, SystemPrompt, AgentRun, AgentRunDetail, ToolRegistryView, ToolRef, SkillDefinition, ApiAppView, ApiServiceView, McpToolInfo, AgentDatasetConfig, AgentKnowledgeConfig, GatewayAvailableModel } from '../../api/client';
import { knowledgeApi, type KnowledgeBaseView } from '../../api/knowledge';
import { sessionApi } from '../../api/session';
import type { SseTextChunkEvent, SseErrorEvent } from '../../api/session';
import KeyValueVariablesEditor from '../../components/KeyValueVariablesEditor';
import { useAuth } from '../../api/auth';
import { useCapabilities } from '../../api/capabilities';
import { hasPermission } from '../../api/permissions';
import StatusBadge from '../../components/StatusBadge';
import { agentVersionApi } from '../../api/comparison';
import type { AgentVersion, ComparisonVariantConfig } from '../../api/comparison';
import QualityReportPanel from './QualityReportPanel';
import { ApiError, publishAgent, qualityApi, type QualityReport } from '../../api/quality';
import { findReferenceIssue, qualityMessage, referenceLabel, referenceReason } from './agentHealth';
import { isChatModel } from './modelOptions';
import { unpublishedFieldLabels } from './unpublishedChanges';
import { skillRuntimeGaps, skillSuggestedRefs } from './skillRuntimeRequirements';
import { OutcomeEvaluationCard, OutcomeGuardBadge, OutcomeGuardConfigCard } from './OutcomeEvaluationCard';

const NEW_AGENT_SKELETON: AgentDefinition = {
  id: '', name: '', description: '', display_name: '', system_prompt: '', system_prompt_id: '',
  model: '', multi_modal_model: '', prefer_caption_path: false, temperature: 0.7, thinking_effort: null, max_turns: 100, timeout_seconds: 600,
  tools: [], input_template: '', variables: {},
  system_default: false, type: 'AGENT', response_schema: null,
  created_by: '', status: 'DRAFT', published_at: '', created_at: '', updated_at: '', updated_by: '',
  subagent_ids: [], skill_ids: [],
  dataset_config: [],
  knowledge_config: [],
  enable_memory: false,
};

// self-harness is a builtin tool group; individual tools are referenced as "builtin:self-harness:{toolName}"
const SELF_HARNESS_GROUP_ID = 'builtin:self-harness';
const selfHarnessToolId = (toolName: string) => `${SELF_HARNESS_GROUP_ID}:${toolName}`;
const isSelfHarnessToolId = (id: string) => id.startsWith(`${SELF_HARNESS_GROUP_ID}:`);

// legacy builtin group refs were stored without the "builtin:" prefix (e.g. "builtin-all"),
// while the registry exposes them as "builtin:builtin-all"; normalize on load so the tool
// sections' checkboxes match the selected chips and saving persists the canonical form
const normalizeBuiltinToolRefs = (tools: ToolRef[] | undefined, registry: ToolRegistryView[]): ToolRef[] | undefined => {
  if (!tools || tools.length === 0) return tools;
  return tools.map(t => {
    if (t.type === 'BUILTIN' && t.id && !t.id.startsWith('builtin:') && registry.some(r => r.id === `builtin:${t.id}`)) {
      return { ...t, id: `builtin:${t.id}` };
    }
    return t;
  });
};

const needsBuiltinToolRefNormalization = (tools: ToolRef[] | undefined, registry: ToolRegistryView[]): boolean =>
  !!tools && tools.some(t => t.type === 'BUILTIN' && t.id && !t.id.startsWith('builtin:') && registry.some(r => r.id === `builtin:${t.id}`));

// Version mode renders this exact editor against a saved agent version: the version's label becomes
// the Name field and its executable config fills every other editable field
function versionToEditable(version: AgentVersion): AgentDefinition {
  const config = version.config || {};
  return {
    ...NEW_AGENT_SKELETON,
    id: version.id,
    name: version.label || '',
    description: version.agent_name ? `Version of ${version.agent_name}` : '',
    system_prompt: config.system_prompt || '',
    system_prompt_id: config.system_prompt_id || '',
    model: config.model || '',
    multi_modal_model: config.multi_modal_model || '',
    prefer_caption_path: config.prefer_caption_path ?? false,
    temperature: config.temperature ?? 0.7,
    thinking_effort: (config.thinking_effort as AgentDefinition['thinking_effort']) ?? null,
    max_turns: config.max_turns ?? 100,
    timeout_seconds: config.timeout_seconds ?? 600,
    tools: config.tools || [],
    skill_ids: config.skill_ids || [],
    subagent_ids: config.subagent_ids || [],
    input_template: config.input_template || '',
    variables: config.variables || {},
    response_schema: config.response_schema ?? null,
    enable_memory: config.enable_memory === true,
    sandbox_config: config.sandbox_config as unknown as AgentDefinition['sandbox_config'],
    dataset_config: (config.dataset_config as unknown as AgentDefinition['dataset_config']) || [],
    status: 'DRAFT',
    created_by: version.created_by || '',
    created_at: version.created_at || '',
    updated_at: version.updated_at || '',
    published_at: '',
    updated_by: '',
    system_default: false,
  };
}

function agentUpdatePayload(agent: AgentDefinition) {
  return {
    name: agent.name,
    description: agent.description,
    display_name: agent.display_name,
    type: agent.type,
    system_prompt: agent.system_prompt,
    system_prompt_id: agent.system_prompt_id,
    model: agent.model,
    multi_modal_model: agent.multi_modal_model,
    prefer_caption_path: agent.prefer_caption_path,
    temperature: agent.temperature,
    thinking_effort: agent.thinking_effort,
    max_turns: agent.max_turns,
    timeout_seconds: agent.timeout_seconds,
    tools: agent.tools,
    input_template: agent.input_template,
    variables: agent.variables || {},
    response_schema: agent.response_schema,
    response_schema_strict: agent.response_schema_strict,
    outcome_guard: agent.outcome_guard,
    budget_config: agent.budget_config,
    doom_loop_config: agent.doom_loop_config,
    decide_fail_closed: agent.decide_fail_closed,
    subagent_ids: agent.subagent_ids,
    skill_ids: agent.skill_ids,
    dataset_config: agent.dataset_config,
    knowledge_config: agent.knowledge_config,
    sandbox_config: agent.sandbox_config,
    enable_memory: agent.enable_memory,
    system_default: agent.system_default,
  } as unknown as Partial<AgentDefinition>;
}

function editableToVersionConfig(agent: AgentDefinition): ComparisonVariantConfig {
  return {
    system_prompt: agent.system_prompt || '',
    system_prompt_id: agent.system_prompt_id || undefined,
    model: agent.model || '',
    multi_modal_model: agent.multi_modal_model || '',
    prefer_caption_path: agent.prefer_caption_path ?? false,
    temperature: agent.temperature ?? undefined,
    thinking_effort: agent.thinking_effort ?? undefined,
    max_turns: agent.max_turns ?? undefined,
    timeout_seconds: agent.timeout_seconds ?? undefined,
    tools: agent.tools || [],
    skill_ids: agent.skill_ids || [],
    subagent_ids: agent.subagent_ids || [],
    input_template: agent.input_template || '',
    variables: agent.variables || {},
    response_schema: (agent.response_schema as string | null) ?? undefined,
    enable_memory: agent.enable_memory === true,
    sandbox_config: agent.sandbox_config as unknown as Record<string, unknown> | undefined,
    dataset_config: agent.dataset_config as unknown as Record<string, unknown>[] | undefined,
  };
}

export default function AgentEditor({ versionId }: { versionId?: string } = {}) {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const isVersionMode = !!versionId;
  const isNew = id === 'new';
  const { user } = useAuth();
  const isAdmin = user?.role === 'admin';

  const [agent, setAgent] = useState<AgentDefinition | null>(isNew ? { ...NEW_AGENT_SKELETON } : null);
  const [loading, setLoading] = useState(!isNew);
  const [saving, setSaving] = useState(false);
  const [saveSuccess, setSaveSuccess] = useState(false);
  const [publishing, setPublishing] = useState(false);
  const [saveError, setSaveError] = useState('');
  const [publishSuccess, setPublishSuccess] = useState(false);
  const [qualityReport, setQualityReport] = useState<QualityReport | null>(null);
  const [checkingQuality, setCheckingQuality] = useState(false);
  const [publishWarnings, setPublishWarnings] = useState(0);
  const [promptExpanded, setPromptExpanded] = useState(false);
  const [generatingPrompt, setGeneratingPrompt] = useState(false);

  // system prompts for dropdown
  const [systemPrompts, setSystemPrompts] = useState<SystemPrompt[]>([]);

  // tools
  const [allTools, setAllTools] = useState<ToolRegistryView[]>([]);
  // individual tools within the self-harness builtin group
  const [selfHarnessTools, setSelfHarnessTools] = useState<McpToolInfo[]>([]);

  // subagents
  const [allAgents, setAllAgents] = useState<AgentDefinition[]>([]);
  const [subAgentSearch, setSubAgentSearch] = useState('');
  const [subAgentFocused, setSubAgentFocused] = useState(false);

  // LLM_CALL definitions, selectable as tools (llm-call:{id})
  const [llmCallAgents, setLlmCallAgents] = useState<AgentDefinition[]>([]);

  // skills
  const [allSkills, setAllSkills] = useState<SkillDefinition[]>([]);
  const [skillSearch, setSkillSearch] = useState('');
  const [skillFocused, setSkillFocused] = useState(false);

  // service-api picker
  const [apiApps, setApiApps] = useState<ApiAppView[]>([]);
  const [apiAppsLoaded, setApiAppsLoaded] = useState(false);
  const [expandedApiApp, setExpandedApiApp] = useState<string | null>(null);
  const [apiAppServices, setApiAppServices] = useState<Record<string, ApiServiceView[]>>({});
  const [showApiPicker, setShowApiPicker] = useState(false);
  const [expandedApiService, setExpandedApiService] = useState<string | null>(null);

  // Output datasets
  const [allDatasets, setAllDatasets] = useState<{ id: string; name: string; type?: string; description?: string }[]>([]);
  const [datasetsLoaded, setDatasetsLoaded] = useState(false);
  const [datasetSearch, setDatasetSearch] = useState('');
  const [datasetFocused, setDatasetFocused] = useState(false);
  const [datasetsOpen, setDatasetsOpen] = useState(false);
  const [allKnowledgeBases, setAllKnowledgeBases] = useState<KnowledgeBaseView[]>([]);
  const [knowledgeLoaded, setKnowledgeLoaded] = useState(false);
  const [knowledgeSearch, setKnowledgeSearch] = useState('');
  const [knowledgeFocused, setKnowledgeFocused] = useState(false);
  const [knowledgeOpen, setKnowledgeOpen] = useState(false);
  const [inputTemplateOpen, setInputTemplateOpen] = useState(false);
  const [variablesOpen, setVariablesOpen] = useState(false);
  const [modelConfigOpen, setModelConfigOpen] = useState(true);

  // gateway models for the model dropdowns
  const [gatewayModels, setGatewayModels] = useState<GatewayAvailableModel[]>([]);

  // multi-modal model toggle
  const [showMultiModalModel, setShowMultiModalModel] = useState(false);

  // When agent loads (edit mode), sync the toggle if multi_modal_model is set
  useEffect(() => {
    if (agent?.multi_modal_model) setShowMultiModalModel(true);
    if (agent?.knowledge_config && agent.knowledge_config.length > 0 && !knowledgeLoaded) {
      void loadKnowledgeBases();
    }
  }, [agent?.id]); // eslint-disable-line react-hooks/exhaustive-deps

  // mcp server tool picker - expand individual MCP servers to select specific tools
  const [mcpServerTools, setMcpServerTools] = useState<Record<string, McpToolInfo[]>>({});
  const [expandedMcpServer, setExpandedMcpServer] = useState<string | null>(null);
  const [showMcp, setShowMcp] = useState(false);

  // test panel
  const [testInput, setTestInput] = useState('');
  const [testOutput, setTestOutput] = useState('');
  const [lastTriggeredRun, setLastTriggeredRun] = useState<AgentRunDetail | null>(null);
  const [testing, setTesting] = useState(false);
  const testControllerRef = useRef<AbortController | null>(null);
  const testOutputRef = useRef('');

  // image attachments for LLM_CALL
  const [imageAttachments, setImageAttachments] = useState<{ url?: string; data?: string; mediaType?: string; preview: string }[]>([]);
  const [showImageUrlInput, setShowImageUrlInput] = useState(false);
  const [imageUrlValue, setImageUrlValue] = useState('');
  const [showBase64Input, setShowBase64Input] = useState(false);
  const [base64Value, setBase64Value] = useState('');
  const [base64MediaType, setBase64MediaType] = useState('image/png');
  const imageFileRef = useRef<HTMLInputElement>(null);
  const importFileRef = useRef<HTMLInputElement>(null);
  const [showImportConfirm, setShowImportConfirm] = useState(false);
  const [pendingImportData, setPendingImportData] = useState<Record<string, unknown> | null>(null);
  const [pendingImportWarnings, setPendingImportWarnings] = useState<string[]>([]);

  // runs
  const [runs, setRuns] = useState<AgentRun[]>([]);
  const [runsLoading, setRunsLoading] = useState(false);
  const [expandedRunId, setExpandedRunId] = useState<string | null>(null);
  const [expandedRunDetail, setExpandedRunDetail] = useState<AgentRunDetail | null>(null);
  const [modalRunDetail, setModalRunDetail] = useState<AgentRunDetail | null>(null);

  useEffect(() => {
    if (!id && !isVersionMode) return;

    // Load auxiliary data in both create and edit modes
    api.systemPrompts.list(0, 100).then(setSystemPrompts).catch(console.error);
    api.tools.list().then(res => setAllTools(res.tools || [])).catch(console.error);
    api.tools.listBuiltinGroupTools(SELF_HARNESS_GROUP_ID).then(res => setSelfHarnessTools(res.tools || [])).catch(console.error);
    // pickers only need identity/type/status; summary keeps the payload small instead of pulling every agent definition
    api.agents.listPickers().then(res => {
      const published = (res.agents || []).filter(a =>
        a.id !== id &&
        (a.status === 'PUBLISHED' || a.status === 'DRAFT')
      );
      setAllAgents(published.filter(a => a.type === 'AGENT' || a.type === 'local'));
      setLlmCallAgents(published.filter(a => a.type === 'LLM_CALL'));
    }).catch(console.error);
    api.skills.list().then(res => setAllSkills(res.skills || [])).catch(console.error);
    api.gateway.listAvailableModels().then(res => setGatewayModels(res.models || [])).catch(console.error);

    if (isVersionMode) {
      agentVersionApi.get(versionId!)
        .then(version => setAgent(versionToEditable(version)))
        .catch(err => setSaveError(err instanceof Error ? err.message : 'Failed to load version'))
        .finally(() => setLoading(false));
      return;
    }

    if (isNew) {
      setLoading(false);
      return;
    }
    if (!id) return;

    api.agents.get(id).then(data => setAgent(data)).catch(console.error).finally(() => setLoading(false));
    setRunsLoading(true);
    api.agents.runs(id).then(res => setRuns(res.runs || [])).catch(console.error).finally(() => setRunsLoading(false));
  }, [id, isNew, isVersionMode, versionId]);

  // legacy builtin refs (e.g. "builtin-all" without the prefix) exist in stored agents; normalize
  // them to canonical registry ids whenever both the agent and the registry list are available
  useEffect(() => {
    if (!agent || allTools.length === 0) return;
    if (needsBuiltinToolRefNormalization(agent.tools, allTools)) {
      setAgent({ ...agent, tools: normalizeBuiltinToolRefs(agent.tools, allTools) } as AgentDefinition);
    }
  }, [agent, allTools]);

  const loadRuns = useCallback(async () => {
    if (!id || isNew) return;
    setRunsLoading(true);
    try {
      const res = await api.agents.runs(id);
      setRuns(res.runs || []);
    } finally {
      setRunsLoading(false);
    }
  }, [id, isNew]);

  if (loading) return <div className="p-6" style={{ color: 'var(--color-text-secondary)' }}>Loading...</div>;
  if (!agent) return <div className="p-6">Agent not found</div>;

  const update = (field: string, value: unknown) => {
    setAgent({ ...agent, [field]: value } as AgentDefinition);
  };

  const selectedSkills = allSkills.filter(s => agent.skill_ids?.includes(s.id));
  const runtimeGaps = skillRuntimeGaps(selectedSkills, agent.tools);
  const runtimeSuggestedRefs = skillSuggestedRefs(selectedSkills, agent.tools);
  const addMissingRuntimeTools = () => {
    const existing = agent.tools || [];
    const existingIds = new Set(existing.map((t: ToolRef) => t.id));
    const additions: ToolRef[] = runtimeSuggestedRefs
      .filter(ref => !existingIds.has(ref))
      .map(ref => {
        const tool = allTools.find(t => t.id === ref);
        return { id: ref, type: 'BUILTIN', source: tool?.category };
      });
    if (additions.length === 0) return;
    update('tools', [...existing, ...additions]);
  };

  // self-harness group tools as selectable items; a whole-group ref selects every tool
  const selfHarnessToolItems: ToolRegistryView[] = selfHarnessTools.map(t => ({
    id: selfHarnessToolId(t.name),
    name: t.name,
    description: t.description,
    type: 'BUILTIN',
    category: t.group || 'Self Harness',
    config: {},
    enabled: true,
  }));
  const selfHarnessGroupSelected = (agent.tools || []).some((t: ToolRef) => t.id === SELF_HARNESS_GROUP_ID);
  const selfHarnessSelectedIds = selfHarnessGroupSelected
    ? selfHarnessToolItems.map(t => t.id)
    : (agent.tools || []).filter((t: ToolRef) => isSelfHarnessToolId(t.id)).map((t: ToolRef) => t.id);

  const toggleSelfHarnessTool = (id: string, checked: boolean) => {
    if (!checked) {
      update('tools', [...(agent.tools || []), { id, type: 'BUILTIN', source: 'Self Harness' }]);
      return;
    }
    if (selfHarnessGroupSelected) {
      // whole group is selected: unchecking one tool converts to individual refs for the rest
      const others = selfHarnessToolItems.filter(t => t.id !== id)
        .map(t => ({ id: t.id, type: 'BUILTIN', source: 'Self Harness' }));
      update('tools', [...(agent.tools || []).filter((t: ToolRef) => t.id !== SELF_HARNESS_GROUP_ID), ...others]);
      return;
    }
    update('tools', (agent.tools || []).filter((t: ToolRef) => t.id !== id));
  };

  const toggleSelfHarnessGroup = (toolIds: string[], allSelected: boolean) => {
    const current = agent.tools || [];
    if (allSelected) {
      // uncheck the whole subgroup; converts the whole-group ref into individual refs when present
      const tools = current.filter((t: ToolRef) => !toolIds.includes(t.id) && t.id !== SELF_HARNESS_GROUP_ID);
      if (selfHarnessGroupSelected) {
        const existingIds = new Set(tools.map((t: ToolRef) => t.id));
        const others = selfHarnessToolItems.filter(t => !toolIds.includes(t.id) && !existingIds.has(t.id))
          .map(t => ({ id: t.id, type: 'BUILTIN', source: 'Self Harness' }));
        update('tools', [...tools, ...others]);
      } else {
        update('tools', tools);
      }
      return;
    }
    if (selfHarnessGroupSelected) return; // everything is already selected via the group ref
    const existing = new Set(current.map((t: ToolRef) => t.id));
    const added = toolIds.filter(id => !existing.has(id)).map(id => ({ id, type: 'BUILTIN', source: 'Self Harness' }));
    update('tools', [...current, ...added]);
  };

  const chatModels = gatewayModels.filter(isChatModel);
  const visionModels = chatModels.filter(m => m.supportsVision !== false);

  const datasetConfig = agent.dataset_config || [];
  const knowledgeConfig = agent.knowledge_config || [];
  const isPersonalFork = Boolean((agent as { forked_from?: string }).forked_from);
  const isPublishedShared = !isPersonalFork && agent.status === 'PUBLISHED';

  const addKnowledgeConfig = (kbId: string) => {
    const current = agent.knowledge_config || [];
    if (current.length >= 5 || current.some(c => c.knowledge_base_id === kbId)) return;
    const entry: AgentKnowledgeConfig = { knowledge_base_id: kbId, allow_propose: false };
    setAgent({ ...agent, knowledge_config: [...current, entry] } as AgentDefinition);
    setKnowledgeSearch('');
  };

  const removeKnowledgeConfig = (kbId: string) => {
    setAgent({
      ...agent,
      knowledge_config: (agent.knowledge_config || []).filter(c => c.knowledge_base_id !== kbId),
    } as AgentDefinition);
  };

  const toggleKnowledgePropose = (kbId: string) => {
    setAgent({
      ...agent,
      knowledge_config: (agent.knowledge_config || []).map(c => c.knowledge_base_id === kbId
        ? { ...c, allow_propose: !c.allow_propose }
        : c),
    } as AgentDefinition);
  };

  const addDatasetConfig = (datasetId: string) => {
    const current = agent.dataset_config || [];
    if (current.some(c => c.dataset_id === datasetId)) return;
    // SESSION datasets default to WRITE so state persistence works out of the box
    const ds = allDatasets.find(d => d.id === datasetId);
    const entry: AgentDatasetConfig = {
      dataset_id: datasetId,
      permission: ds?.type === 'SESSION' ? 'WRITE' : 'READ',
    };
    setAgent({ ...agent, dataset_config: [...current, entry] } as AgentDefinition);
    setDatasetSearch('');
  };

  const removeDatasetConfig = (datasetId: string) => {
    setAgent({
      ...agent,
      dataset_config: (agent.dataset_config || []).filter(c => c.dataset_id !== datasetId),
    } as AgentDefinition);
  };

  const changeDatasetPermission = (datasetId: string, permission: 'READ' | 'WRITE' | 'FULL') => {
    const current = agent.dataset_config || [];
    setAgent({
      ...agent,
      dataset_config: current.map(c => c.dataset_id === datasetId
        ? { ...c, permission, is_output: permission === 'READ' ? false : c.is_output }
        : c),
    } as AgentDefinition);
  };

  const setOutputDataset = (datasetId: string) => {
    const current = agent.dataset_config || [];
    setAgent({
      ...agent,
      dataset_config: current.map(c => ({ ...c, is_output: c.dataset_id === datasetId })),
    } as AgentDefinition);
  };

  const clearOutputDataset = () => {
    const current = agent.dataset_config || [];
    setAgent({
      ...agent,
      dataset_config: current.map(c => ({ ...c, is_output: false })),
    } as AgentDefinition);
  };

  const handleGeneratePrompt = async () => {
    if (!agent.name && !agent.description && !agent.system_prompt?.trim()) return;
    setGeneratingPrompt(true);
    try {
      const hasExistingPrompt = agent.system_prompt && agent.system_prompt.trim().length > 0;

      const systemPrompt = hasExistingPrompt
        ? `You are an expert system prompt optimizer for AI agents. Your task is to take an existing system prompt and improve it significantly.

Optimization guidelines:
- Preserve the core role, personality, and intent of the original prompt
- Improve clarity, structure, and specificity
- Add missing constraints, behavioral guidelines, or output formatting rules where appropriate
- Make language more precise and actionable
- Ensure the prompt is comprehensive yet concise
- Fix any inconsistencies, ambiguities, or contradictions
- Enhance the agent's persona and behavior definition

Return ONLY the optimized system prompt text without any additional commentary, markdown formatting, or labels.`
        : `You are a system prompt generator for AI agents. Your task is to generate effective, well-structured system prompts based on the agent's name and description.

Generate a system prompt that:
- Defines the agent's role and personality clearly
- Specifies how the agent should behave and respond
- Includes relevant constraints or guidelines
- Uses clear, actionable language
- Is concise but comprehensive
- Follows best practices for AI system prompts

Return ONLY the system prompt text without any additional commentary, markdown formatting, or labels.`;

      const userPrompt = hasExistingPrompt
        ? `Please optimize the following system prompt for an AI agent.

Agent context:
- Name: ${agent.name || 'N/A'}
- Description: ${agent.description || 'N/A'}

Current system prompt to optimize:
---
${agent.system_prompt}
---

Keep the same overall role and purpose, but make it better structured, more specific, and more effective.`
        : `Generate a system prompt for an AI agent with the following details:

Name: ${agent.name || 'N/A'}
Description: ${agent.description || 'N/A'}

The system prompt should define how this agent behaves, its capabilities, and its constraints.`;

      const res = await api.utils.generate({
        system_prompt: systemPrompt,
        user_prompt: userPrompt,
      });
      if (res.output) {
        update('system_prompt', res.output);
      }
    } catch (e) {
      console.error('Failed to generate system prompt:', e);
    } finally {
      setGeneratingPrompt(false);
    }
  };

  const loadApiApps = async () => {
    if (apiAppsLoaded) return;
    try {
      const res = await api.tools.listApiApps();
      setApiApps(res.apps || []);
      setApiAppsLoaded(true);
    } catch (e) {
      console.error('Failed to load API apps:', e);
    }
  };

  const loadDatasets = async () => {
    if (datasetsLoaded) return;
    try {
      const res = await api.datasets.list();
      setAllDatasets((res.datasets || []).map(d => ({ id: d.id, name: d.name, type: d.type, description: d.description })));
      setDatasetsLoaded(true);
    } catch (e) {
      console.error('Failed to load datasets:', e);
    }
  };

  const loadKnowledgeBases = async () => {
    if (knowledgeLoaded) return;
    try {
      const res = await knowledgeApi.listBases();
      setAllKnowledgeBases((res.bases || []).filter(b => b.status === 'ACTIVE'));
      setKnowledgeLoaded(true);
    } catch (e) {
      console.error('Failed to load knowledge spaces:', e);
    }
  };

  const loadApiAppServices = async (appName: string) => {
    if (apiAppServices[appName]) return;
    try {
      const res = await api.tools.listApiAppServices(appName);
      setApiAppServices(prev => ({ ...prev, [appName]: res.services || [] }));
    } catch (e) {
      console.error('Failed to load services for app:', appName, e);
    }
  };

  const toggleApiApp = (appName: string) => {
    if (expandedApiApp === appName) {
      setExpandedApiApp(null);
    } else {
      setExpandedApiApp(appName);
      loadApiAppServices(appName);
    }
  };

  const addApiAppTool = (appName: string) => {
    const toolId = `api-app:${appName}`;
    if (agent.tools?.some((t: ToolRef) => t.id === toolId)) return;
    // Remove any service/operation-level refs for this app
    const filtered = (agent.tools || []).filter((t: ToolRef) =>
      !t.id.startsWith(`api-service:${appName}:`) && !t.id.startsWith(`api-operation:${appName}:`));
    update('tools', [...filtered, { id: toolId, type: 'API', source: appName }]);
  };

  const addApiServiceTool = (appName: string, serviceName: string) => {
    const toolId = `api-service:${appName}:${serviceName}`;
    if (agent.tools?.some((t: ToolRef) => t.id === toolId)) return;
    // Remove app-level and operation-level refs for this service
    const filtered = (agent.tools || []).filter((t: ToolRef) =>
      t.id !== `api-app:${appName}` && !t.id.startsWith(`api-operation:${appName}:${serviceName}:`));
    update('tools', [...filtered, { id: toolId, type: 'API', source: appName }]);
  };

  const addApiOperationTool = (appName: string, serviceName: string, operationName: string) => {
    const toolId = `api-operation:${appName}:${serviceName}:${operationName}`;
    if (agent.tools?.some((t: ToolRef) => t.id === toolId)) return;
    update('tools', [...(agent.tools || []), { id: toolId, type: 'API', source: appName }]);
  };

  const loadMcpServerTools = async (serverId: string) => {
    if (mcpServerTools[serverId]) return;
    try {
      const res = await api.tools.listMcpServerTools(serverId);
      setMcpServerTools(prev => ({ ...prev, [serverId]: res.tools || [] }));
    } catch (e) {
      console.error('Failed to load MCP server tools:', serverId, e);
    }
  };

  const toggleMcpServer = (serverId: string) => {
    if (expandedMcpServer === serverId) {
      setExpandedMcpServer(null);
    } else {
      setExpandedMcpServer(serverId);
      const server = allTools.find(t => t.id === serverId);
      if (server?.config?.transport !== 'sandbox_hosted') {
        loadMcpServerTools(serverId);
      }
    }
  };

  const isMcpServerFullySelected = (serverId: string): boolean => {
    return agent.tools?.some((t: ToolRef) => t.id === serverId) || false;
  };

  const addMcpServerAll = (serverId: string) => {
    if (isMcpServerFullySelected(serverId)) return;
    // Remove individual tool refs for this server (composite format: mcp-tool:{serverId}:{toolName})
    const toolPrefix = `mcp-tool:${serverId}:`;
    const filtered = (agent.tools || []).filter((t: ToolRef) =>
      !t.id.startsWith(toolPrefix));
    update('tools', [...filtered, { id: serverId, type: 'MCP' }]);
  };

  const addMcpTool = (serverId: string, toolName: string) => {
    const toolId = `mcp-tool:${serverId}:${toolName}`;
    if (agent.tools?.some((t: ToolRef) => t.id === toolId)) return;
    update('tools', [...(agent.tools || []), { id: toolId, type: 'MCP', source: serverId }]);
  };

  const isMcpToolSelected = (serverId: string, toolName: string): boolean => {
    const toolId = `mcp-tool:${serverId}:${toolName}`;
    return agent.tools?.some((t: ToolRef) => t.id === toolId) || false;
  };

  const removeMcpTool = (toolRef: ToolRef) => {
    update('tools', (agent.tools || []).filter((t: ToolRef) => t.id !== toolRef.id));
  };

  const getMcpToolDisplayName = (toolRef: ToolRef): string => {
    if (toolRef.id.startsWith('mcp-tool:')) {
      // Server id may contain colons (config servers use config:{name}), so split on the last colon.
      const rest = toolRef.id.substring('mcp-tool:'.length);
      const lastColon = rest.lastIndexOf(':');
      if (lastColon > 0) {
        const serverId = rest.substring(0, lastColon);
        const toolName = rest.substring(lastColon + 1);
        const server = allTools.find(t => t.id === serverId);
        return server ? `${server.name} > ${toolName}` : toolName;
      }
    }
    return toolRef.id;
  };

  const mcpServers = allTools.filter(t => t.type === 'MCP' && t.enabled);

  const getApiToolDisplayName = (toolRef: ToolRef): string => {
    if (toolRef.id.startsWith('api-app:')) return toolRef.id.substring('api-app:'.length);
    if (toolRef.id.startsWith('api-operation:')) {
      const parts = toolRef.id.substring('api-operation:'.length).split(':');
      return `${parts[0]} > ${parts[1] || ''} > ${parts[2] || ''}`;
    }
    if (toolRef.id.startsWith('api-service:')) {
      const parts = toolRef.id.substring('api-service:'.length).split(':');
      return `${parts[0]} > ${parts[1] || ''}`;
    }
    return toolRef.id;
  };

  const handleSave = async (): Promise<AgentDefinition | null> => {
    if (!id && !isVersionMode) return null;
    if (!agent) return null;
    setSaving(true);
    setSaveSuccess(false);
    setSaveError('');

    try {
      if (isVersionMode) {
        await agentVersionApi.update(versionId!, {
          label: agent.name || undefined,
          config: editableToVersionConfig(agent),
        });
        setSaveSuccess(true);
        setTimeout(() => setSaveSuccess(false), 3000);
        return null;
      }
      if (!id) return null;

      if (isNew) {
        const created = await api.agents.create({
          name: agent.name || `New Agent ${new Date().toLocaleString('en-US', { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' })}`,
          description: agent.description,
          display_name: agent.display_name,
          type: agent.type,
          system_prompt: agent.system_prompt,
          system_prompt_id: agent.system_prompt_id,
          model: agent.model,
          multi_modal_model: agent.multi_modal_model,
          prefer_caption_path: agent.prefer_caption_path,
          temperature: agent.temperature,
          thinking_effort: agent.thinking_effort,
          max_turns: agent.max_turns,
          timeout_seconds: agent.timeout_seconds,
          tools: agent.tools,
          input_template: agent.input_template,
          variables: agent.variables || {},
          response_schema: agent.response_schema,
          subagent_ids: agent.subagent_ids,
          skill_ids: agent.skill_ids,
          dataset_config: agent.dataset_config,
          knowledge_config: agent.knowledge_config,
          sandbox_config: agent.sandbox_config,
          enable_memory: agent.enable_memory,
          system_default: agent.system_default,
        } as any);
        navigate(`/agents/${created.id}`);
        return created;
      }

      const updated = await api.agents.update(id, agentUpdatePayload(agent));
        setAgent(updated);
      setSaveSuccess(true);
      setTimeout(() => setSaveSuccess(false), 3000);
      return updated;
    } catch (e) {
      setSaveError(e instanceof Error ? e.message : 'Save failed');
      return null;
    } finally {
      setSaving(false);
    }
  };

  const handleCheckQuality = async () => {
    if (!id) return;
    setCheckingQuality(true);
    setSaveError('');
    try {
      const saved = await api.agents.update(id, agentUpdatePayload(agent));
      setAgent(saved);
      const report = await qualityApi.check(id);
      setQualityReport(report);
      const refreshed = await api.agents.get(id).catch(() => null);
      if (refreshed) setAgent(refreshed);
      if (report.gate_result === 'PASSED') setSaveSuccess(false);
    } catch (e) {
      if (e instanceof ApiError && e.qualityReport) setQualityReport(e.qualityReport);
      setSaveError(e instanceof Error ? e.message : 'Quality check failed');
    } finally {
      setCheckingQuality(false);
    }
  };

  const handlePublish = async () => {
    if (!id) return;
    setPublishing(true);
    setPublishSuccess(false);
    setPublishWarnings(0);
    setQualityReport(null);
    setSaveError('');
    try {
      const saved = await api.agents.update(id, agentUpdatePayload(agent));
      setAgent(saved);
      const result = await publishAgent(id, saved.definition_revision);
      if (result.agent) setAgent(result.agent as AgentDefinition);
      setPublishWarnings(result.warnCount);
      if (result.warnCount > 0) {
        setQualityReport(await qualityApi.report(id, result.runId || 'latest'));
      }
      setPublishSuccess(true);
      setTimeout(() => setPublishSuccess(false), 3000);
    } catch (e) {
      if (e instanceof ApiError) {
        if (e.qualityReport) setQualityReport(e.qualityReport);
        setSaveError(e.message);
      } else {
        setSaveError(e instanceof Error ? e.message : 'Publish failed');
      }
    } finally {
      setPublishing(false);
    }
  };

  const handleDelete = async () => {
    if (!id) return;
    if (isNew) {
      navigate('/agents');
      return;
    }
    if (!confirm('Delete this agent?')) return;
    await api.agents.delete(id);
    navigate('/agents');
  };

  const handleImageUpload = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      const result = reader.result as string;
      const base64 = result.split(',')[1];
      setImageAttachments(prev => [...prev, { data: base64, mediaType: file.type, preview: result }]);
    };
    reader.readAsDataURL(file);
    e.target.value = '';
  };

  const handleAddImageUrl = () => {
    if (!imageUrlValue.trim()) return;
    setImageAttachments(prev => [...prev, { url: imageUrlValue.trim(), preview: imageUrlValue.trim() }]);
    setImageUrlValue('');
    setShowImageUrlInput(false);
  };

  const handleAddBase64 = () => {
    if (!base64Value.trim()) return;
    const raw = base64Value.trim().replace(/^data:[^;]+;base64,/, '');
    const preview = `data:${base64MediaType};base64,${raw}`;
    setImageAttachments(prev => [...prev, { data: raw, mediaType: base64MediaType, preview }]);
    setBase64Value('');
    setShowBase64Input(false);
  };

  const handleTest = async () => {
    if (!testInput.trim()) return;
    setTesting(true);
    setTestOutput('');
    testOutputRef.current = '';

    // LLM_CALL: use direct API call with attachments
    if (agent.type === 'LLM_CALL' && id) {
      try {
        const attachments = imageAttachments.length > 0
          ? imageAttachments.map(img => img.data
            ? { type: 'IMAGE', data: img.data, media_type: img.mediaType }
            : { type: 'IMAGE', url: img.url })
          : undefined;
        const res = await api.agents.llmCall(id, testInput, attachments as Parameters<typeof api.agents.llmCall>[2]);
        setTestOutput(res.output || '(empty)');
      } catch (e) {
        setTestOutput(`Error: ${e instanceof Error ? e.message : String(e)}`);
      } finally {
        setTesting(false);
      }
      return;
    }

    try {
      // Resolve system prompt
      let systemPrompt = agent.system_prompt || '';
      if (agent.system_prompt_id) {
        const sp = systemPrompts.find(s => s.promptId === agent.system_prompt_id);
        if (sp) systemPrompt = sp.content;
      }

      const config: Record<string, unknown> = { systemPrompt };
      if (agent.model) config.model = agent.model;
      if (agent.temperature != null) config.temperature = agent.temperature;
      if (agent.thinking_effort) config.reasoningEffort = agent.thinking_effort;
      if (agent.max_turns) config.maxTurns = agent.max_turns;
      const tools = agent.tools && agent.tools.length > 0 ? agent.tools : undefined;

      const res = await sessionApi.create('', { config, tools });
      const sid = res.sessionId;

      const controller = sessionApi.connectSSE(sid, (event) => {
        if (event.type === 'TEXT_CHUNK' || event.type === 'text_chunk') {
          const chunk = (event as SseTextChunkEvent).content || '';
          testOutputRef.current += chunk;
          setTestOutput(testOutputRef.current);
        } else if (event.type === 'TURN_COMPLETE' || event.type === 'turn_complete') {
          setTesting(false);
          sessionApi.close(sid).catch(() => {});
        } else if (event.type === 'ERROR' || event.type === 'error') {
          const errorEvent = event as SseErrorEvent;
          testOutputRef.current += `\nError: ${errorEvent.message || 'Unknown error'}`;
          setTestOutput(testOutputRef.current);
          setTesting(false);
          sessionApi.close(sid).catch(() => {});
        }
      }, (err) => {
        const msg = err instanceof Error ? err.message : String(err);
        testOutputRef.current += `\nError: ${msg}`;
        setTestOutput(testOutputRef.current);
        setTesting(false);
      });
      testControllerRef.current = controller;

      setTimeout(() => {
        sessionApi.sendMessage(sid, testInput, agent.variables || undefined).catch(err => {
          setTestOutput(`Error: ${err}`);
          setTesting(false);
        });
      }, 500);
    } catch (e) {
      setTestOutput(`Error: ${e instanceof Error ? e.message : String(e)}`);
      setTesting(false);
    }
  };

  const handleStopTest = () => {
    testControllerRef.current?.abort();
    testControllerRef.current = null;
    setTesting(false);
  };

  const handleTriggerRun = async () => {
    if (!id || !testInput.trim()) return;
    setTesting(true);
    setTestOutput('');
    setLastTriggeredRun(null);
    try {
      const res = await api.agents.trigger(id, testInput);
      setTestOutput(`Run triggered: ${res.run_id}\nWaiting for result...`);
      // Poll for result
      const poll = async (attempts: number) => {
        if (attempts <= 0) { setTesting(false); return; }
        await new Promise(r => setTimeout(r, 2000));
        try {
          const detail = await api.agents.getRun(res.run_id);
          if (detail.status === 'COMPLETED' || detail.status === 'FAILED' || detail.status === 'ERROR') {
            setLastTriggeredRun(detail);
            setTestOutput(detail.output || detail.error || 'No output');
            setTesting(false);
            loadRuns();
          } else {
            poll(attempts - 1);
          }
        } catch { poll(attempts - 1); }
      };
      poll(30);
    } catch (e) {
      setTestOutput(`Error: ${e instanceof Error ? e.message : String(e)}`);
      setTesting(false);
    }
  };

  const toggleRunDetail = async (runId: string) => {
    if (expandedRunId === runId) {
      setExpandedRunId(null);
      setExpandedRunDetail(null);
      return;
    }
    setExpandedRunId(runId);
    setExpandedRunDetail(null);
    try {
      const detail = await api.agents.getRun(runId);
      setExpandedRunDetail(detail);
    } catch (e) {
      console.error('Failed to load run detail:', e);
    }
  };

  const openRunModal = async (runId: string) => {
    try {
      const detail = await api.agents.getRun(runId);
      setModalRunDetail(detail);
    } catch (e) {
      console.error('Failed to load run detail:', e);
    }
  };

  const handleImportFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    e.target.value = '';
    file.text().then(async text => {
      let item: unknown;
      try {
        const parsed = JSON.parse(text);
        item = Array.isArray(parsed) ? parsed[0] : parsed;
      } catch {
        alert('Invalid JSON file');
        return;
      }
      if (!item || typeof item !== 'object') {
        alert('Invalid agent JSON file');
        return;
      }
      try {
        const res = await api.agents.importAgent(JSON.stringify(item), undefined, true);
        setPendingImportData(res.config as unknown as Record<string, unknown>);
        setPendingImportWarnings((res.unresolved_references || []).map(ref => {
          const kind = ref.ref_type === 'SKILL' ? 'Skill' : 'Sub-agent';
          return `${kind} "${ref.ref_name || ref.ref_id}": ${ref.message}`;
        }));
        setShowImportConfirm(true);
      } catch (err) {
        alert(`Import failed: ${(err as Error).message}`);
      }
    });
  };

  const applyImport = () => {
    if (!pendingImportData) return;
    setAgent({ ...agent, ...pendingImportData } as AgentDefinition);
    setShowImportConfirm(false);
    setPendingImportData(null);
    setPendingImportWarnings([]);
  };

  const cancelImport = () => {
    setShowImportConfirm(false);
    setPendingImportData(null);
    setPendingImportWarnings([]);
  };

  const handleExport = (a: AgentDefinition) => {
    const exportData = {
      format: 'core-ai-agent-export/v1',
      exported_at: new Date().toISOString(),
      name: a.name,
      description: a.description,
      display_name: a.display_name,
      type: a.type,
      system_prompt: a.system_prompt,
      model: a.model,
      multi_modal_model: a.multi_modal_model,
      prefer_caption_path: a.prefer_caption_path,
      temperature: a.temperature,
      thinking_effort: a.thinking_effort,
      max_turns: a.max_turns,
      timeout_seconds: a.timeout_seconds,
      tools: a.tools,
      skills: (a.skill_ids || []).map(skillId => {
        const skill = allSkills.find(s => s.id === skillId);
        return { id: skillId, qualified_name: skill?.qualified_name, name: skill?.name || skillId };
      }),
      subagents: (a.subagent_ids || []).map(agentId => {
        const subAgent = allAgents.find(s => s.id === agentId);
        return { id: agentId, name: subAgent?.name || agentId };
      }),
      input_template: a.input_template,
      variables: a.variables,
      response_schema: a.response_schema,
      enable_memory: a.enable_memory,
    };
    const blob = new Blob([JSON.stringify(exportData, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `${a.name.replace(/\s+/g, '-').toLowerCase()}.agent.json`;
    link.click();
    URL.revokeObjectURL(url);
  };

  const inputStyle = {
    background: 'var(--color-bg-tertiary)',
    borderColor: 'var(--color-border)',
    color: 'var(--color-text)',
  };

  return (
    <div className="p-6">
      <button onClick={() => navigate(isVersionMode ? '/experiments/agent-comparison' : '/agents')}
        className="flex items-center gap-1 text-sm mb-4 cursor-pointer"
        style={{ color: 'var(--color-primary)' }}>
        <ArrowLeft size={16} /> {isVersionMode ? 'Back to Comparison' : 'Back to Agents'}
      </button>

      <div className="flex items-center justify-between mb-6">
        <div className="flex items-center gap-3">
          <h1 className="text-xl font-semibold">{agent.name}</h1>
          {isVersionMode ? (
            <span className="px-2 py-0.5 rounded text-xs"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              Version
            </span>
          ) : (
            <>
              <StatusBadge status={agent.status} />
              <span className="px-2 py-0.5 rounded text-xs"
                style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                {agent.type}
              </span>
            </>
          )}
        </div>
        <div className="flex gap-2">
          {!isVersionMode && (
            <>
          {!isNew && (
            <button onClick={() => navigate(`/agents/${agent.id}/memories`)}
              className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
              style={{ borderColor: 'var(--color-primary)', color: 'var(--color-primary)' }}
              title="Agent Memory">
              <Brain size={14} /> Memory
            </button>
          )}
          <button onClick={handleDelete}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
            style={{ borderColor: 'var(--color-border)', color: 'var(--color-error)' }}>
            <Trash2 size={14} /> Delete
          </button>
          <label className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
            style={{ borderColor: 'var(--color-border)' }}>
            <FileUp size={14} /> Import
            <input ref={importFileRef} type="file" accept=".json" className="hidden" onChange={handleImportFile} />
          </label>
          <button onClick={() => handleExport(agent)}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
            style={{ borderColor: 'var(--color-border)' }}>
            <Download size={14} /> Export
          </button>
          {!isNew && hasPermission(user?.permissions, 'agent.quality.manage') && (
            <button onClick={() => navigate(`/agents/${encodeURIComponent(agent.id)}/quality-history`)}
              className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer"
              style={{ borderColor: 'var(--color-border)' }}>
              <History size={14} /> Policy history
            </button>
          )}
          <button onClick={handleCheckQuality} disabled={checkingQuality || isNew || publishing}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer disabled:opacity-50"
            style={{ borderColor: 'var(--color-border)' }}>
            <HelpCircle size={14} /> {checkingQuality ? 'Checking...' : 'Check Quality'}
          </button>
          <button onClick={handlePublish} disabled={publishing || checkingQuality || isNew}
            className="flex items-center gap-1 px-3 py-2 rounded-lg text-sm border cursor-pointer disabled:opacity-50"
            style={{
              borderColor: publishWarnings > 0 ? 'var(--color-warning, #d97706)' : publishSuccess ? 'var(--color-success)' : 'var(--color-border)',
              color: publishWarnings > 0 ? 'var(--color-warning, #d97706)' : publishSuccess ? 'var(--color-success)' : undefined,
            }}>
            {publishSuccess
              ? <><Check size={14} /> {publishWarnings > 0 ? `Published with ${publishWarnings} warning${publishWarnings === 1 ? '' : 's'}` : 'Published!'}</>
              : <><Upload size={14} /> {publishing ? 'Saving & checking...' : 'Publish'}</>}
          </button>
            </>
          )}
          <button onClick={handleSave} disabled={saving || saveSuccess}
            className="flex items-center gap-1 px-4 py-2 rounded-lg text-sm font-medium cursor-pointer"
            style={{
              background: saveSuccess ? 'var(--color-success)' : 'var(--color-primary)',
              color: 'white',
            }}>
            {saveSuccess ? <><Check size={14} /> Saved!</> : <><Save size={14} /> {saving ? 'Saving...' : 'Save'}</>}
          </button>
        </div>
      </div>

      {!isVersionMode && agent.has_unpublished_changes && (
        <div className="mb-4 rounded-xl border p-3"
          style={{ borderColor: 'rgba(217,119,6,0.35)', background: 'rgba(217,119,6,0.08)' }}>
          <div className="flex items-start gap-2">
            <AlertTriangle size={17} className="flex-shrink-0 mt-0.5" style={{ color: '#d97706' }} />
            <div className="text-sm min-w-0">
              <div className="font-medium" style={{ color: '#b45309' }}>Draft has unpublished changes</div>
              <div className="mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Scheduled runs and Trigger Run still execute the published version. Publish to apply the draft.
              </div>
              {unpublishedFieldLabels(agent.unpublished_fields).length > 0 && (
                <div className="mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Changed: {unpublishedFieldLabels(agent.unpublished_fields).join(', ')}
                </div>
              )}
            </div>
          </div>
        </div>
      )}

      {agent.health && agent.health.status !== 'OK' && (
        <div className="mb-4 rounded-xl border p-3"
          style={{
            borderColor: agent.health.status === 'ATTENTION' ? 'rgba(217,119,6,0.35)' : 'var(--color-border)',
            background: agent.health.status === 'ATTENTION' ? 'rgba(217,119,6,0.08)' : 'var(--color-bg-secondary)',
          }}>
          <div className="flex items-start justify-between gap-3">
            <div className="flex items-start gap-2 min-w-0">
              <AlertTriangle size={17} className="flex-shrink-0 mt-0.5"
                style={{ color: agent.health.status === 'ATTENTION' ? '#d97706' : 'var(--color-text-secondary)' }} />
              <div className="text-sm min-w-0">
                <div className="font-medium"
                  style={{ color: agent.health.status === 'ATTENTION' ? '#b45309' : 'var(--color-text)' }}>
                  {agent.health.status === 'ATTENTION' ? 'Agent needs attention' : 'Some references could not be verified'}
                </div>
                {(agent.health.reference_issues ?? []).length > 0 && (
                  <ul className="mt-1 space-y-1" style={{ color: 'var(--color-text-secondary)' }}>
                    {(agent.health.reference_issues ?? []).slice(0, 5).map(issue => (
                      <li key={`${issue.ref_type}:${issue.ref_id}`}>
                        <span className="font-medium" style={{ color: 'var(--color-text)' }}>{referenceLabel(issue)}</span>{' '}
                        {referenceReason(issue)}.{' '}
                        {issue.state === 'UNVERIFIED'
                          ? 'Retry later; the check could not verify this reference.'
                          : issue.in_published && !issue.in_draft
                            ? 'Publish the current draft to fix the published version.'
                            : issue.in_draft && issue.in_published
                              ? 'Remove it from the draft, then republish.'
                              : 'Remove it from the draft.'}
                      </li>
                    ))}
                  </ul>
                )}
                {qualityMessage(agent.health) && (
                  <div className="mt-1" style={{ color: 'var(--color-text-secondary)' }}>{qualityMessage(agent.health)}</div>
                )}
              </div>
            </div>
            <button
              onClick={() => document.getElementById('agent-section-tools')?.scrollIntoView({ behavior: 'smooth', block: 'start' })}
              className="flex-shrink-0 px-3 py-1.5 rounded-lg text-xs border cursor-pointer"
              style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
              Review references
            </button>
          </div>
        </div>
      )}

      {qualityReport && (
        <QualityReportPanel report={qualityReport}
          onLocate={section => {
            document.getElementById(`agent-section-${section}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
          }}
          onClose={() => setQualityReport(null)} />
      )}

      {showImportConfirm && (
        <div className="fixed inset-0 z-50 flex items-center justify-center" style={{ background: 'rgba(0,0,0,0.5)' }}>
          <div className="rounded-xl p-6 max-w-md w-full mx-4" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
            <h3 className="text-lg font-semibold mb-2">Confirm Import</h3>
            <p className="text-sm mb-1" style={{ color: 'var(--color-text-secondary)' }}>
              This will overwrite the current agent configuration with the imported data.
            </p>
            {!!(pendingImportData as Record<string, unknown>)?.name && (
              <p className="text-sm mb-4" style={{ color: 'var(--color-text-secondary)' }}>
                Importing: <strong style={{ color: 'var(--color-text)' }}>{String(((pendingImportData as Record<string, unknown>)?.name as string) || '')}</strong>
              </p>
            )}
            {pendingImportWarnings.length > 0 && (
              <div className="text-sm mb-4 p-2 rounded" style={{ background: 'rgba(245,158,11,0.1)', color: 'var(--color-warning, #f59e0b)' }}>
                <div className="font-medium mb-1">Unavailable in this environment — these references will be dropped:</div>
                <ul className="list-disc ml-5">
                  {pendingImportWarnings.map((warning, i) => <li key={i}>{warning}</li>)}
                </ul>
              </div>
            )}
            <p className="text-sm mb-4" style={{ color: 'var(--color-warning, #f59e0b)' }}>
              Unsaved changes will be lost. You can review and save after import.
            </p>
            <div className="flex justify-end gap-2">
              <button onClick={cancelImport}
                className="px-4 py-2 rounded-lg text-sm border cursor-pointer"
                style={{ borderColor: 'var(--color-border)' }}>
                Cancel
              </button>
              <button onClick={applyImport}
                className="px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
                style={{ background: 'var(--color-primary)' }}>
                Confirm Import
              </button>
            </div>
          </div>
        </div>
      )}

      {saveError && (
        <div className="mb-4 p-3 rounded-lg text-sm" style={{ background: 'rgba(239,68,68,0.1)', color: 'var(--color-error)' }}>
          {saveError}
        </div>
      )}

      <div className={isVersionMode ? 'grid grid-cols-1 gap-6' : 'grid grid-cols-3 gap-6'}>
        {/* Left: config */}
        <div className={isVersionMode ? 'space-y-4' : 'col-span-2 space-y-4'}>
          <div className={isVersionMode ? 'grid grid-cols-2 gap-4' : 'grid grid-cols-[1fr_1fr_10rem] gap-4'}>
            <div>
              <label className="block text-sm font-medium mb-1">{isVersionMode ? 'Version name' : 'Name'}</label>
              <input value={agent.name || ''} onChange={e => update('name', e.target.value)}
                className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                style={inputStyle} />
            </div>
            {!isVersionMode && (
            <div>
              <label className="block text-sm font-medium mb-1">Display name <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional, shown on cards)</span></label>
              <input value={agent.display_name || ''} onChange={e => update('display_name', e.target.value)}
                placeholder="Defaults to the name"
                className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                style={inputStyle} />
            </div>
            )}
            {!isVersionMode && (
            <div>
              <label className="block text-sm font-medium mb-1">Type</label>
              <select value={agent.type || 'AGENT'} onChange={e => update('type', e.target.value)}
                className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                style={inputStyle}>
                <option value="AGENT">AGENT</option>
                <option value="LLM_CALL">LLM_CALL</option>
              </select>
            </div>
            )}
          </div>

          {!isVersionMode && (
          <div id="agent-section-overview">
            <label className="block text-sm font-medium mb-1">Description <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span></label>
            <input value={agent.description || ''} onChange={e => update('description', e.target.value)}
              className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
              style={inputStyle} />
          </div>
          )}

          {/* System Prompt Selection */}
          <div id="agent-section-prompt" className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3">System Prompt <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span></h3>
            <div className="space-y-3">
              <div>
                <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Select from System Prompts
                </label>
                <select value={agent.system_prompt_id || ''}
                  onChange={e => {
                    const promptId = e.target.value || null;
                    setAgent(prev => prev ? { ...prev, system_prompt_id: promptId, system_prompt: promptId ? null : prev.system_prompt } as AgentDefinition : prev);
                  }}
                  className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                  style={inputStyle}>
                  <option value="">-- None (use inline prompt) --</option>
                  {systemPrompts.map(sp => (
                    <option key={sp.promptId} value={sp.promptId}>
                      {sp.name} (v{sp.version})
                    </option>
                  ))}
                </select>
                {agent.system_prompt_id && (() => {
                  const sp = systemPrompts.find(s => s.promptId === agent.system_prompt_id);
                  return sp ? (
                    <div className="mt-2">
                      <p className="text-xs mb-1" style={{ color: 'var(--color-success)' }}>
                        Using managed prompt: {sp.name} (v{sp.version})
                      </p>
                      <pre className="text-xs p-3 rounded-lg overflow-auto max-h-48 whitespace-pre-wrap"
                        style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                        {sp.content}
                      </pre>
                    </div>
                  ) : null;
                })()}
              </div>

              {!agent.system_prompt_id && (
                <div>
                  <div className="flex items-center justify-between mb-1">
                    <label className="block text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                      Inline System Prompt
                    </label>
                    <button onClick={() => setPromptExpanded(!promptExpanded)}
                      className="text-xs px-2 py-0.5 rounded cursor-pointer flex items-center gap-1"
                      style={{ color: 'var(--color-primary)', background: 'var(--color-bg-tertiary)' }}>
                      {promptExpanded ? <><Minimize2 size={12} /> Collapse</> : <><Maximize2 size={12} /> Expand</>}
                    </button>
                  </div>
                  <div className="flex items-center gap-2 mb-2">
                    <button onClick={handleGeneratePrompt}
                      disabled={generatingPrompt || (!agent.name && !agent.description && !agent.system_prompt?.trim())}
                      className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-50"
                      style={{ background: 'var(--color-primary)' }}>
                      {generatingPrompt ? <><Loader2 size={12} className="animate-spin" /> Generating...</> : <><Sparkles size={12} /> {agent.system_prompt?.trim() ? 'AI Optimize' : 'AI Generate'}</>}
                    </button>
                    {(!agent.name && !agent.description && !agent.system_prompt?.trim()) && (
                      <span className="text-xs" style={{ color: 'var(--color-text-tertiary)' }}>Enter name, description, or prompt to generate</span>
                    )}
                  </div>
                  <textarea value={agent.system_prompt || ''}
                    onChange={e => update('system_prompt', e.target.value)}
                    rows={promptExpanded ? 30 : 8}
                    className="w-full px-3 py-2 rounded-lg border text-sm font-mono outline-none resize-y"
                    style={inputStyle}
                    placeholder="Enter system prompt directly..." />
                </div>
              )}
            </div>
          </div>

          {/* Model Config */}
          <div className="rounded-xl border mt-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <button
              onClick={() => setModelConfigOpen(!modelConfigOpen)}
              className="w-full flex items-center justify-between p-4 cursor-pointer">
              <div className="flex items-center gap-2">
                <SlidersHorizontal size={16} style={{ color: 'var(--color-text-secondary)' }} />
                <span className="font-medium text-sm">Model Config <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span></span>
              </div>
              {modelConfigOpen ? <ChevronDown size={16} style={{ color: 'var(--color-text-secondary)' }} /> : <ChevronRight size={16} style={{ color: 'var(--color-text-secondary)' }} />}
            </button>
            {modelConfigOpen && (
              <div className="px-4 pb-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
                <div className="grid grid-cols-5 gap-4 pt-3">
                  <div>
                    <label className="block text-sm font-medium mb-1">Model</label>
                    {chatModels.length > 0 ? (
                      <select value={agent.model || ''} onChange={e => update('model', e.target.value)}
                        className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                        style={inputStyle}>
                        <option value="">Default</option>
                        {agent.model && !chatModels.some(m => m.modelId === agent.model) && (
                          <option value={agent.model}>{agent.model} (not in gateway)</option>
                        )}
                        {chatModels.map(m => (
                          <option key={m.modelId} value={m.modelId}>
                            {(m.displayName || m.modelId) + (m.providerName ? ` · ${m.providerName}` : '')}
                          </option>
                        ))}
                      </select>
                    ) : (
                      <input value={agent.model || ''} onChange={e => update('model', e.target.value)}
                        className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                        style={inputStyle}
                        placeholder="e.g. gpt-4" />
                    )}
                  </div>
                  <div>
                    <label className="block text-sm font-medium mb-1 flex items-center gap-1">
                      Temperature
                      <span className="cursor-help flex items-center"
                        title="Controls output randomness. Lower values are more deterministic; higher values are more creative.">
                        <HelpCircle size={12} style={{ color: 'var(--color-text-tertiary)' }} />
                      </span>
                    </label>
                    <input type="number" step="0.1" min="0" max="2"
                      value={agent.temperature ?? ''} onChange={e => update('temperature', e.target.value ? parseFloat(e.target.value) : null)}
                      className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                      placeholder="0.7" />
                  </div>
                  <div>
                    <label className="block text-sm font-medium mb-1 flex items-center gap-1">
                      Thinking Effort
                      <span className="cursor-help flex items-center"
                        title="Controls model reasoning depth. Default uses the provider setting; values like medium/xhigh are accepted and normalized.">
                        <HelpCircle size={12} style={{ color: 'var(--color-text-tertiary)' }} />
                      </span>
                    </label>
                    <select
                      value={agent.thinking_effort ?? ''}
                      onChange={e => update('thinking_effort', e.target.value)}
                      className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                      style={inputStyle}>
                      <option value="">Default</option>
                      <option value="none">none</option>
                      <option value="low">low</option>
                      <option value="high">high</option>
                      <option value="max">max</option>
                    </select>
                  </div>
                  <div>
                    <label className="block text-sm font-medium mb-1 flex items-center gap-1">
                      Max Turns
                      <span className="cursor-help flex items-center"
                        title="Maximum number of turns (model calls) the agent can make before the run stops.">
                        <HelpCircle size={12} style={{ color: 'var(--color-text-tertiary)' }} />
                      </span>
                    </label>
                    <input type="number" min="1"
                      value={agent.max_turns ?? ''} onChange={e => update('max_turns', e.target.value ? parseInt(e.target.value) : null)}
                      className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                      placeholder="20" />
                  </div>
                  <div>
                    <label className="block text-sm font-medium mb-1 flex items-center gap-1">
                      Timeout (s)
                      <span className="cursor-help flex items-center"
                        title="Maximum run duration in seconds before the run is aborted. Only applies to scheduled, API, webhook and workflow runs — chat conversations are not subject to this timeout.">
                        <HelpCircle size={12} style={{ color: 'var(--color-text-tertiary)' }} />
                      </span>
                    </label>
                    <input type="number" min="1"
                      value={agent.timeout_seconds ?? ''} onChange={e => update('timeout_seconds', e.target.value ? parseInt(e.target.value) : null)}
                      className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                      placeholder="600" />
                    <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
                      Applies to runs only (schedules, API runs, webhooks, workflows). Chat conversations are not timed out.
                    </p>
                  </div>
                </div>

                <div className="mt-4">
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input type="checkbox"
                      checked={showMultiModalModel}
                      onChange={e => {
                        setShowMultiModalModel(e.target.checked);
                        if (!e.target.checked) update('multi_modal_model', '');
                      }}
                      className="w-4 h-4 rounded accent-[var(--color-accent)]" />
                    <span className="text-sm font-medium">Enable multi-modal model</span>
                  </label>
                  <p className="text-xs mt-1 ml-6" style={{ color: 'var(--color-text-tertiary)' }}>
                    Only needed when your main model lacks vision / multi-modal capabilities and you need to handle images or files.
                    When a request contains images or file attachments, it will be routed to this model instead.
                  </p>
                  {showMultiModalModel && (
                    <div className="mt-2 ml-6 w-80">
                      {visionModels.length > 0 ? (
                        <select value={agent.multi_modal_model || ''} onChange={e => update('multi_modal_model', e.target.value)}
                          className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                          style={inputStyle}>
                          <option value="">Select a model</option>
                          {agent.multi_modal_model && !visionModels.some(m => m.modelId === agent.multi_modal_model) && (
                            <option value={agent.multi_modal_model}>{agent.multi_modal_model} (not in gateway)</option>
                          )}
                          {visionModels.map(m => (
                            <option key={m.modelId} value={m.modelId}>
                              {(m.displayName || m.modelId) + (m.providerName ? ` · ${m.providerName}` : '')}
                            </option>
                          ))}
                        </select>
                      ) : (
                        <input value={agent.multi_modal_model || ''} onChange={e => update('multi_modal_model', e.target.value)}
                          className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                          style={inputStyle}
                          placeholder="e.g. gpt-4o" />
                      )}
                    </div>
                  )}
                </div>

                <div className="mt-4">
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input type="checkbox"
                      checked={agent.prefer_caption_path === true}
                      onChange={e => update('prefer_caption_path', e.target.checked)}
                      className="w-4 h-4 rounded accent-[var(--color-accent)]" />
                    <span className="text-sm font-medium">Prefer caption tool path</span>
                  </label>
                  <p className="text-xs mt-1 ml-6" style={{ color: 'var(--color-text-tertiary)' }}>
                    Images stay out of the chat history as tool-readable references and are inspected via caption_image on demand,
                    even when the main model supports vision. Keeps a cheap main model in charge for image-heavy workloads.
                  </p>
                </div>

                <div className="mt-4">
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input type="checkbox"
                      checked={agent.enable_memory !== false}
                      onChange={e => update('enable_memory', e.target.checked)}
                      className="w-4 h-4 rounded accent-[var(--color-accent)]" />
                    <span className="text-sm font-medium">Enable memory</span>
                  </label>
                  <p className="text-xs mt-1 ml-6" style={{ color: 'var(--color-text-tertiary)' }}>
                    When on, the agent learns from completed runs and reuses that experience in later runs. Publish to apply changes to live runs.
                  </p>
                </div>

                {isAdmin && !isVersionMode && (
                <div className="mt-4 pt-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input type="checkbox"
                      checked={agent.system_default === true}
                      onChange={e => update('system_default', e.target.checked)}
                      className="w-4 h-4 rounded accent-[var(--color-accent)]" />
                    <span className="text-sm font-medium">System default</span>
                  </label>
                  <p className="text-xs mt-1 ml-6" style={{ color: 'var(--color-text-tertiary)' }}>
                    When enabled, this agent appears in the "Default" section for all users in Chat. Only admins can change this.
                  </p>
                </div>
                )}
              </div>
            )}
          </div>

          {/* Input Template */}
          <div className="rounded-xl border mt-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <button
              onClick={() => setInputTemplateOpen(!inputTemplateOpen)}
              className="w-full flex items-center justify-between p-4 cursor-pointer">
              <div className="flex items-center gap-2">
                <Code size={16} style={{ color: 'var(--color-text-secondary)' }} />
                <span className="font-medium text-sm">Input Template <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span></span>
              </div>
              {inputTemplateOpen ? <ChevronDown size={16} style={{ color: 'var(--color-text-secondary)' }} /> : <ChevronRight size={16} style={{ color: 'var(--color-text-secondary)' }} />}
            </button>
            {inputTemplateOpen && (
              <div className="px-4 pb-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
                <textarea value={agent.input_template || ''}
                  onChange={e => update('input_template', e.target.value)}
                  rows={4}
                  className="w-full px-3 py-2 rounded-lg border text-sm font-mono outline-none resize-y mt-3"
                  style={inputStyle}
                  placeholder="Input template with {{variable}} placeholders..." />
              </div>
            )}
          </div>

          {/* Variables */}
          <div className="rounded-xl border mt-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <button
              onClick={() => setVariablesOpen(!variablesOpen)}
              className="w-full flex items-center justify-between p-4 cursor-pointer">
              <div className="flex items-center gap-2">
                <Braces size={16} style={{ color: 'var(--color-text-secondary)' }} />
                <span className="font-medium text-sm">Variables <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span></span>
                {agent.variables && Object.keys(agent.variables).length > 0 && (
                  <span className="text-xs px-1.5 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                    {Object.keys(agent.variables).length}
                  </span>
                )}
              </div>
              {variablesOpen ? <ChevronDown size={16} style={{ color: 'var(--color-text-secondary)' }} /> : <ChevronRight size={16} style={{ color: 'var(--color-text-secondary)' }} />}
            </button>
            {variablesOpen && (
              <div className="px-4 pb-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
                <p className="text-xs pt-3 mb-3" style={{ color: 'var(--color-text-secondary)' }}>
                  Configure default variable values. These defaults are used by chat and schedule unless overridden.
                </p>
                <KeyValueVariablesEditor
                  value={agent.variables}
                  onChange={value => update('variables', value || {})}
                  keyPlaceholder="Variable key"
                  valuePlaceholder="Default value"
                />
              </div>
            )}
          </div>

          {/* Datasets */}
          <div id="agent-section-datasets" className="rounded-xl border mt-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <button
              onClick={() => { if (!datasetsOpen) loadDatasets(); setDatasetsOpen(!datasetsOpen); }}
              className="w-full flex items-center justify-between p-4 cursor-pointer">
              <div className="flex items-center gap-2">
                <Database size={16} style={{ color: 'var(--color-primary)' }} />
                <span className="font-medium text-sm">Datasets <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span></span>
                {datasetConfig.length > 0 && (
                  <span className="text-xs px-1.5 py-0.5 rounded" style={{ background: 'var(--color-primary)', color: '#fff' }}>
                    {datasetConfig.length}
                  </span>
                )}
              </div>
              {datasetsOpen ? <ChevronDown size={16} style={{ color: 'var(--color-text-secondary)' }} /> : <ChevronRight size={16} style={{ color: 'var(--color-text-secondary)' }} />}
            </button>
            {datasetsOpen && (
              <div className="px-4 pb-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
                <p className="text-xs pt-3 mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                  SESSION datasets give the agent per-session state tools (get_session_state / set_session_state, one record per chat session).
                  GENERAL datasets give record query/insert/update tools for agent-run outputs.
                </p>
                <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)', opacity: 0.7 }}>
                  Tip: SESSION datasets require WRITE or FULL to persist state. At most one GENERAL dataset can be the output target.
                </p>

                {/* Current dataset config */}
                {datasetConfig.length > 0 && (
                  <div className="space-y-2 mb-3">
                    {datasetConfig.map(cfg => {
                      const ds = allDatasets.find(d => d.id === cfg.dataset_id);
                      return (
                        <div key={cfg.dataset_id} className="flex items-center gap-2 px-3 py-2 rounded-lg text-sm"
                          style={{ background: 'var(--color-bg)', border: '1px solid var(--color-border)' }}>
                          <span className="w-1.5 h-1.5 rounded-full flex-shrink-0" style={{ background: 'var(--color-primary)' }} />
                          <span className="font-medium flex-1" style={{ color: 'var(--color-text)' }}>{ds?.name || cfg.dataset_id}</span>
                          {(ds?.type || 'GENERAL') === 'SESSION' ? (
                            <span className="text-[10px] px-1.5 py-0.5 rounded flex-shrink-0"
                              style={{ background: 'rgba(16,185,129,0.15)', color: '#10b981' }}>SESSION</span>
                          ) : null}
                          <select value={cfg.permission}
                            onChange={e => changeDatasetPermission(cfg.dataset_id, e.target.value as 'READ' | 'WRITE' | 'FULL')}
                            className="text-xs px-1.5 py-0.5 rounded border outline-none"
                            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
                            <option value="READ">READ</option>
                            <option value="WRITE">WRITE</option>
                            <option value="FULL">FULL</option>
                          </select>
                          {(ds?.type || 'GENERAL') !== 'SESSION' && (cfg.is_output ? (
                            <button onClick={clearOutputDataset}
                              className="text-xs px-1.5 py-0.5 rounded flex-shrink-0 cursor-pointer"
                              style={{ background: 'var(--color-primary)', color: '#fff' }}
                              title="Click to unset output">output</button>
                          ) : (cfg.permission !== 'READ') ? (
                            <button onClick={() => setOutputDataset(cfg.dataset_id)}
                              className="text-xs px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                              style={{ color: 'var(--color-text-secondary)', border: '1px dashed var(--color-border)' }}
                              title="Set as output dataset">output</button>
                          ) : (
                            <span className="text-xs flex-shrink-0" style={{ color: 'var(--color-text-secondary)', opacity: 0.4 }}>—</span>
                          ))}
                          <button onClick={() => removeDatasetConfig(cfg.dataset_id)}
                            className="cursor-pointer rounded flex-shrink-0"
                            style={{ color: 'var(--color-text-secondary)' }}>
                            <X size={14} />
                          </button>
                        </div>
                      );
                    })}
                  </div>
                )}

                {/* Add dataset */}
                <div className="relative">
                  <div className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg border text-sm" style={inputStyle}>
                    <Search size={14} style={{ color: 'var(--color-text-secondary)', flexShrink: 0 }} />
                    <input value={datasetSearch} onChange={e => setDatasetSearch(e.target.value)}
                      onFocus={() => setDatasetFocused(true)}
                      onBlur={() => setDatasetFocused(false)}
                      className="flex-1 bg-transparent outline-none text-sm"
                      placeholder="Add dataset..." />
                  </div>
                  {(datasetFocused || datasetSearch) && (
                    <div className="absolute z-10 mt-1 w-full rounded-lg border shadow-lg overflow-auto"
                      onMouseDown={e => e.preventDefault()}
                      style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', maxHeight: '200px' }}>
                      {allDatasets
                        .filter(d => !datasetConfig.some(c => c.dataset_id === d.id))
                        .filter(d => !datasetSearch || d.name.toLowerCase().includes(datasetSearch.toLowerCase()))
                        .map(d => (
                          <button key={d.id}
                            onClick={() => addDatasetConfig(d.id)}
                            className="w-full px-3 py-2 text-left text-sm cursor-pointer hover:bg-[var(--color-bg-tertiary)] flex items-center gap-2"
                            style={{ borderBottom: '1px solid var(--color-border)' }}>
                            <span className="w-1.5 h-1.5 rounded-full flex-shrink-0" style={{ background: 'var(--color-text-secondary)' }} />
                            <span style={{ color: 'var(--color-text)' }}>{d.name}</span>
                            {(d.type || 'GENERAL') === 'SESSION' && (
                              <span className="text-[10px] px-1.5 py-0.5 rounded flex-shrink-0"
                                style={{ background: 'rgba(16,185,129,0.15)', color: '#10b981' }}>SESSION</span>
                            )}
                          </button>
                        ))}
                      {allDatasets.filter(d => !datasetConfig.some(c => c.dataset_id === d.id)).length === 0 && (
                        <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                          {allDatasets.length === 0 ? 'No datasets available' : 'All datasets added'}
                        </div>
                      )}
                    </div>
                  )}
                </div>
              </div>
            )}
          </div>

          {/* Knowledge Spaces */}
          {agent.type !== 'LLM_CALL' && (
            <div id="agent-section-knowledge" className="rounded-xl border mt-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <button
                type="button"
                onClick={() => { if (!knowledgeOpen) void loadKnowledgeBases(); setKnowledgeOpen(!knowledgeOpen); }}
                className="w-full flex items-center justify-between p-4 cursor-pointer">
                <div className="flex items-center gap-2">
                  <BookOpen size={16} style={{ color: 'var(--color-primary)' }} />
                  <span className="font-medium text-sm">Knowledge Spaces <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional, max 5)</span></span>
                  {knowledgeConfig.length > 0 && (
                    <span className="text-xs px-1.5 py-0.5 rounded" style={{ background: 'var(--color-primary)', color: '#fff' }}>
                      {knowledgeConfig.length}
                    </span>
                  )}
                </div>
                {knowledgeOpen ? <ChevronDown size={16} style={{ color: 'var(--color-text-secondary)' }} /> : <ChevronRight size={16} style={{ color: 'var(--color-text-secondary)' }} />}
              </button>
              {knowledgeOpen && (
                <div className="px-4 pb-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
                  <p className="text-xs pt-3 mb-2" style={{ color: 'var(--color-text-secondary)' }}>
                    Mount company knowledge spaces for in-process search, required-reading pinned rules, and line-level citations in interactive Chat sessions.
                    {!isPersonalFork && ' Shared published agents can only mount PUBLIC knowledge spaces.'}
                  </p>

                  {knowledgeConfig.length > 0 && (
                    <div className="space-y-2 mb-3">
                      {knowledgeConfig.map(cfg => {
                        const kb = allKnowledgeBases.find(b => b.id === cfg.knowledge_base_id);
                        const isPrivateOnShared = !isPersonalFork && kb?.visibility === 'PRIVATE';
                        return (
                          <div key={cfg.knowledge_base_id} className="flex items-center gap-2 px-3 py-2 rounded-lg text-sm flex-wrap"
                            style={{ background: 'var(--color-bg)', border: `1px solid ${isPrivateOnShared ? 'var(--color-warning)' : 'var(--color-border)'}` }}>
                            {kb?.visibility === 'PRIVATE'
                              ? <Lock size={13} style={{ color: 'var(--color-warning)' }} />
                              : <Globe size={13} style={{ color: 'var(--color-primary)' }} />}
                            <span className="font-medium flex-1 min-w-0 truncate" style={{ color: 'var(--color-text)' }}>
                              {kb?.name || cfg.knowledge_base_id}
                            </span>
                            {isPrivateOnShared && (
                              <span className="text-[10px] px-1.5 py-0.5 rounded"
                                style={{ background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
                                Private — blocks publish
                              </span>
                            )}
                            <button
                              type="button"
                              onClick={() => toggleKnowledgePropose(cfg.knowledge_base_id)}
                              className="text-xs px-2 py-0.5 rounded-full border cursor-pointer shrink-0"
                              style={{
                                borderColor: cfg.allow_propose ? 'var(--color-primary)' : 'var(--color-border)',
                                background: cfg.allow_propose ? 'var(--color-primary-bg)' : 'transparent',
                                color: cfg.allow_propose ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                              }}
                              title="Allow agent to submit partial-patch change proposals (editor approves)"
                            >
                              {cfg.allow_propose ? 'Propose: ON' : 'Propose: OFF'}
                            </button>
                            <button
                              type="button"
                              onClick={() => removeKnowledgeConfig(cfg.knowledge_base_id)}
                              className="cursor-pointer rounded flex-shrink-0"
                              style={{ color: 'var(--color-text-secondary)' }}>
                              <X size={14} />
                            </button>
                          </div>
                        );
                      })}
                    </div>
                  )}

                  <div className="relative">
                    <div className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg border text-sm" style={inputStyle}>
                      <Search size={14} style={{ color: 'var(--color-text-secondary)', flexShrink: 0 }} />
                      <input
                        value={knowledgeSearch}
                        disabled={knowledgeConfig.length >= 5}
                        onChange={e => setKnowledgeSearch(e.target.value)}
                        onFocus={() => { void loadKnowledgeBases(); setKnowledgeFocused(true); }}
                        onBlur={() => setKnowledgeFocused(false)}
                        className="flex-1 bg-transparent outline-none text-sm disabled:opacity-50"
                        placeholder={knowledgeConfig.length >= 5 ? 'Maximum 5 knowledge spaces mounted' : 'Add knowledge space...'}
                      />
                    </div>
                    {(knowledgeFocused || knowledgeSearch) && knowledgeConfig.length < 5 && (
                      <div className="absolute z-10 mt-1 w-full rounded-lg border shadow-lg overflow-auto"
                        onMouseDown={e => e.preventDefault()}
                        style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', maxHeight: '220px' }}>
                        {allKnowledgeBases
                          .filter(kb => !knowledgeConfig.some(c => c.knowledge_base_id === kb.id))
                          .filter(kb => !knowledgeSearch || kb.name.toLowerCase().includes(knowledgeSearch.toLowerCase()))
                          .map(kb => {
                            const blocked = isPublishedShared && kb.visibility === 'PRIVATE';
                            const draftOnlyPrivate = !isPersonalFork && !isPublishedShared && kb.visibility === 'PRIVATE';
                            return (
                              <button
                                key={kb.id}
                                type="button"
                                disabled={blocked}
                                onClick={() => addKnowledgeConfig(kb.id)}
                                className={`w-full px-3 py-2 text-left text-sm flex items-center gap-2 ${blocked ? 'opacity-45 cursor-not-allowed' : 'cursor-pointer hover:bg-[var(--color-bg-tertiary)]'}`}
                                style={{ borderBottom: '1px solid var(--color-border)' }}>
                                {kb.visibility === 'PUBLIC'
                                  ? <Globe size={13} style={{ color: 'var(--color-primary)' }} />
                                  : <Lock size={13} style={{ color: draftOnlyPrivate ? 'var(--color-warning)' : 'var(--color-text-secondary)' }} />}
                                <span className="flex-1 truncate" style={{ color: 'var(--color-text)' }}>{kb.name}</span>
                                <span className="text-[10px]" style={{ color: draftOnlyPrivate ? 'var(--color-warning)' : 'var(--color-text-secondary)' }}>
                                  {blocked ? 'PRIVATE (cannot publish)' : draftOnlyPrivate ? 'PRIVATE · draft only' : kb.visibility}
                                </span>
                              </button>
                            );
                          })}
                        {allKnowledgeBases.filter(kb => !knowledgeConfig.some(c => c.knowledge_base_id === kb.id)).length === 0 && (
                          <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                            {allKnowledgeBases.length === 0 ? 'No active knowledge spaces available' : 'All accessible spaces added'}
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                </div>
              )}
            </div>
          )}

          {/* Response Schema - only for LLM_CALL */}
          {agent.type === 'LLM_CALL' && (
            <ResponseSchemaEditor
              value={agent.response_schema}
              onChange={v => update('response_schema', v)}
              inputStyle={inputStyle}
            />
          )}

          {/* Outcome Guard & Harness summary (read-only view, preserved on save) */}
          {agent.type !== 'LLM_CALL' && (
            <OutcomeGuardConfigCard
              guard={agent.outcome_guard}
              budget={agent.budget_config}
              doomLoop={agent.doom_loop_config}
              responseSchemaStrict={agent.response_schema_strict}
              decideFailClosed={agent.decide_fail_closed}
            />
          )}

          {/* Tools - not shown for LLM_CALL */}
          {agent.type !== 'LLM_CALL' && (
          <div id="agent-section-tools" className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3 flex items-center gap-2">
              <Wrench size={16} style={{ color: '#f59e0b' }} /> Tools <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span>
              {agent.tools && agent.tools.length > 0 && (
                <span className="text-[10px] px-1.5 py-0.5 rounded-full" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                  {agent.tools.length} selected
                </span>
              )}
            </h3>

            {/* Selected tools summary */}
            {agent.tools && agent.tools.length > 0 && (
              <div className="flex flex-wrap gap-1.5 mb-3 pb-3 border-b" style={{ borderColor: 'var(--color-border)' }}>
                {agent.tools.map((toolRef: ToolRef) => {
                  const isApiTool = toolRef.id.startsWith('api-app:') || toolRef.id.startsWith('api-service:') || toolRef.id.startsWith('api-operation:');
                  const isMcpTool = toolRef.id.startsWith('mcp-tool:');
                  const isLlmCall = toolRef.id.startsWith('llm-call:');
                  const isSelfHarness = isSelfHarnessToolId(toolRef.id);
                  const tool = (isApiTool || isMcpTool || isLlmCall || isSelfHarness) ? null : allTools.find(t => t.id === toolRef.id);
                  const referenceIssue = isApiTool ? findReferenceIssue(agent.health, 'API', toolRef.id) : undefined;
                  const brokenReference = referenceIssue?.state === 'BROKEN';
                  const displayName = isApiTool ? getApiToolDisplayName(toolRef)
                    : isMcpTool ? getMcpToolDisplayName(toolRef)
                    : isLlmCall ? (llmCallAgents.find(a => a.id === toolRef.id.substring('llm-call:'.length))?.name || toolRef.id)
                    : isSelfHarness ? toolRef.id.substring(`${SELF_HARNESS_GROUP_ID}:`.length)
                    : (tool?.name || toolRef.id);
                  const color = brokenReference ? '#dc2626'
                    : isLlmCall ? '#ec4899' : isApiTool ? '#10b981' : isSelfHarness ? '#06b6d4' : (toolRef.type || tool?.type) === 'MCP' ? '#8b5cf6' : '#f59e0b';
                  return (
                    <span key={`${toolRef.id}:${toolRef.source || ''}`}
                      title={referenceIssue?.message || undefined}
                      className="inline-flex items-center gap-1 px-2 py-0.5 rounded text-[11px]"
                      style={{ background: `${color}10`, border: `1px solid ${color}30` }}>
                      <span style={{ color }}>{displayName}</span>
                      <button onClick={() => {
                        if (isMcpTool) {
                          removeMcpTool(toolRef);
                        } else {
                          update('tools', agent.tools.filter((t: ToolRef) => t.id !== toolRef.id));
                        }
                      }}
                        className="cursor-pointer rounded hover:opacity-70" style={{ color }}>
                        <X size={10} />
                      </button>
                    </span>
                  );
                })}
              </div>
            )}

            {/* Builtin Tools */}
            <ToolSection
              title="Builtin"
              color="#f59e0b"
              items={allTools.filter(t => t.type === 'BUILTIN' && t.id !== 'builtin-service-api' && t.category !== 'Self Harness')}
              selectedIds={agent.tools?.map((t: ToolRef) => t.id) || []}
              onToggle={(id, selected) => {
                if (selected) {
                  update('tools', (agent.tools || []).filter((t: ToolRef) => t.id !== id));
                } else {
                  const tool = allTools.find(t => t.id === id);
                  update('tools', [...(agent.tools || []), { id, type: 'BUILTIN', source: tool?.category }]);
                }
              }}
            />

            {/* Self Harness Tools */}
            <ToolSection
              title="Self Harness"
              color="#06b6d4"
              items={selfHarnessToolItems}
              selectedIds={selfHarnessSelectedIds}
              onToggle={(id, selected) => toggleSelfHarnessTool(id, selected)}
              groupOf={t => t.category}
              onGroupToggle={(ids, allSelected) => toggleSelfHarnessGroup(ids, allSelected)}
            />

            {/* LLM Call Tools */}
            <ToolSection
              title="LLM Call"
              color="#ec4899"
              items={llmCallAgents.map(a => ({
                id: `llm-call:${a.id}`,
                name: a.name,
                description: a.description,
                type: 'LLM_CALL',
                category: 'LLM Call',
                config: {},
                enabled: true,
              }))}
              selectedIds={agent.tools?.map((t: ToolRef) => t.id) || []}
              onToggle={(id, selected) => {
                if (selected) {
                  update('tools', agent.tools.filter((t: ToolRef) => t.id !== id));
                } else {
                  update('tools', [...(agent.tools || []), { id, type: 'LLM_CALL' }]);
                }
              }}
            />

            {/* MCP Tools */}
            <div className="mt-2 rounded-lg border" style={{ borderColor: 'var(--color-border)' }}>
              <button
                className="w-full flex items-center justify-between px-3 py-2 text-xs font-medium cursor-pointer hover:bg-[var(--color-bg-tertiary)] rounded-lg"
                onClick={() => setShowMcp(!showMcp)}>
                <div className="flex items-center gap-2">
                  <span className="w-2 h-2 rounded-full" style={{ background: '#8b5cf6' }} />
                  <span>MCP</span>
                  {mcpServers.length > 0 && agent.tools?.some((t: ToolRef) => t.type === 'MCP') && (
                    <span className="text-[10px] px-1 rounded-full" style={{ background: '#8b5cf620', color: '#8b5cf6' }}>
                      {agent.tools.filter((t: ToolRef) => t.type === 'MCP').length}
                    </span>
                  )}
                </div>
                {showMcp ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
              </button>
              {showMcp && (
                <>{mcpServers.length === 0 ? (
                <div className="px-3 py-2 text-xs border-t" style={{ color: 'var(--color-text-secondary)', borderColor: 'var(--color-border)' }}>No MCP servers available</div>
              ) : (
                <div className="border-t max-h-[400px] overflow-auto" style={{ borderColor: 'var(--color-border)' }}>
                {mcpServers.map(server => {
                  const serverFullySelected = isMcpServerFullySelected(server.id);
                  const individualToolCount = (agent.tools || []).filter((t: ToolRef) => t.id.startsWith(`mcp-tool:${server.id}:`)).length;
                  return (
                  <div key={server.id} className="border-t first:border-t-0" style={{ borderColor: 'var(--color-border)' }}>
                    <div className="flex items-center px-3 py-1.5">
                      <button
                        className="flex-1 flex items-center gap-2 text-xs cursor-pointer text-left"
                        onClick={() => toggleMcpServer(server.id)}>
                        {expandedMcpServer === server.id ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
                        <span className="font-medium">{server.name}</span>
                        {individualToolCount > 0 && (
                          <span className="text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>
                            {individualToolCount} tool{individualToolCount > 1 ? 's' : ''}
                          </span>
                        )}
                      </button>
                      <button
                        className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                        style={{
                          background: (serverFullySelected || (server.enabled === false)) ? 'var(--color-bg-tertiary)' : '#8b5cf620',
                          color: (serverFullySelected || (server.enabled === false)) ? 'var(--color-text-secondary)' : '#8b5cf6',
                        }}
                        disabled={!!(serverFullySelected || server.enabled === false)}
                        onClick={() => addMcpServerAll(server.id)}>
                        {serverFullySelected ? 'Added' : 'Add All'}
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
                        ) : mcpServerTools[server.id].length === 0 ? (
                          <div className="px-3 py-1 text-xs" style={{ color: 'var(--color-text-secondary)' }}>No tools available</div>
                        ) : (
                          mcpServerTools[server.id].map(tool => {
                            const toolSelected = isMcpToolSelected(server.id, tool.name);
                            return (
                              <div key={tool.name}
                                className="flex items-center justify-between px-3 py-0.5 text-xs hover:bg-[var(--color-bg-tertiary)] rounded">
                                <span className="truncate flex-1">{tool.name}</span>
                                <button
                                  className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                                  style={{
                                    background: (toolSelected || serverFullySelected) ? 'var(--color-bg-tertiary)' : '#8b5cf620',
                                    color: (toolSelected || serverFullySelected) ? 'var(--color-text-secondary)' : '#8b5cf6',
                                  }}
                                    disabled={!!(toolSelected || serverFullySelected)}
                                    onClick={() => {
                                      const toolRefId = `mcp-tool:${server.id}:${tool.name}`;
                                      if (toolSelected) {
                                        removeMcpTool({ id: toolRefId, type: 'MCP' });
                                      } else {
                                        addMcpTool(server.id, tool.name);
                                      }
                                    }}>
                                  {serverFullySelected ? '✓' : toolSelected ? 'Added' : 'Add'}
                                </button>
                              </div>
                            );
                          })
                        )}
                      </div>
                    )}
                  </div>
                  );
                })}
                </div>
              )}
            </>
          )}
            </div>

            {/* Service API Tools */}
            <div className="mt-2 rounded-lg border" style={{ borderColor: 'var(--color-border)' }}>
              <button
                className="w-full flex items-center justify-between px-3 py-2 text-xs font-medium cursor-pointer hover:bg-[var(--color-bg-tertiary)] rounded-lg"
                onClick={() => { setShowApiPicker(!showApiPicker); if (!apiAppsLoaded) loadApiApps(); }}>
                <div className="flex items-center gap-2">
                  <span className="w-2 h-2 rounded-full" style={{ background: '#10b981' }} />
                  <span>Service API</span>
                  {agent.tools?.some((t: ToolRef) => t.id.startsWith('api-app:') || t.id.startsWith('api-service:') || t.id.startsWith('api-operation:')) && (
                    <span className="text-[10px] px-1 rounded-full" style={{ background: '#10b98120', color: '#10b981' }}>
                      {agent.tools.filter((t: ToolRef) => t.id.startsWith('api-app:') || t.id.startsWith('api-service:') || t.id.startsWith('api-operation:')).length}
                    </span>
                  )}
                </div>
                {showApiPicker ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
              </button>
              {showApiPicker && (
                <div className="border-t" style={{ borderColor: 'var(--color-border)' }}>
                  {!apiAppsLoaded ? (
                    <div className="px-3 py-2 text-xs flex items-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
                      <Loader2 size={12} className="animate-spin" /> Loading...
                    </div>
                  ) : apiApps.length === 0 ? (
                    <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>No API apps available</div>
                  ) : (
                    <div className="max-h-[400px] overflow-auto">
                    {apiApps.map(app => {
                      const appAdded = agent.tools?.some((t: ToolRef) => t.id === `api-app:${app.name}`);
                      return (
                      <div key={app.name} className="border-t first:border-t-0" style={{ borderColor: 'var(--color-border)' }}>
                        <div className="flex items-center px-3 py-1.5">
                          <button
                            className="flex-1 flex items-center gap-2 text-xs cursor-pointer text-left"
                            onClick={() => toggleApiApp(app.name)}>
                            {expandedApiApp === app.name ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
                            <span className="font-medium">{app.name}</span>
                            {app.version && (
                              <span className="text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>v{app.version}</span>
                            )}
                          </button>
                          <button
                            className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer"
                            style={{
                              background: appAdded ? 'var(--color-bg-tertiary)' : '#10b98120',
                              color: appAdded ? 'var(--color-text-secondary)' : '#10b981',
                            }}
                            disabled={!!appAdded}
                            onClick={() => addApiAppTool(app.name)}>
                            {appAdded ? 'Added' : 'Add All'}
                          </button>
                        </div>
                        {expandedApiApp === app.name && (
                          <div className="pl-6 pb-1">
                            {!apiAppServices[app.name] ? (
                              <div className="px-3 py-1 text-xs flex items-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
                                <Loader2 size={10} className="animate-spin" /> Loading...
                              </div>
                            ) : apiAppServices[app.name].length === 0 ? (
                              <div className="px-3 py-1 text-xs" style={{ color: 'var(--color-text-secondary)' }}>No services</div>
                            ) : (
                              apiAppServices[app.name].map(svc => {
                                const svcToolId = `api-service:${app.name}:${svc.name}`;
                                const svcAdded = agent.tools?.some((t: ToolRef) => t.id === svcToolId);
                                const svcKey = `${app.name}:${svc.name}`;
                                const isExpanded = expandedApiService === svcKey;
                                return (
                                  <div key={svc.name}>
                                    <div className="flex items-center justify-between px-3 py-1 text-xs hover:bg-[var(--color-bg-tertiary)] rounded">
                                      <button
                                        className="flex items-center gap-2 flex-1 min-w-0 cursor-pointer text-left"
                                        onClick={() => setExpandedApiService(isExpanded ? null : svcKey)}>
                                        {isExpanded ? <ChevronDown size={10} /> : <ChevronRight size={10} />}
                                        <span className="font-medium truncate">{svc.name}</span>
                                        <span className="text-[10px] flex-shrink-0" style={{ color: 'var(--color-text-secondary)' }}>
                                          {svc.operation_count} ops
                                        </span>
                                      </button>
                                      <button
                                        className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                                        style={{
                                          background: (svcAdded || appAdded) ? 'var(--color-bg-tertiary)' : '#10b98120',
                                          color: (svcAdded || appAdded) ? 'var(--color-text-secondary)' : '#10b981',
                                        }}
                                        disabled={!!(svcAdded || appAdded)}
                                        onClick={() => addApiServiceTool(app.name, svc.name)}>
                                        {appAdded ? 'App added' : svcAdded ? 'Added' : 'Add All'}
                                      </button>
                                    </div>
                                    {isExpanded && svc.operations && (
                                      <div className="pl-6 pb-0.5">
                                        {svc.operations.map(op => {
                                          const opToolId = `api-operation:${app.name}:${svc.name}:${op.name}`;
                                          const opAdded = agent.tools?.some((t: ToolRef) => t.id === opToolId);
                                          const parentAdded = appAdded || svcAdded;
                                          return (
                                            <div key={op.name}
                                              className="flex items-center justify-between px-3 py-0.5 text-xs hover:bg-[var(--color-bg-tertiary)] rounded">
                                              <div className="flex items-center gap-2 flex-1 min-w-0">
                                                {op.method && (
                                                  <span className="text-[9px] font-mono px-1 rounded flex-shrink-0"
                                                    style={{
                                                      background: op.method === 'GET' ? '#3b82f615' : op.method === 'POST' ? '#10b98115' : op.method === 'PUT' ? '#f59e0b15' : '#ef444415',
                                                      color: op.method === 'GET' ? '#3b82f6' : op.method === 'POST' ? '#10b981' : op.method === 'PUT' ? '#f59e0b' : '#ef4444',
                                                    }}>
                                                    {op.method}
                                                  </span>
                                                )}
                                                <span className="truncate">{op.name}</span>
                                              </div>
                                              <button
                                                className="text-[10px] px-1.5 py-0.5 rounded cursor-pointer flex-shrink-0"
                                                style={{
                                                  background: (opAdded || parentAdded) ? 'var(--color-bg-tertiary)' : '#10b98120',
                                                  color: (opAdded || parentAdded) ? 'var(--color-text-secondary)' : '#10b981',
                                                }}
                                                disabled={!!(opAdded || parentAdded)}
                                                onClick={() => addApiOperationTool(app.name, svc.name, op.name)}>
                                                {parentAdded ? '✓' : opAdded ? 'Added' : 'Add'}
                                              </button>
                                            </div>
                                          );
                                        })}
                                      </div>
                                    )}
                                  </div>
                                );
                              })
                            )}
                          </div>
                        )}
                      </div>
                      );
                    })}
                    </div>
                  )}
                </div>
              )}
            </div>
          </div>
          )}

          {/* Subagents & Skills - not shown for LLM_CALL */}
          {agent.type !== 'LLM_CALL' && (
          <>
          {/* Subagents */}
          <div id="agent-section-subagents" className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3 flex items-center gap-2">
              <Users size={16} style={{ color: '#8b5cf6' }} /> Subagents <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span>
            </h3>
            <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)' }}>
              Select agents to load as subagents when this agent is used in a chat session.
            </p>

            {/* Selected subagents */}
            {agent.subagent_ids && agent.subagent_ids.length > 0 ? (
              <div className="flex flex-wrap gap-2 mb-3">
                {agent.subagent_ids.map((subAgentId: string) => {
                  const subAgent = allAgents.find(a => a.id === subAgentId);
                  return (
                    <span key={subAgentId}
                      className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg text-xs"
                      style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}>
                      <span className="w-1.5 h-1.5 rounded-full" style={{ background: '#8b5cf6' }} />
                      <span className="font-medium">{subAgent?.name || subAgentId}</span>
                      <button onClick={() => update('subagent_ids', agent.subagent_ids!.filter((id: string) => id !== subAgentId))}
                        className="cursor-pointer ml-0.5 rounded hover:bg-[var(--color-bg-tertiary)]"
                        style={{ color: 'var(--color-text-secondary)' }}>
                        <X size={12} />
                      </button>
                    </span>
                  );
                })}
              </div>
            ) : (
              <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)' }}>No subagents selected</p>
            )}

            {/* Add subagents */}
            <div className="relative">
              <div className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg border text-sm"
                style={inputStyle}>
                <Search size={14} style={{ color: 'var(--color-text-secondary)', flexShrink: 0 }} />
                <input value={subAgentSearch} onChange={e => setSubAgentSearch(e.target.value)}
                  onFocus={() => setSubAgentFocused(true)}
                  onBlur={() => setSubAgentFocused(false)}
                  className="flex-1 bg-transparent outline-none text-sm"
                  placeholder="Click to browse or type to filter agents..." />
              </div>
              {(subAgentFocused || subAgentSearch) && (
                // preventDefault on mousedown keeps the input focused so clicking a candidate doesn't trigger blur first
                <div className="absolute z-10 mt-1 w-full rounded-lg border shadow-lg overflow-auto"
                  onMouseDown={e => e.preventDefault()}
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', maxHeight: '200px' }}>
                  {allAgents
                    .filter(a => !agent.subagent_ids?.includes(a.id))
                    .filter(a => !subAgentSearch || a.name.toLowerCase().includes(subAgentSearch.toLowerCase()) || a.type?.toLowerCase().includes(subAgentSearch.toLowerCase()))
                    .map(a => (
                      <button key={a.id}
                        onClick={() => {
                          const currentIds = agent.subagent_ids || [];
                          update('subagent_ids', [...currentIds, a.id]);
                          setSubAgentSearch('');
                        }}
                        className="w-full px-3 py-2 text-left text-xs flex items-center gap-2 cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
                        style={{ borderBottom: '1px solid var(--color-border)' }}>
                        <span className="w-1.5 h-1.5 rounded-full flex-shrink-0" style={{ background: '#8b5cf6' }} />
                        <span className="font-medium">{a.name}</span>
                        <span className="text-[10px] px-1 rounded ml-auto"
                          style={{ background: '#8b5cf615', color: '#8b5cf6' }}>
                          {a.type}
                        </span>
                        {a.description && (
                          <span className="text-[10px] truncate" style={{ color: 'var(--color-text-secondary)' }}>{a.description}</span>
                        )}
                      </button>
                    ))}
                  {allAgents
                    .filter(a => !agent.subagent_ids?.includes(a.id))
                    .filter(a => !subAgentSearch || a.name.toLowerCase().includes(subAgentSearch.toLowerCase())).length === 0 && (
                    <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                      {subAgentSearch ? 'No matching agents' : 'No more agents available'}
                    </div>
                  )}
                </div>
              )}
            </div>
          </div>

          {/* Skills */}
          <div id="agent-section-skills" className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3 flex items-center gap-2">
              <Sparkles size={16} style={{ color: '#ec4899' }} /> Skills <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span>
            </h3>
            <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)' }}>
              Select skills to enhance this agent's capabilities.
            </p>

            {/* Selected skills */}
            {agent.skill_ids && agent.skill_ids.length > 0 ? (
              <div className="flex flex-wrap gap-2 mb-3">
                {agent.skill_ids.map((skillId: string) => {
                  const skill = allSkills.find(s => s.id === skillId);
                  const referenceIssue = findReferenceIssue(agent.health, 'SKILL', skillId);
                  const brokenReference = referenceIssue?.state === 'BROKEN';
                  return (
                    <span key={skillId}
                      title={referenceIssue?.message || undefined}
                      className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg text-xs"
                      style={{
                        background: brokenReference ? 'rgba(220,38,38,0.06)' : 'var(--color-bg-tertiary)',
                        border: brokenReference ? '1px solid rgba(220,38,38,0.35)' : '1px solid var(--color-border)',
                      }}>
                      <span className="w-1.5 h-1.5 rounded-full" style={{ background: brokenReference ? '#dc2626' : '#ec4899' }} />
                      <span className="font-medium">{skill?.name || referenceIssue?.ref_name || skillId}</span>
                      <span className="text-[10px] px-1 rounded"
                        style={{ background: brokenReference ? 'rgba(220,38,38,0.1)' : '#ec489915', color: brokenReference ? '#dc2626' : '#ec4899' }}>
                        {brokenReference ? 'missing' : (skill?.namespace || 'custom')}
                      </span>
                      <button onClick={() => update('skill_ids', agent.skill_ids!.filter((id: string) => id !== skillId))}
                        className="cursor-pointer ml-0.5 rounded hover:bg-[var(--color-bg-tertiary)]"
                        style={{ color: 'var(--color-text-secondary)' }}>
                        <X size={12} />
                      </button>
                    </span>
                  );
                })}
              </div>
            ) : (
              <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)' }}>No skills selected</p>
            )}

            {/* Add skills */}
            <div className="relative">
              <div className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg border text-sm"
                style={inputStyle}>
                <Search size={14} style={{ color: 'var(--color-text-secondary)', flexShrink: 0 }} />
                <input value={skillSearch} onChange={e => setSkillSearch(e.target.value)}
                  onFocus={() => setSkillFocused(true)}
                  onBlur={() => setSkillFocused(false)}
                  className="flex-1 bg-transparent outline-none text-sm"
                  placeholder="Click to browse or type to filter skills..." />
              </div>
              {(skillFocused || skillSearch) && (
                <div className="absolute z-10 mt-1 w-full rounded-lg border shadow-lg overflow-auto"
                  onMouseDown={e => e.preventDefault()}
                  style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', maxHeight: '200px' }}>
                  {allSkills
                    .filter(s => !agent.skill_ids?.includes(s.id))
                    .filter(s => !skillSearch || s.name.toLowerCase().includes(skillSearch.toLowerCase()) || s.namespace?.toLowerCase().includes(skillSearch.toLowerCase()))
                    .map(s => (
                      <button key={s.id}
                        onClick={() => {
                          const currentIds = agent.skill_ids || [];
                          update('skill_ids', [...currentIds, s.id]);
                          setSkillSearch('');
                        }}
                        className="w-full px-3 py-2 text-left text-xs flex items-center gap-2 cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
                        style={{ borderBottom: '1px solid var(--color-border)' }}>
                        <span className="w-1.5 h-1.5 rounded-full flex-shrink-0" style={{ background: '#ec4899' }} />
                        <span className="font-medium">{s.name}</span>
                        <span className="text-[10px] px-1 rounded ml-auto"
                          style={{ background: '#ec489915', color: '#ec4899' }}>
                          {s.namespace}
                        </span>
                        {s.description && (
                          <span className="text-[10px] truncate" style={{ color: 'var(--color-text-secondary)' }}>{s.description}</span>
                        )}
                      </button>
                    ))}
                  {allSkills
                    .filter(s => !agent.skill_ids?.includes(s.id))
                    .filter(s => !skillSearch || s.name.toLowerCase().includes(skillSearch.toLowerCase())).length === 0 && (
                    <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                      {skillSearch ? 'No matching skills' : 'No more skills available'}
                    </div>
                  )}
                </div>
              )}
            </div>

            {runtimeGaps.length > 0 && (
              <div className="mt-3 rounded-lg border p-3 text-xs"
                style={{ background: 'rgba(245,158,11,0.08)', borderColor: 'rgba(245,158,11,0.35)' }}>
                <div className="flex items-start gap-2">
                  <AlertTriangle size={14} style={{ color: '#f59e0b', flexShrink: 0, marginTop: 1 }} />
                  <div className="flex-1">
                    <p className="font-medium" style={{ color: 'var(--color-text)' }}>
                      Skill scripts need model tools that are not bound on this agent.
                    </p>
                    <ul className="mt-1 space-y-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                      {runtimeGaps.map(gap => (
                        <li key={gap.skillId}>
                          {gap.skillName}: {gap.missingTools.join(', ')}
                        </li>
                      ))}
                    </ul>
                    {!isVersionMode && runtimeSuggestedRefs.length > 0 && (
                      <button type="button" onClick={addMissingRuntimeTools}
                        className="mt-2 inline-flex items-center gap-1 px-2 py-1 rounded cursor-pointer"
                        style={{ background: 'rgba(245,158,11,0.15)', color: '#b45309' }}>
                        <Plus size={12} /> Add missing builtin tools
                      </button>
                    )}
                  </div>
                </div>
              </div>
            )}
          </div>
          </>
          )}

          {/* Sandbox Configuration */}
          {agent.type === 'AGENT' && (
            <SandboxConfigSection
              key={agent.id || 'new'}
              config={agent.sandbox_config}
              onChange={(key, value) => setAgent(prev => prev ? {
                ...prev,
                sandbox_config: { ...(prev.sandbox_config || {}), [key]: value }
              } as AgentDefinition : prev)}
              onEnvChange={(envVars) => setAgent(prev => prev ? {
                ...prev,
                sandbox_config: { ...(prev.sandbox_config || {}), env_vars: envVars }
              } as AgentDefinition : prev)}
              inputStyle={inputStyle}
            />
          )}
        </div>

        {/* Right: info + test + runs */}
        {!isVersionMode && (
        <div className="space-y-4">
          {/* Info */}
          <div className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3">Info</h3>
            <dl className="text-xs space-y-2" style={{ color: 'var(--color-text-secondary)' }}>
                <div className="flex justify-between"><dt>ID</dt><dd className="font-mono truncate ml-2 max-w-32">{isNew ? '(new)' : agent.id}</dd></div>
              <div className="flex justify-between"><dt>Status</dt><dd>{agent.status}</dd></div>
              <div className="flex justify-between"><dt>Created by</dt><dd>{agent.created_by || '-'}</dd></div>
              <div className="flex justify-between"><dt>Timeout</dt><dd>{agent.timeout_seconds || 600}s</dd></div>
              <div className="flex justify-between"><dt>Published</dt><dd>{agent.published_at ? new Date(agent.published_at).toLocaleString() : '-'}</dd></div>
              {agent.status === 'PUBLISHED' && (
                <>
                  <div className="flex justify-between gap-2"><dt>Published name</dt><dd className="truncate max-w-40" title={agent.published_name || agent.name}>{agent.published_name || agent.name}</dd></div>
                  <div className="flex justify-between gap-2"><dt>Published desc</dt><dd className="truncate max-w-40" title={agent.published_description || ''}>{agent.published_description || '-'}</dd></div>
                  <div className="flex justify-between gap-2"><dt>Published display name</dt><dd className="truncate max-w-40" title={agent.published_display_name || ''}>{agent.published_display_name || '-'}</dd></div>
                  <div className="flex justify-between gap-2"><dt>Quality gate</dt><dd className="truncate max-w-40" title={agent.quality?.exemption_reason || ''}>{agent.quality?.gate_result || '-'}{agent.quality?.exempted ? ' (exempt)' : ''}{agent.quality?.warn_count ? ` (${agent.quality.warn_count} warn)` : ''}</dd></div>
                  <div className="flex justify-between gap-2"><dt>Quality run</dt><dd className="font-mono truncate max-w-32" title={agent.quality?.run_id || ''}>{agent.quality?.run_id || '-'}</dd></div>
                </>
              )}
              <div className="flex justify-between"><dt>Updated</dt><dd>{agent.updated_at ? new Date(agent.updated_at).toLocaleString() : '-'}</dd></div>
              <div className="flex justify-between"><dt>Updated by</dt><dd>{agent.updated_by || '-'}</dd></div>
              <div className="flex justify-between"><dt>System Default</dt><dd>{agent.system_default ? 'Yes' : 'No'}</dd></div>
            </dl>
          </div>

          {/* Test Panel - always available */}
          <div className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3 flex items-center gap-2">
              <Play size={16} style={{ color: 'var(--color-success)' }} /> Test
            </h3>
            <div className="space-y-3">
              <textarea value={testInput} onChange={e => setTestInput(e.target.value)}
                rows={3}
                className="w-full px-3 py-1.5 rounded-lg border text-sm outline-none resize-y"
                style={inputStyle}
                placeholder="Enter test input..." />

              {/* Image attachments for LLM_CALL */}
              {agent.type === 'LLM_CALL' && (
                <div>
                  {imageAttachments.length > 0 && (
                    <div className="flex flex-wrap gap-2 mb-2">
                      {imageAttachments.map((img, i) => (
                        <div key={i} className="relative group">
                          <img src={img.preview} alt="attachment"
                            className="w-16 h-16 object-cover rounded-lg border"
                            style={{ borderColor: 'var(--color-border)' }} />
                          <button onClick={() => setImageAttachments(prev => prev.filter((_, j) => j !== i))}
                            className="absolute -top-1.5 -right-1.5 w-5 h-5 rounded-full flex items-center justify-center cursor-pointer opacity-0 group-hover:opacity-100 transition-opacity"
                            style={{ background: 'var(--color-error)', color: 'white' }}>
                            <X size={10} />
                          </button>
                        </div>
                      ))}
                    </div>
                  )}
                  <div className="flex gap-1.5">
                    <input ref={imageFileRef} type="file" accept="image/*" className="hidden" onChange={handleImageUpload} />
                    <button onClick={() => imageFileRef.current?.click()}
                      className="flex items-center gap-1 px-2 py-1 rounded-md text-xs cursor-pointer border"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                      <Upload size={12} /> Upload
                    </button>
                    <button onClick={() => { setShowImageUrlInput(!showImageUrlInput); setShowBase64Input(false); }}
                      className="flex items-center gap-1 px-2 py-1 rounded-md text-xs cursor-pointer border"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                      <Link size={12} /> URL
                    </button>
                    <button onClick={() => { setShowBase64Input(!showBase64Input); setShowImageUrlInput(false); }}
                      className="flex items-center gap-1 px-2 py-1 rounded-md text-xs cursor-pointer border"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                      <Code size={12} /> Base64
                    </button>
                    {imageAttachments.length > 0 && (
                      <button onClick={() => setImageAttachments([])}
                        className="flex items-center gap-1 px-2 py-1 rounded-md text-xs cursor-pointer"
                        style={{ color: 'var(--color-error)' }}>
                        <Trash size={12} /> Clear
                      </button>
                    )}
                  </div>
                  {showImageUrlInput && (
                    <div className="flex gap-1.5 mt-1.5">
                      <input value={imageUrlValue} onChange={e => setImageUrlValue(e.target.value)}
                        onKeyDown={e => e.key === 'Enter' && handleAddImageUrl()}
                        className="flex-1 px-2 py-1 rounded-md border text-xs outline-none"
                        style={inputStyle}
                        placeholder="https://example.com/image.png" />
                      <button onClick={handleAddImageUrl} disabled={!imageUrlValue.trim()}
                        className="px-2 py-1 rounded-md text-xs font-medium text-white cursor-pointer disabled:opacity-50"
                        style={{ background: 'var(--color-primary)' }}>
                        Add
                      </button>
                    </div>
                  )}
                  {showBase64Input && (
                    <div className="mt-1.5 space-y-1.5">
                      <div className="flex gap-1.5">
                        <select value={base64MediaType} onChange={e => setBase64MediaType(e.target.value)}
                          className="px-2 py-1 rounded-md border text-xs outline-none"
                          style={inputStyle}>
                          <option value="image/png">PNG</option>
                          <option value="image/jpeg">JPEG</option>
                          <option value="image/webp">WebP</option>
                          <option value="image/gif">GIF</option>
                        </select>
                        <button onClick={handleAddBase64} disabled={!base64Value.trim()}
                          className="px-2 py-1 rounded-md text-xs font-medium text-white cursor-pointer disabled:opacity-50"
                          style={{ background: 'var(--color-primary)' }}>
                          Add
                        </button>
                      </div>
                      <textarea value={base64Value} onChange={e => setBase64Value(e.target.value)}
                        rows={3}
                        className="w-full px-2 py-1 rounded-md border text-xs font-mono outline-none resize-y"
                        style={inputStyle}
                        placeholder="Paste base64 string or data URI (data:image/png;base64,...)" />
                    </div>
                  )}
                </div>
              )}

              <div className="flex gap-2">
                {!testing ? (
                  <>
                    <button onClick={handleTest} disabled={!testInput.trim()}
                      className="flex-1 flex items-center justify-center gap-2 px-3 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
                      style={{ background: 'var(--color-success)' }}>
                      <Play size={14} /> Test Chat
                    </button>
                    {agent.status === 'PUBLISHED' && (
                      <button onClick={handleTriggerRun} disabled={!testInput.trim()}
                        className="flex items-center justify-center gap-2 px-3 py-2 rounded-lg text-sm font-medium cursor-pointer disabled:opacity-50 border"
                        style={{ borderColor: 'var(--color-border)' }}>
                        Trigger Run
                      </button>
                    )}
                  </>
                ) : (
                  <button onClick={handleStopTest}
                    className="flex-1 flex items-center justify-center gap-2 px-3 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
                    style={{ background: 'var(--color-error)' }}>
                    <Square size={14} /> Stop
                  </button>
                )}
              </div>
              <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                Test Chat runs in a chat session (skips Outcome Guard). Trigger Run executes via the published harness with Outcome Guard / Grader and records probe scores and traces.
              </p>

              {/* Test output */}
              {(testOutput || testing) && (
                <div className="rounded-lg p-3 text-sm overflow-auto"
                  style={{ background: 'var(--color-bg-tertiary)', maxHeight: '400px' }}>
                  <pre className="whitespace-pre-wrap text-sm">
                    {testOutput || ''}
                    {testing && !testOutput && <Loader2 size={14} className="animate-spin inline" />}
                  </pre>
                  {testing && testOutput && (
                    <span className="inline-block w-1.5 h-4 ml-0.5 animate-pulse" style={{ background: 'var(--color-primary)' }} />
                  )}
                </div>
              )}

              {lastTriggeredRun && !testing && (
                <OutcomeEvaluationCard
                  evaluation={lastTriggeredRun.outcome_evaluation}
                  latencies={lastTriggeredRun.stage_latencies_ms}
                  costUsd={lastTriggeredRun.cost_usd}
                  budgetExhausted={lastTriggeredRun.budget_exhausted}
                  compact
                />
              )}
            </div>
          </div>

          {/* API Usage - collapsible */}
          {agent.status === 'PUBLISHED' && (
            <CollapsibleApiUsage agentId={agent.id} agentType={agent.type} />
          )}

          {/* Recent Runs - inline expandable */}
          <div className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <div className="flex items-center justify-between mb-3">
              <h3 className="font-medium text-sm">Recent Runs</h3>
              <button onClick={loadRuns}
                className="text-xs px-2 py-1 rounded cursor-pointer"
                style={{ color: 'var(--color-primary)', background: 'var(--color-bg-tertiary)' }}>
                {runsLoading ? 'Loading...' : 'Refresh'}
              </button>
            </div>
            {runs.length === 0 ? (
              <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>No runs yet.</p>
            ) : (
              <div className="space-y-2 max-h-[500px] overflow-y-auto">
                {runs.map(r => (
                  <div key={r.id} className="rounded-lg border text-xs"
                    style={{ borderColor: 'var(--color-border)' }}>
                    <div className="w-full p-2 flex items-center justify-between gap-2">
                      <button className="min-w-0 flex-1 text-left cursor-pointer flex items-center gap-2"
                        onClick={() => toggleRunDetail(r.id)}>
                        {expandedRunId === r.id ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
                        <StatusBadge status={r.status} />
                        <OutcomeGuardBadge evaluation={r.outcome_evaluation} gradeMs={r.stage_latencies_ms?.outcome_grade_ms} />
                        <span className="truncate max-w-32" style={{ color: 'var(--color-text-secondary)' }}>
                          {r.input || '-'}
                        </span>
                      </button>
                      <div className="shrink-0 flex items-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
                        {r.trace_id && <TraceLink traceId={r.trace_id} />}
                        <span>{r.started_at ? new Date(r.started_at).toLocaleTimeString() : '-'}</span>
                      </div>
                    </div>
                    {expandedRunId === r.id && (
                      <RunInlineDetail run={r} detail={expandedRunDetail} onViewFull={() => openRunModal(r.id)} />
                    )}
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
        )}
      </div>

      {/* Run Detail Modal */}
      {modalRunDetail && (
        <RunDetailModal detail={modalRunDetail} onClose={() => setModalRunDetail(null)} />
      )}
    </div>
  );
}

function RunDetailModal({ detail, onClose }: { detail: AgentRunDetail; onClose: () => void }) {
  const [copied, setCopied] = useState('');
  const handleCopy = (text: string, key: string) => {
    navigator.clipboard.writeText(text);
    setCopied(key);
    setTimeout(() => setCopied(''), 2000);
  };

  const duration = detail.started_at && detail.completed_at
    ? (new Date(detail.completed_at).getTime() - new Date(detail.started_at).getTime()) / 1000
    : null;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center" style={{ background: 'rgba(0,0,0,0.5)' }}
      onClick={e => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="rounded-xl border shadow-2xl w-[90vw] max-w-4xl max-h-[85vh] overflow-hidden flex flex-col"
        style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
        {/* Header */}
        <div className="flex items-center justify-between px-6 py-4 border-b" style={{ borderColor: 'var(--color-border)' }}>
          <div className="flex items-center gap-3">
            <h2 className="text-lg font-semibold">Run Detail</h2>
            <StatusBadge status={detail.status} />
            <OutcomeGuardBadge evaluation={detail.outcome_evaluation} gradeMs={detail.stage_latencies_ms?.outcome_grade_ms} />
            <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              {detail.started_at ? new Date(detail.started_at).toLocaleString() : ''}
            </span>
          </div>
          <div className="flex items-center gap-4">
            <div className="flex gap-4 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              {duration !== null && <span>{duration < 1 ? `${(duration * 1000).toFixed(0)}ms` : `${duration.toFixed(1)}s`}</span>}
              <span>{(detail.token_usage?.input || 0) + (detail.token_usage?.output || 0)} tokens</span>
              {detail.trace_id && <TraceLink traceId={detail.trace_id} />}
            </div>
            <button onClick={onClose} className="cursor-pointer p-1 rounded hover:bg-[var(--color-bg-tertiary)]">
              <X size={18} />
            </button>
          </div>
        </div>

        {/* Body */}
        <div className="flex-1 overflow-auto p-6 space-y-4">
          <OutcomeEvaluationCard
            evaluation={detail.outcome_evaluation}
            latencies={detail.stage_latencies_ms}
            costUsd={detail.cost_usd}
            budgetExhausted={detail.budget_exhausted}
          />
          {/* I/O */}
          <div className="grid grid-cols-2 gap-4">
            {detail.input && (
              <div>
                <div className="flex items-center justify-between mb-1">
                  <span className="text-sm font-medium">Input</span>
                  <button onClick={() => handleCopy(detail.input, 'in')}
                    className="flex items-center gap-1 text-xs px-1.5 py-0.5 rounded cursor-pointer"
                    style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
                    {copied === 'in' ? <><Check size={10} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={10} /> Copy</>}
                  </button>
                </div>
                <pre className="text-sm whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-40"
                  style={{ background: 'var(--color-bg-tertiary)' }}>{detail.input}</pre>
              </div>
            )}
            {detail.output && (
              <div>
                <div className="flex items-center justify-between mb-1">
                  <span className="text-sm font-medium">Output</span>
                  <button onClick={() => handleCopy(detail.output, 'out')}
                    className="flex items-center gap-1 text-xs px-1.5 py-0.5 rounded cursor-pointer"
                    style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
                    {copied === 'out' ? <><Check size={10} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={10} /> Copy</>}
                  </button>
                </div>
                <pre className="text-sm whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-40"
                  style={{ background: 'var(--color-bg-tertiary)' }}>{detail.output}</pre>
              </div>
            )}
          </div>
          {detail.error && (
            <pre className="text-sm whitespace-pre-wrap p-3 rounded-lg" style={{ background: 'rgba(239,68,68,0.1)', color: 'var(--color-error)' }}>
              {detail.error}
            </pre>
          )}
          {detail.error_stack && (
            <div>
              <div className="text-sm font-medium mb-1">Stack trace</div>
              <pre className="text-xs whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-80"
                style={{ background: 'var(--color-bg-tertiary)' }}>{detail.error_stack}</pre>
            </div>
          )}

          {/* Transcript */}
          {detail.transcript && detail.transcript.length > 0 && (
            <div>
              <h3 className="text-sm font-medium mb-2">Transcript ({detail.transcript.length})</h3>
              <div className="space-y-2">
                {detail.transcript.map((entry, i) => (
                  <div key={i} className="p-3 rounded-lg border text-sm"
                    style={{ borderColor: 'var(--color-border)' }}>
                    <div className="flex items-center gap-2 mb-1">
                      <span className="text-xs font-medium px-1.5 py-0.5 rounded"
                        style={{
                          background: entry.role === 'user' ? 'rgba(59,130,246,0.1)' : entry.role === 'assistant' ? 'rgba(34,197,94,0.1)' : entry.role === 'tool' ? 'rgba(245,158,11,0.1)' : entry.role === 'grader' ? 'rgba(99,102,241,0.12)' : 'rgba(139,92,246,0.1)',
                          color: entry.role === 'user' ? '#3b82f6' : entry.role === 'assistant' ? '#22c55e' : entry.role === 'tool' ? '#f59e0b' : entry.role === 'grader' ? '#6366f1' : '#8b5cf6',
                        }}>
                        {entry.role}
                      </span>
                      {entry.name && <span className="text-xs font-mono" style={{ color: 'var(--color-text-secondary)' }}>{entry.name}</span>}
                      {entry.ts && <span className="text-xs ml-auto" style={{ color: 'var(--color-text-secondary)' }}>{new Date(entry.ts).toLocaleTimeString()}</span>}
                    </div>
                    {entry.content && (
                      <pre className="text-xs whitespace-pre-wrap mt-1" style={{ color: 'var(--color-text)' }}>{entry.content}</pre>
                    )}
                    {entry.args && (
                      <pre className="text-xs whitespace-pre-wrap mt-1 p-2 rounded overflow-auto max-h-24"
                        style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                        {tryFormatJson(entry.args)}
                      </pre>
                    )}
                    {entry.result && (
                      <pre className="text-xs whitespace-pre-wrap mt-1 p-2 rounded overflow-auto max-h-24"
                        style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                        {tryFormatJson(entry.result)}
                      </pre>
                    )}
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

function tryFormatJson(str: string): string {
  try { return JSON.stringify(JSON.parse(str), null, 2); } catch { return str; }
}

function ToolSection({ title, color, items, selectedIds, onToggle, groupOf, onGroupToggle }: {
  title: string;
  color: string;
  items: ToolRegistryView[];
  selectedIds: string[];
  onToggle: (id: string, selected: boolean) => void;
  groupOf?: (item: ToolRegistryView) => string;
  onGroupToggle?: (ids: string[], allSelected: boolean) => void;
}) {
  const [open, setOpen] = useState(false);
  const selectedCount = items.filter(t => selectedIds.includes(t.id)).length;
  const groups: { label: string; items: ToolRegistryView[] }[] = [];
  if (groupOf) {
    const groupIndex = new Map<string, number>();
    for (const item of items) {
      const label = groupOf(item) || 'Other';
      const index = groupIndex.get(label);
      if (index === undefined) {
        groupIndex.set(label, groups.length);
        groups.push({ label, items: [item] });
      } else {
        groups[index].items.push(item);
      }
    }
  }

  const renderItem = (t: ToolRegistryView) => {
    const selected = selectedIds.includes(t.id);
    return (
      <label key={t.id}
        className="flex items-center gap-2.5 px-3 py-1.5 text-xs cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
        style={{ borderBottom: '1px solid var(--color-border)' }}>
        <input type="checkbox" checked={selected} onChange={() => onToggle(t.id, selected)}
          className="accent-current" style={{ accentColor: color }} />
        <span className="font-medium flex-1">{t.name}</span>
        {t.description && (
          <span className="text-[10px] truncate max-w-[200px]" style={{ color: 'var(--color-text-secondary)' }}>{t.description}</span>
        )}
      </label>
    );
  };

  const renderGroup = (group: { label: string; items: ToolRegistryView[] }) => {
    const selected = group.items.filter(t => selectedIds.includes(t.id)).length;
    const allSelected = selected === group.items.length;
    const partial = selected > 0 && !allSelected;
    return (
      <div key={group.label}>
        <label className="flex items-center gap-2 px-3 pt-2 pb-1 cursor-pointer hover:bg-[var(--color-bg-tertiary)]">
          <input type="checkbox"
            checked={allSelected}
            ref={el => { if (el) el.indeterminate = partial; }}
            onChange={() => onGroupToggle?.(group.items.map(t => t.id), allSelected)}
            className="accent-current" style={{ accentColor: color }} />
          <span className="text-[10px] font-semibold uppercase tracking-wide"
            style={{ color: 'var(--color-text-secondary)' }}>
            {group.label}
          </span>
        </label>
        {group.items.map(renderItem)}
      </div>
    );
  };

  return (
    <div className="mt-2 rounded-lg border" style={{ borderColor: 'var(--color-border)' }}>
      <button
        className="w-full flex items-center justify-between px-3 py-2 text-xs font-medium cursor-pointer hover:bg-[var(--color-bg-tertiary)] rounded-lg"
        onClick={() => setOpen(!open)}>
        <div className="flex items-center gap-2">
          <span className="w-2 h-2 rounded-full" style={{ background: color }} />
          <span>{title}</span>
          {selectedCount > 0 && (
            <span className="text-[10px] px-1 rounded-full" style={{ background: `${color}20`, color }}>
              {selectedCount}
            </span>
          )}
        </div>
        <div className="flex items-center gap-2">
          <span className="text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>{items.length} available</span>
          {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
        </div>
      </button>
      {open && (
        <div className="border-t max-h-[300px] overflow-auto" style={{ borderColor: 'var(--color-border)' }}>
          {items.length === 0 ? (
            <div className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>No {title.toLowerCase()} tools available</div>
          ) : groups.length > 0 ? (
            groups.map(renderGroup)
          ) : (
            items.map(renderItem)
          )}
        </div>
      )}
    </div>
  );
}

function RunInlineDetail({ run, detail, onViewFull }: {
  run: AgentRun;
  detail: AgentRunDetail | null;
  onViewFull: () => void;
}) {
  const [copied, setCopied] = useState('');
  const handleCopy = (text: string, key: string) => {
    navigator.clipboard.writeText(text);
    setCopied(key);
    setTimeout(() => setCopied(''), 2000);
  };

  return (
    <div className="border-t p-3 space-y-2" style={{ borderColor: 'var(--color-border)' }}>
      {run.input && (
        <div>
          <div className="flex items-center justify-between mb-1">
            <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Input</span>
            <button onClick={() => handleCopy(run.input, 'in')}
              className="flex items-center gap-1 text-xs px-1.5 py-0.5 rounded cursor-pointer"
              style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
              {copied === 'in' ? <><Check size={10} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={10} /> Copy</>}
            </button>
          </div>
          <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg overflow-auto max-h-24"
            style={{ background: 'var(--color-bg-tertiary)' }}>{run.input}</pre>
        </div>
      )}
      {run.output && (
        <div>
          <div className="flex items-center justify-between mb-1">
            <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Output</span>
            <button onClick={() => handleCopy(run.output, 'out')}
              className="flex items-center gap-1 text-xs px-1.5 py-0.5 rounded cursor-pointer"
              style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
              {copied === 'out' ? <><Check size={10} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={10} /> Copy</>}
            </button>
          </div>
          <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg overflow-auto max-h-48"
            style={{ background: 'var(--color-bg-tertiary)' }}>{run.output}</pre>
        </div>
      )}
      {run.error && (
        <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg" style={{ color: 'var(--color-error)' }}>
          {run.error}
        </pre>
      )}
      {detail && (
        <>
          <OutcomeEvaluationCard
            evaluation={detail.outcome_evaluation}
            latencies={detail.stage_latencies_ms}
            costUsd={detail.cost_usd}
            budgetExhausted={detail.budget_exhausted}
            compact
          />
          <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
          <span>Tokens: {(detail.token_usage?.input || 0) + (detail.token_usage?.output || 0)}</span>
          {detail.started_at && detail.completed_at && (
            <span className="ml-3">
              Duration: {((new Date(detail.completed_at).getTime() - new Date(detail.started_at).getTime()) / 1000).toFixed(1)}s
            </span>
          )}
          {detail.trace_id && (
            <span className="ml-3">
              <TraceLink traceId={detail.trace_id} />
            </span>
          )}
        </div>
        </>
      )}
      <button onClick={onViewFull}
        className="text-xs px-2 py-1 rounded cursor-pointer"
        style={{ color: 'var(--color-primary)', background: 'var(--color-bg-tertiary)' }}>
        View Full Detail →
      </button>
    </div>
  );
}

function TraceLink({ traceId }: { traceId: string }) {
  return (
    <a href={`/traces/${encodeURIComponent(traceId)}`} target="_blank" rel="noopener noreferrer"
      className="inline-flex items-center gap-1 font-mono hover:underline"
      style={{ color: 'var(--color-primary)' }}>
      <Link size={11} /> {traceId.slice(0, 8)}
    </a>
  );
}

const JSON_SCHEMA_PLACEHOLDER = `{
  "title": "Response",
  "type": "object",
  "properties": {
    "result": {
      "type": "string",
      "description": "The result text"
    },
    "score": {
      "type": "integer",
      "description": "Confidence score 0-100"
    }
  },
  "required": ["result", "score"]
}`;

const JAVA_CLASS_PLACEHOLDER = `public class SentimentResult {
    @CoreAiParameter(description = "sentiment label")
    public String sentiment;

    @CoreAiParameter(description = "confidence 0-100")
    public int confidence;

    public List<String> keywords;
}`;

function ResponseSchemaEditor({ value, onChange, inputStyle }: {
  value: unknown;
  onChange: (v: unknown) => void;
  inputStyle: React.CSSProperties;
}) {
  const [open, setOpen] = useState(false);
  const [mode, setMode] = useState<'json' | 'java'>('json');
  const [jsonText, setJsonText] = useState('');
  const [jsonError, setJsonError] = useState('');
  const [javaCode, setJavaCode] = useState('');
  const [converting, setConverting] = useState(false);
  const [convertError, setConvertError] = useState('');

  useEffect(() => {
    if (typeof value === 'string' && value) {
      try { setJsonText(JSON.stringify(JSON.parse(value), null, 2)); } catch { setJsonText(value); }
    } else {
      setJsonText('');
    }
  }, []);

  const handleJsonChange = (raw: string) => {
    setJsonText(raw);
    if (!raw.trim()) { setJsonError(''); onChange(null); return; }
    try {
      JSON.parse(raw);
      setJsonError('');
      onChange(raw);
    } catch (e) {
      setJsonError(e instanceof Error ? e.message : 'Invalid JSON');
    }
  };

  const handleConvert = async () => {
    if (!javaCode.trim()) return;
    setConverting(true);
    setConvertError('');
    try {
      const res = await api.agents.javaToSchema(javaCode);
      if (res.error) {
        setConvertError(res.error);
      } else if (res.schema) {
        const formatted = JSON.stringify(JSON.parse(res.schema), null, 2);
        setJsonText(formatted);
        onChange(res.schema);
        setMode('json');
      }
    } catch (e) {
      setConvertError(e instanceof Error ? e.message : 'Convert failed');
    } finally {
      setConverting(false);
    }
  };

  const hasValue = open ? false : (typeof value === 'string' && value.trim().length > 0);

  return (
    <div className="rounded-xl border"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <button
        className="w-full flex items-center justify-between p-4 text-sm font-medium cursor-pointer hover:bg-[var(--color-bg-tertiary)] rounded-xl"
        onClick={() => setOpen(!open)}>
        <div className="flex items-center gap-2">
          <Code size={14} style={{ color: 'var(--color-text-secondary)' }} />
          <span>Response Schema</span>
          <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span>
          {!open && hasValue && (
            <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              schema set
            </span>
          )}
        </div>
        {open ? <ChevronDown size={16} /> : <ChevronRight size={16} />}
      </button>
      {open && (
        <div className="px-4 pb-4 border-t" style={{ borderColor: 'var(--color-border)' }}>
          <div className="flex items-center gap-1 pt-3 mb-3">
            {(['json', 'java'] as const).map(m => (
              <button key={m} onClick={() => setMode(m)}
                className="text-xs px-2 py-1 rounded cursor-pointer"
                style={{
                  background: mode === m ? 'var(--color-primary)' : 'var(--color-bg-tertiary)',
                  color: mode === m ? 'white' : 'var(--color-text-secondary)',
                }}>
                {m === 'json' ? 'JSON Schema' : 'Java Class'}
              </button>
            ))}
          </div>

          {mode === 'json' ? (
            <>
              <textarea value={jsonText} onChange={e => handleJsonChange(e.target.value)}
                rows={10}
                className="w-full px-3 py-2 rounded-lg border text-sm font-mono outline-none resize-y"
                style={{ ...inputStyle, borderColor: jsonError ? 'var(--color-error)' : inputStyle.borderColor }}
                placeholder={JSON_SCHEMA_PLACEHOLDER} />
              {jsonError && <p className="text-xs mt-1" style={{ color: 'var(--color-error)' }}>{jsonError}</p>}
              {!jsonText.trim() && (
                <p className="text-xs mt-1.5" style={{ color: 'var(--color-text-secondary)' }}>
                  Optional. Use standard JSON Schema to define structured output format.
                </p>
              )}
            </>
          ) : (
            <>
              <textarea value={javaCode} onChange={e => setJavaCode(e.target.value)}
                rows={10}
                className="w-full px-3 py-2 rounded-lg border text-sm font-mono outline-none resize-y"
                style={inputStyle}
                placeholder={JAVA_CLASS_PLACEHOLDER} />
              <div className="flex items-center gap-2 mt-2">
                <button onClick={handleConvert} disabled={!javaCode.trim() || converting}
                  className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-50"
                  style={{ background: 'var(--color-primary)' }}>
                  {converting ? <><Loader2 size={12} className="animate-spin" /> Converting...</> : 'Convert to JSON Schema'}
                </button>
                <span className="text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>
                  Uses LLM to convert Java class to JSON Schema
                </span>
              </div>
              {convertError && <p className="text-xs mt-1" style={{ color: 'var(--color-error)' }}>{convertError}</p>}
            </>
          )}
        </div>
      )}
    </div>
  );
}

function CollapsibleApiUsage({ agentId, agentType }: { agentId: string; agentType?: string }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="rounded-xl border"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <button onClick={() => setOpen(o => !o)}
        className="w-full flex items-center justify-between p-4 cursor-pointer text-left">
        <div className="flex items-center gap-2">
          <Code size={14} style={{ color: 'var(--color-text-secondary)' }} />
          <h3 className="font-medium text-sm">API Usage</h3>
        </div>
        {open ? <ChevronDown size={16} /> : <ChevronRight size={16} />}
      </button>
      {open && (
        <div className="border-t" style={{ borderColor: 'var(--color-border)' }}>
          <ApiUsagePanel agentId={agentId} agentType={agentType} />
        </div>
      )}
    </div>
  );
}

function ApiUsagePanel({ agentId, agentType }: { agentId: string; agentType?: string }) {
  const [copied, setCopied] = useState('');
  const capabilities = useCapabilities();
  const kafka = capabilities.asyncKafka;
  const isLlmCall = agentType === 'LLM_CALL';
  const targetType = isLlmCall ? 'LLM_CALL' : 'AGENT';
  const [tab, setTab] = useState<'call' | 'trigger' | 'session' | 'kafka'>(isLlmCall ? 'call' : 'trigger');
  const apiKey = localStorage.getItem('apiKey') || '<YOUR_API_KEY>';
  const baseUrl = window.location.origin;

  const callCurl = `curl -X POST '${baseUrl}/api/agents/${agentId}/call' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${apiKey}' \\
  -d '{"input": "Hello, what can you do?"}'

# Response:
# {"status": "COMPLETED", "output": "...", "token_usage": {"input": 27, "output": 42}, "run_id": "..."}`;

  const triggerCurl = `# 1. Submit durable async invocation (idempotent by request_id)
curl -X POST '${baseUrl}/api/async/v1/runs' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${apiKey}' \\
  -d '{
    "request_id": "req-001",
    "target_type": "${targetType}",
    "target_id": "${agentId}",
    "input": "Hello, what can you do?",
    "notify_mode": "POLL_ONLY"
  }'

# 2. Poll authoritative status & result
curl '${baseUrl}/api/async/v1/runs/<RUN_ID>' \\
  -H 'Authorization: Bearer ${apiKey}'`;

  const sessionCurl = `# 1. Create session
SESSION_ID=$(curl -s -X POST '${baseUrl}/api/sessions' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${apiKey}' \\
  -d '{"agent_id": "${agentId}"}' | jq -r '.sessionId')

# 2. Connect SSE (in another terminal)
curl -N -X PUT "${baseUrl}/api/sessions/events?agent-session-id=$SESSION_ID" \\
  -H 'Authorization: Bearer ${apiKey}' \\
  -H 'Accept: text/event-stream'

# 3. Send message
curl -X POST "${baseUrl}/api/sessions/$SESSION_ID/messages" \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${apiKey}' \\
  -d '{"message": "Hello!"}'`;

  const resultTopic = kafka.resultTopic || '<RESULT_TOPIC>';
  const requestTopic = kafka.requestTopic || '<REQUEST_TOPIC>';
  const kafkaModeB = kafka.inboundEnabled
    ? `

# Mode B: Send request directly to Kafka topic (${requestTopic})
{
  "schema_version": 1,
  "command": "SUBMIT",
  "business_user_id": "<YOUR_BUSINESS_USER_ID>",
  "request_id": "order-10001-attempt-1",
  "correlation_id": "order-10001",
  "target_type": "${targetType}",
  "target_id": "${agentId}",
  "input": "Hello, what can you do?"
}`
    : '';

  const kafkaSnippet = `# Mode A: Submit via HTTP + receive result on Kafka topic (${resultTopic})
curl -X POST '${baseUrl}/api/async/v1/runs' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${apiKey}' \\
  -d '{
    "request_id": "order-10001-attempt-1",
    "correlation_id": "order-10001",
    "target_type": "${targetType}",
    "target_id": "${agentId}",
    "input": "Hello, what can you do?",
    "notify_mode": "KAFKA"
  }'${kafkaModeB}

# Consume results from topic: ${resultTopic}
# Filter records by Kafka Headers (no JSON parse needed):
#   x-coreai-business-id == "<YOUR_BUSINESS_USER_ID>"
#   x-coreai-target-id   == "${agentId}"
# Deduplicate at-least-once deliveries using payload.event_id`;

  const handleCopy = (text: string, key: string) => {
    navigator.clipboard.writeText(text);
    setCopied(key);
    setTimeout(() => setCopied(''), 2000);
  };

  const tabs: { key: 'call' | 'trigger' | 'session' | 'kafka'; label: string }[] = isLlmCall
    ? [
        { key: 'call', label: 'Call (Sync)' },
        { key: 'trigger', label: 'Async (HTTP)' },
        ...(kafka.enabled ? [{ key: 'kafka' as const, label: 'Kafka' }] : []),
      ]
    : [
        { key: 'trigger', label: 'Trigger (Async)' },
        { key: 'session', label: 'Session (Stream)' },
        ...(kafka.enabled ? [{ key: 'kafka' as const, label: 'Kafka' }] : []),
      ];

  const activeTab = tabs.some(t => t.key === tab) ? tab : tabs[0].key;
  const currentCode = activeTab === 'call'
    ? callCurl
    : activeTab === 'trigger'
      ? triggerCurl
      : activeTab === 'kafka'
        ? kafkaSnippet
        : sessionCurl;

  return (
    <div>
      <div className="flex items-center justify-between px-4 py-3">
        <div />
        <button onClick={() => handleCopy(currentCode, activeTab)}
          className="flex items-center gap-1 text-xs px-2 py-1 rounded cursor-pointer"
          style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
          {copied === activeTab ? <><Check size={12} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={12} /> Copy</>}
        </button>
      </div>
      <div className="flex border-b" style={{ borderColor: 'var(--color-border)' }}>
        {tabs.map(t => (
          <button key={t.key} onClick={() => setTab(t.key)}
            className="px-4 py-1.5 text-xs font-medium cursor-pointer"
            style={{
              color: activeTab === t.key ? 'var(--color-primary)' : 'var(--color-text-secondary)',
              borderBottom: activeTab === t.key ? '2px solid var(--color-primary)' : '2px solid transparent',
            }}>
            {t.label}
          </button>
        ))}
      </div>
      <pre className="px-4 py-3 text-xs font-mono overflow-auto whitespace-pre-wrap"
        style={{ maxHeight: '240px', color: 'var(--color-text-secondary)' }}>
        {currentCode}
      </pre>
    </div>
  );
}

function SandboxConfigSection({ config, onChange, onEnvChange, inputStyle }: {
  config?: SandboxConfig;
  onChange: (key: string, value: unknown) => void;
  onEnvChange: (envVars: Record<string, string> | undefined) => void;
  inputStyle: React.CSSProperties;
}) {
  const [open, setOpen] = useState(false);
  const [advancedOpen, setAdvancedOpen] = useState(false);
  const envRowIdRef = useRef(0);
  const [envRows, setEnvRows] = useState<{ id: number; key: string; value: string }[]>(() => {
    const entries = Object.entries(config?.env_vars || {});
    return entries.map(([k, v]) => ({ id: ++envRowIdRef.current, key: k, value: v ?? '' }));
  });

  const rowsToMap = (rows: typeof envRows) => {
    const map: Record<string, string> = {};
    for (const r of rows) {
      const k = r.key.trim();
      if (!k) continue;
      map[k] = r.value;
    }
    return Object.keys(map).length > 0 ? map : undefined;
  };

  const emitEnv = (rows: typeof envRows) => {
    onEnvChange(rowsToMap(rows));
  };

  const addEnvRow = () => {
    setEnvRows(prev => {
      const next = [...prev, { id: ++envRowIdRef.current, key: '', value: '' }];
      emitEnv(next);
      return next;
    });
  };

  const updateEnvRow = (id: number, patch: Partial<{ key: string; value: string }>) => {
    setEnvRows(prev => {
      const next = prev.map(r => r.id === id ? { ...r, ...patch } : r);
      emitEnv(next);
      return next;
    });
  };

  const removeEnvRow = (id: number) => {
    setEnvRows(prev => {
      const next = prev.filter(r => r.id !== id);
      emitEnv(next);
      return next;
    });
  };

  const hasEnv = envRows.some(r => r.key.trim() !== '');

  return (
    <div className="rounded-xl border"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <button
        className="w-full flex items-center justify-between p-4 text-sm font-medium cursor-pointer hover:bg-[var(--color-bg-tertiary)] rounded-xl"
        onClick={() => setOpen(!open)}>
        <div className="flex items-center gap-2">
          <Wrench size={14} style={{ color: 'var(--color-text-secondary)' }} />
          <span>Sandbox Configuration</span>
          <span className="text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>(optional)</span>
          {!open && (config?.image || hasEnv || config?.workspace_enabled !== undefined) && (
            <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              {config?.image ? 'image set' : ''}{config?.image && hasEnv ? ', ' : ''}{hasEnv ? `${envRows.filter(r => r.key.trim()).length} env vars` : ''}
              {(config?.image || hasEnv) && config?.workspace_enabled !== undefined ? ', ' : ''}
              {config?.workspace_enabled !== undefined ? (config.workspace_enabled ? 'persistent workspace' : 'workspace off') : ''}
            </span>
          )}
        </div>
        {open ? <ChevronDown size={16} /> : <ChevronRight size={16} />}
      </button>
      {open && (
        <div className="px-4 pb-4 space-y-3 border-t" style={{ borderColor: 'var(--color-border)' }}>
          {/* Image */}
          <div className="pt-3">
            <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Image</label>
            <input
              value={config?.image || ''}
              onChange={e => onChange('image', e.target.value || undefined)}
              className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
              style={inputStyle}
              placeholder="chancetop/core-ai-sandbox-runtime:latest"
            />
          </div>

          {/* Environment Variables */}
          <div>
            <div className="flex items-center justify-between mb-1">
              <label className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Environment Variables</label>
              <button
                onClick={addEnvRow}
                className="inline-flex items-center gap-1 px-2 py-1 rounded text-xs cursor-pointer"
                style={{ color: 'var(--color-primary)', background: 'var(--color-bg-tertiary)' }}>
                <Plus size={12} /> Add
              </button>
            </div>
            <div className="space-y-1.5">
              {envRows.map(row => (
                <div key={row.id} className="flex gap-2 items-center">
                  <input
                    value={row.key}
                    onChange={e => updateEnvRow(row.id, { key: e.target.value })}
                    className="flex-1 px-3 py-1.5 rounded-lg border text-sm outline-none"
                    style={{ ...inputStyle, flexBasis: '40%' }}
                    placeholder="KEY"
                  />
                  <input
                    value={row.value}
                    onChange={e => updateEnvRow(row.id, { value: e.target.value })}
                    className="flex-1 px-3 py-1.5 rounded-lg border text-sm outline-none"
                    style={{ ...inputStyle, flexBasis: '60%' }}
                    placeholder="VALUE"
                  />
                  <button
                    onClick={() => removeEnvRow(row.id)}
                    className="p-1.5 rounded-lg cursor-pointer flex-shrink-0"
                    style={{ color: 'var(--color-error)' }}
                    title="Remove">
                    <X size={14} />
                  </button>
                </div>
              ))}
              {envRows.length === 0 && (
                <p className="text-xs" style={{ color: 'var(--color-text-tertiary)' }}>No custom environment variables</p>
              )}
            </div>
          </div>

          {/* Persistent workspace */}
          {(() => {
            const mode = config?.workspace_enabled === undefined || config?.workspace_enabled === null
              ? 'inherit'
              : config.workspace_enabled ? 'on' : 'off';
            const setMode = (next: string) => {
              if (next === 'inherit') {
                onChange('workspace_enabled', undefined);
                onChange('workspace_size_gb', undefined);
                onChange('workspace_profile', undefined);
                onChange('workspace_idle_sleep_minutes', undefined);
                onChange('workspace_bootstrap_script', undefined);
                onChange('workspace_start_script', undefined);
                return;
              }
              onChange('workspace_enabled', next === 'on');
            };
            return (
              <div>
                <label htmlFor="agent-workspace-mode" className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Persistent workspace
                </label>
                <select
                  id="agent-workspace-mode"
                  value={mode}
                  onChange={e => setMode(e.target.value)}
                  className="w-full px-3 py-2 rounded-lg border text-sm outline-none"
                  style={inputStyle}>
                  <option value="inherit">Deployment default</option>
                  <option value="on">On — files and HOME persist across conversations</option>
                  <option value="off">Off — ephemeral sandbox only</option>
                </select>
                <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
                  Size and profile apply only when the agent's default workspace is first created; later changes do not resize it.
                </p>
                {mode === 'on' && (
                  <div className="mt-2 space-y-3">
                    <div className="grid grid-cols-3 gap-3">
                      <div>
                        <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Volume size (GB)</label>
                        <input
                          type="number" min={1} max={100}
                          value={config?.workspace_size_gb ?? ''}
                          onChange={e => onChange('workspace_size_gb', e.target.value ? Number(e.target.value) : undefined)}
                          placeholder="32"
                          className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                          style={inputStyle}
                        />
                      </div>
                      <div>
                        <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Runtime profile</label>
                        <select
                          value={config?.workspace_profile ?? ''}
                          onChange={e => onChange('workspace_profile', e.target.value || undefined)}
                          className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                          style={inputStyle}>
                          <option value="">Default</option>
                          <option value="workspace-small">Small (2 GiB / 1 CPU)</option>
                          <option value="workspace-default">Default (4 GiB / 2 CPU)</option>
                          <option value="workspace-build">Build (8 GiB / 4 CPU)</option>
                        </select>
                      </div>
                      <div>
                        <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Idle sleep (min)</label>
                        <input
                          type="number" min={1} max={1440}
                          value={config?.workspace_idle_sleep_minutes ?? ''}
                          onChange={e => onChange('workspace_idle_sleep_minutes', e.target.value ? Number(e.target.value) : undefined)}
                          placeholder="15"
                          className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                          style={inputStyle}
                        />
                      </div>
                    </div>
                    <div>
                      <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Bootstrap script</label>
                      <textarea
                        rows={4}
                        value={config?.workspace_bootstrap_script ?? ''}
                        onChange={e => onChange('workspace_bootstrap_script', e.target.value || undefined)}
                        placeholder="#!/usr/bin/env bash"
                        className="w-full px-2 py-1.5 rounded-lg border text-xs font-mono outline-none resize-y"
                        style={inputStyle}
                      />
                    </div>
                    <div>
                      <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Start script</label>
                      <textarea
                        rows={3}
                        value={config?.workspace_start_script ?? ''}
                        onChange={e => onChange('workspace_start_script', e.target.value || undefined)}
                        placeholder="#!/usr/bin/env bash"
                        className="w-full px-2 py-1.5 rounded-lg border text-xs font-mono outline-none resize-y"
                        style={inputStyle}
                      />
                      <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
                        Bootstrap runs once per volume; start runs on every wake.
                      </p>
                    </div>
                  </div>
                )}
              </div>
            );
          })()}

          {/* Advanced */}
          <div>
            <button
              className="flex items-center gap-1 text-xs cursor-pointer"
              style={{ color: 'var(--color-text-secondary)' }}
              onClick={() => setAdvancedOpen(!advancedOpen)}>
              {advancedOpen ? <ChevronDown size={12} /> : <ChevronRight size={12} />}
              Advanced
            </button>
            {advancedOpen && (
              <div className="mt-2 space-y-3">
                <div className="grid grid-cols-3 gap-3">
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Memory (MB)</label>
                    <input
                      type="number" min={64} max={2048}
                      value={config?.memory_limit_mb ?? ''}
                      onChange={e => onChange('memory_limit_mb', e.target.value ? Number(e.target.value) : undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                    />
                  </div>
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>CPU (m)</label>
                    <input
                      type="number" min={100} max={2000} step={100}
                      value={config?.cpu_limit_millicores ?? ''}
                      onChange={e => onChange('cpu_limit_millicores', e.target.value ? Number(e.target.value) : undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                    />
                  </div>
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Timeout (s)</label>
                    <input
                      type="number" min={300} max={7200}
                      value={config?.timeout_seconds ?? ''}
                      onChange={e => onChange('timeout_seconds', e.target.value ? Number(e.target.value) : undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                    />
                    <p className="text-[10px] mt-0.5" style={{ color: 'var(--color-text-tertiary)' }}>
                      Runs only (schedule/API/webhook/workflow); chat is not timed out
                    </p>
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <label className="flex items-center gap-2 text-xs cursor-pointer" style={{ color: 'var(--color-text-secondary)' }}>
                    <input
                      type="checkbox"
                      checked={config?.network_enabled || false}
                      onChange={e => onChange('network_enabled', e.target.checked || undefined)}
                      className="accent-current"
                      style={{ accentColor: 'var(--color-primary)' }}
                    />
                    Network enabled
                  </label>
                </div>
                <div className="grid grid-cols-2 gap-3">
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Git Repo URL</label>
                    <input
                      value={config?.git_repo_url || ''}
                      onChange={e => onChange('git_repo_url', e.target.value || undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                    />
                  </div>
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Git Branch</label>
                    <input
                      value={config?.git_branch || ''}
                      onChange={e => onChange('git_branch', e.target.value || undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                      placeholder="main"
                    />
                  </div>
                </div>
                <div className="grid grid-cols-2 gap-3">
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Tmp Size Limit</label>
                    <input
                      value={config?.tmp_size_limit || ''}
                      onChange={e => onChange('tmp_size_limit', e.target.value || undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                      placeholder="512Mi"
                    />
                  </div>
                  <div>
                    <label className="block text-xs mb-1" style={{ color: 'var(--color-text-secondary)' }}>Max Async Tasks</label>
                    <input
                      type="number" min={1} max={20}
                      value={config?.max_async_tasks ?? ''}
                      onChange={e => onChange('max_async_tasks', e.target.value ? Number(e.target.value) : undefined)}
                      className="w-full px-2 py-1.5 rounded-lg border text-sm outline-none"
                      style={inputStyle}
                    />
                  </div>
                </div>
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
