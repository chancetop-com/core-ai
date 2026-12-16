import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { ArrowUpDown, Ban, Boxes, CheckCircle2, ChevronDown, ChevronUp, CircleAlert, KeyRound, Pencil, PlugZap, Plus, Power, RefreshCw, Route, Save, Search, Star, Trash2, X } from 'lucide-react';
import { api, type GatewayDiscoveredModel, type GatewayModel, type GatewayModelRequest, type GatewayOverflowStats, type GatewayProvider, type GatewayProviderRequest, type GatewayRoutingPolicy } from '../../api/client';
import TabbedPage from '../../components/TabbedPage';
import { useListState } from '../../hooks/useListState';
import { GatewayOverflowBanner, GatewayTrafficRouting } from './GatewayTrafficRouting';
import './gateway.css';

const PROVIDER_TYPES = [
  { value: 'openai', label: 'OpenAI', baseUrl: 'https://api.openai.com/v1', prefix: 'openai/' },
  { value: 'azure', label: 'Azure OpenAI', baseUrl: '', prefix: 'azure/' },
  { value: 'litellm', label: 'LiteLLM', baseUrl: '', prefix: 'litellm/' },
  { value: 'deepseek', label: 'DeepSeek', baseUrl: 'https://api.deepseek.com/v1', prefix: 'deepseek/' },
  { value: 'qwen', label: 'Qwen', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', prefix: 'qwen/' },
  { value: 'openrouter', label: 'OpenRouter', baseUrl: 'https://openrouter.ai/api/v1', prefix: 'openrouter/' },
  { value: 'openai-compatible', label: 'OpenAI Compatible', baseUrl: '', prefix: '' },
  { value: 'gemini', label: 'Google Gemini', baseUrl: 'https://generativelanguage.googleapis.com/v1beta', prefix: 'google/' },
  { value: 'google-speech', label: 'Google Cloud Speech', baseUrl: 'https://speech.googleapis.com', prefix: 'google/' },
  { value: 'kie', label: 'KIE', baseUrl: 'https://api.kie.ai', prefix: 'kie/' },
  { value: 'anthropic', label: 'Anthropic', baseUrl: 'https://api.anthropic.com/v1', prefix: 'anthropic/' },
];

const MEDIA_PROTOCOLS = [
  { value: '', label: 'Automatic' },
  { value: 'OPENAI_IMAGES', label: 'OpenAI Images' },
  { value: 'OPENAI_COMPATIBLE', label: 'OpenAI Compatible' },
  { value: 'OPENAI_AUDIO', label: 'OpenAI Audio (transcriptions / speech)' },
  { value: 'GOOGLE_SPEECH', label: 'Google Cloud Speech (STT)' },
  { value: 'GEMINI_GENERATE_CONTENT', label: 'Gemini generateContent' },
  { value: 'VERTEX_GEMINI_GENERATE_CONTENT', label: 'Vertex Gemini generateContent' },
  { value: 'VERTEX_GEMINI_INTERACTIONS', label: 'Vertex Gemini Interactions (video)' },
  { value: 'KIE', label: 'KIE (video)' },
  { value: 'VOLCENGINE_ARK', label: 'Volcano Engine Ark (video)' },
];

const GOOGLE_AUTH_TYPES = [
  { value: 'API_KEY', label: 'API Key' },
  { value: 'GOOGLE_APPLICATION_DEFAULT_CREDENTIALS', label: 'Application Default Credentials' },
  { value: 'GOOGLE_SERVICE_ACCOUNT_JSON', label: 'Service Account JSON' },
];

const DECISION_PROTOCOLS = [
  { value: '', label: 'Automatic (by provider type)' },
  { value: 'AZURE_FOUNDRY_DECISION', label: 'Azure AI Foundry (api-key)' },
  { value: 'SYSTEMONE', label: 'System One / TypeSafe (Bearer)' },
  { value: 'OPENROUTER_DECISIONS', label: 'OpenRouter Decisions (Bearer)' },
  { value: 'GEMINI_DECISIONS', label: 'Gemini Decisions (x-goog-api-key)' },
];

const ENDPOINT_TYPES = [
  { value: 'chat.completions', label: 'Chat' },
  { value: 'responses', label: 'Responses' },
  { value: 'messages', label: 'Messages (Anthropic)' },
  { value: 'image.generations', label: 'Image Generation' },
  { value: 'image.edits', label: 'Image Edit' },
  { value: 'video.generations', label: 'Video' },
  { value: 'audio.transcriptions', label: 'Speech to Text' },
  { value: 'audio.speech', label: 'Text to Speech' },
  { value: 'decision', label: 'Decision (System One)' },
];

const BILLING_MODES = [
  { value: '', label: 'Not specified' },
  { value: 'PAY_PER_TOKEN', label: 'Pay per token (PAY_PER_TOKEN)' },
  { value: 'SUBSCRIPTION', label: 'Subscription (SUBSCRIPTION)' },
  { value: 'CREDIT', label: 'Credit (CREDIT)' },
];

const MODEL_MANAGEMENT_MODES = [
  { value: 'EXPLICIT_ROWS', label: 'Explicit model rows (EXPLICIT_ROWS)' },
  { value: 'BINDINGS', label: 'Bindings map (BINDINGS)' },
];

const POOL_NAME_REGEX = /^[a-z0-9][a-z0-9-]{0,31}$/;

const GATEWAY_TABS = [
  { key: 'providers', label: 'Providers', icon: PlugZap },
  { key: 'models', label: 'Models', icon: Boxes },
  { key: 'routing', label: 'Traffic Routing', icon: Route },
] as const;

type Tab = typeof GATEWAY_TABS[number]['key'];

type ModelBindingRow = {
  modelId: string;
  upstreamModel: string;
};

type ModelSortField = 'alias' | 'provider' | 'official';
type ModelSort = 'default' | `${ModelSortField}_asc` | `${ModelSortField}_desc`;

type ProviderFormState = {
  id?: string;
  name: string;
  type: string;
  baseUrl: string;
  apiKey: string;
  apiVersion: string;
  enabled: boolean;
  allowPrivateNetwork: boolean;
  modelPrefix: string;
  defaultChatModel: string;
  defaultResponsesModel: string;
  defaultImageModel: string;
  defaultVideoModel: string;
  defaultDecisionModel: string;
  mediaProtocol: string;
  decisionProtocol: string;
  mediaAuthType: string;
  googleCredentialsJson: string;
  hasGoogleCredentials: boolean;
  vertexProjectId: string;
  vertexLocation: string;
  vertexGcsBucket: string;
  requestExtraBody: string;
  creditUsdRate: string;
  timeoutSeconds: string;
  connectTimeoutSeconds: string;
  pool: string;
  poolPriority: string;
  billingMode: string;
  monthlyFixedCostUsd: string;
  modelManagementMode: string;
  modelBindings: ModelBindingRow[];
};

type ModelFormState = {
  id?: string;
  modelId: string;
  displayName: string;
  providerId: string;
  upstreamModel: string;
  endpointTypes: string[];
  enabled: boolean;
  messagesFallback: boolean;
  fallbackModelIds: string;
  priority: string;
  contextWindow: string;
  supportsStream: boolean;
  supportsTools: boolean;
  supportsVision: string;  // '' = unknown (seed/auto), 'true' / 'false' = admin declaration
  supportsVideo: boolean;
  supportsFile: string;
  responseFormat: string;  // '' = JSON Schema (default), 'json_object' = JSON mode only
  reasoningEfforts: string;
  supportsReasoningEffort: string;  // '' = unknown (default), 'true' / 'false' = admin declaration
  temperature: string;              // '' = pass the request temperature through, otherwise the forced value
  maxVideoBytes: string;
  maxVideoSeconds: string;
  maxImageReferences: string;
  maxVideoReferences: string;
  maxAudioReferences: string;
  maxMixedReferences: string;
  addressingSyntax: string;   // '' = model-family default from the code-level registry
  acceptsAudioReference: string;  // '' = family default, 'true' / 'false' = admin declaration
  nativeAudio: string;            // video render: does the model emit its own audio track
  maxOutputDurationSec: string;   // video render: longest clip the model can produce
  inputPricePer1MTokens: string;
  outputPricePer1MTokens: string;
  cacheReadInputPricePer1MTokens: string;
  peakPriceMultiplier: string;
  imagePricePerImage: string;
  videoPricePerSecond: string;
};

const emptyProviderForm: ProviderFormState = {
  name: '',
  type: 'openai',
  baseUrl: 'https://api.openai.com/v1',
  apiKey: '',
  apiVersion: '',
  enabled: true,
  allowPrivateNetwork: false,
  modelPrefix: 'openai/',
  defaultChatModel: '',
  defaultResponsesModel: '',
  defaultImageModel: '',
  defaultVideoModel: '',
  defaultDecisionModel: '',
  mediaProtocol: '',
  decisionProtocol: '',
  mediaAuthType: 'API_KEY',
  googleCredentialsJson: '',
  hasGoogleCredentials: false,
  vertexProjectId: '',
  vertexLocation: 'us-central1',
  vertexGcsBucket: '',
  requestExtraBody: '',
  creditUsdRate: '',
  timeoutSeconds: '120',
  connectTimeoutSeconds: '10',
  pool: '',
  poolPriority: '',
  billingMode: '',
  monthlyFixedCostUsd: '',
  modelManagementMode: 'EXPLICIT_ROWS',
  modelBindings: [],
};

const emptyModelForm: ModelFormState = {
  modelId: '',
  displayName: '',
  providerId: '',
  upstreamModel: '',
  endpointTypes: ['chat.completions'],
  enabled: true,
  messagesFallback: false,
  fallbackModelIds: '',
  priority: '100',
  contextWindow: '',
  supportsStream: true,
  supportsTools: false,
  supportsVision: '',
  supportsVideo: false,
  supportsFile: '',
  responseFormat: '',
  reasoningEfforts: '',
  supportsReasoningEffort: '',
  temperature: '',
  maxVideoBytes: '',
  maxVideoSeconds: '',
  maxImageReferences: '',
  maxVideoReferences: '',
  maxAudioReferences: '',
  maxMixedReferences: '',
  addressingSyntax: '',
  acceptsAudioReference: '',
  nativeAudio: '',
  maxOutputDurationSec: '',
  inputPricePer1MTokens: '',
  outputPricePer1MTokens: '',
  cacheReadInputPricePer1MTokens: '',
  peakPriceMultiplier: '',
  imagePricePerImage: '',
  videoPricePerSecond: '',
};

function keepRoutingEdits(previous: GatewayRoutingPolicy, draft: GatewayRoutingPolicy, updated: GatewayRoutingPolicy) {
  let conflict = false;
  function merge<T extends object>(base: T, local: T, remote: T) {
    const result = { ...remote };
    for (const key of Object.keys(local) as (keyof T)[]) {
      const original = JSON.stringify(base[key]);
      const edited = JSON.stringify(local[key]);
      const latest = JSON.stringify(remote[key]);
      if (edited === original || edited === latest) continue;
      if (original !== latest) conflict = true;
      result[key] = local[key];
    }
    return result;
  }

  const { planes, overflowCircuitBreaker, ...fields } = draft;
  const merged = {
    ...merge(previous, fields, updated),
    overflowCircuitBreaker: merge(previous.overflowCircuitBreaker, overflowCircuitBreaker, updated.overflowCircuitBreaker),
    planes: updated.planes.map(rule => {
      const base = previous.planes.find(item => item.plane === rule.plane);
      const edited = planes.find(item => item.plane === rule.plane);
      if (!base || !edited) return rule;
      return merge(base, { ...edited, overflowEnabled: rule.overflowEnabled }, rule);
    }),
  };
  return { draft: JSON.stringify(merged) === JSON.stringify(updated) ? null : merged, conflict };
}

export default function GatewayProviders() {
  const [activeTab, setActiveTab] = useState<Tab>('providers');
  const listView = useRef<HTMLDivElement>(null);
  const listOffsets = useRef({ providers: 0, models: 0 });
  const [providers, setProviders] = useState<GatewayProvider[]>([]);
  const [models, setModels] = useState<GatewayModel[]>([]);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [testingId, setTestingId] = useState<string | null>(null);
  const [configError, setConfigError] = useState('');
  const [tabErrors, setTabErrors] = useState<Partial<Record<Tab, string>>>({});
  const setError = (message: string) => setTabErrors(current => ({ ...current, [activeTab]: message }));
  const [providerPanelOpen, setProviderPanelOpen] = useState(false);
  const [modelPanelOpen, setModelPanelOpen] = useState(false);
  const [discoveryPanelOpen, setDiscoveryPanelOpen] = useState(false);
  const [discovering, setDiscovering] = useState(false);
  const [discoveryProviderId, setDiscoveryProviderId] = useState('');
  const [discoveredModels, setDiscoveredModels] = useState<GatewayDiscoveredModel[]>([]);
  const [selectedDiscoveredModels, setSelectedDiscoveredModels] = useState<Set<string>>(new Set());
  const [providerModelsPanelId, setProviderModelsPanelId] = useState<string | null>(null);
  const [providerForm, setProviderForm] = useState<ProviderFormState>(emptyProviderForm);
  const [modelForm, setModelForm] = useState<ModelFormState>(emptyModelForm);
  const [modalityBaseline, setModalityBaseline] = useState<{ supportsVision: string; supportsFile: string; supportsReasoningEffort: string } | null>(null);
  const [providerSearch, setProviderSearch] = useState('');
  const [modelSearch, setModelSearch] = useState('');
  const [modelSort, setModelSort] = useListState<ModelSort>('gateway.modelSort', 'default');
  const [routingError, setRoutingError] = useState('');
  const [routingDraft, setRoutingDraft] = useState<GatewayRoutingPolicy | null>(null);
  const [routingPolicy, setRoutingPolicy] = useState<GatewayRoutingPolicy | null>(null);
  const [routingLoading, setRoutingLoading] = useState(false);
  const [routingSaving, setRoutingSaving] = useState(false);
  const [routingSavedNotice, setRoutingSavedNotice] = useState('');
  const overflowRequest = useRef(0);
  const overflowWindow = useRef(60);
  const [overflowError, setOverflowError] = useState('');
  const [overflowStats, setOverflowStats] = useState<GatewayOverflowStats | null>(null);
  const [overflowWindowMinutes, setOverflowWindowMinutes] = useState(60);
  const [overflowLoading, setOverflowLoading] = useState(false);
  const [overflowDisabling, setOverflowDisabling] = useState(false);

  const selectedType = useMemo(
    () => PROVIDER_TYPES.find(type => type.value === providerForm.type) || PROVIDER_TYPES[0],
    [providerForm.type],
  );

  const providerById = useMemo(() => {
    const map = new Map<string, GatewayProvider>();
    providers.forEach(provider => map.set(provider.id, provider));
    return map;
  }, [providers]);

  const modelCountByProvider = useMemo(() => {
    const counts = new Map<string, number>();
    models.forEach(model => counts.set(model.providerId, (counts.get(model.providerId) ?? 0) + 1));
    return counts;
  }, [models]);

  const providerModelsPanelProvider = providerModelsPanelId ? providerById.get(providerModelsPanelId) : undefined;

  const visibleProviders = useMemo(() => {
    const query = providerSearch.trim().toLowerCase();
    return query ? providers.filter(provider =>
      [provider.name, provider.type, provider.pool, provider.modelPrefix, provider.baseUrl]
        .some(value => value?.toLowerCase().includes(query))) : providers;
  }, [providers, providerSearch]);

  const sortedModels = useMemo(
    () => sortGatewayModels(models, modelSort, providerById),
    [models, modelSort, providerById],
  );

  const visibleModels = useMemo(() => {
    const query = modelSearch.trim().toLowerCase();
    if (!query) return sortedModels;
    return sortedModels.filter(model => {
      const provider = providerById.get(model.providerId);
      return [model.modelId, model.displayName, model.upstreamModel, model.providerName, provider?.name, provider?.pool]
        .some(value => value?.toLowerCase().includes(query));
    });
  }, [sortedModels, modelSearch, providerById]);

  const toggleModelSort = (field: ModelSortField) => {
    const asc: ModelSort = `${field}_asc`;
    const desc: ModelSort = `${field}_desc`;
    setModelSort(modelSort === asc ? desc : modelSort === desc ? 'default' : asc);
  };

  const load = async () => {
    setLoading(true);
    setConfigError('');
    try {
      const [providerResponse, modelResponse] = await Promise.all([
        api.gateway.listProviders(),
        api.gateway.listModels(),
      ]);
      setProviders(providerResponse.providers || []);
      setModels(modelResponse.models || []);
    } catch (err) {
      setConfigError(err instanceof Error ? err.message : 'Failed to load gateway config');
    } finally {
      setLoading(false);
    }
  };

  const loadOverflowStats = async () => {
    const request = ++overflowRequest.current;
    setOverflowLoading(true);
    setOverflowError('');
    try {
      const stats = await api.gateway.overflowStats(overflowWindow.current);
      if (request === overflowRequest.current) setOverflowStats(stats);
    } catch (err) {
      if (request === overflowRequest.current) {
        setOverflowStats(null);
        setOverflowError(err instanceof Error ? err.message : 'Failed to load overflow stats');
      }
    } finally {
      if (request === overflowRequest.current) setOverflowLoading(false);
    }
  };

  const loadRoutingPolicy = async () => {
    setRoutingLoading(true);
    setRoutingError('');
    try {
      const policy = await api.gateway.getRoutingPolicy();
      setRoutingPolicy(policy);
    } catch (err) {
      setRoutingError(err instanceof Error ? err.message : 'Failed to load routing policy');
    } finally {
      setRoutingLoading(false);
    }
  };

  const selectTab = (tab: Tab) => {
    if (tab === activeTab) return;
    if (activeTab !== 'routing' && listView.current) {
      listOffsets.current[activeTab] = listView.current.scrollTop;
    }
    setActiveTab(tab);
    if (tab === 'routing' && !routingPolicy && !routingLoading && !routingError && !overflowDisabling) {
      void loadRoutingPolicy();
    }
  };

  const policy = routingDraft ?? routingPolicy;
  const policyBusy = routingSaving || routingLoading || overflowDisabling;

  const saveRoutingPolicy = async () => {
    if (!policy || policyBusy) return;
    setRoutingSaving(true);
    setRoutingError('');
    setRoutingSavedNotice('');
    try {
      const payload: GatewayRoutingPolicy = {
        ...policy,
        planes: policy.planes.map(plane => (
          plane.plane === 'agent'
            ? {
                ...plane,
                overflowEnabled: false,
                overflowPools: [],
                messagesFallbackModelId: plane.messagesFallbackModelId?.trim() || null,
                defaultChatModelId: plane.defaultChatModelId?.trim() || null,
              }
            : {
                ...plane,
                messagesFallbackModelId: plane.messagesFallbackModelId?.trim() || null,
                defaultChatModelId: plane.defaultChatModelId?.trim() || null,
              }
        )),
      };
      await api.gateway.updateRoutingPolicy(payload);
      const reloaded = await api.gateway.getRoutingPolicy();
      setRoutingPolicy(reloaded);
      setRoutingDraft(null);
      setRoutingSavedNotice('Routing policy saved.');
      void loadOverflowStats();
    } catch (err) {
      setRoutingError(err instanceof Error ? err.message : 'Failed to save routing policy');
    } finally {
      setRoutingSaving(false);
    }
  };

  const handleDisableOverflow = async () => {
    if (policyBusy) return;
    setOverflowDisabling(true);
    setOverflowError('');
    try {
      const updatedPolicy = await api.gateway.disableOverflow();
      setRoutingPolicy(updatedPolicy);
      const edits = routingDraft && routingPolicy && keepRoutingEdits(routingPolicy, routingDraft, updatedPolicy);
      setRoutingDraft(edits?.draft ?? null);
      setRoutingSavedNotice('');
      setRoutingError(edits?.conflict ? 'Some settings you edited also changed on the server. Review your draft before saving.' : '');
      await loadOverflowStats();
    } catch (err) {
      setOverflowError(err instanceof Error ? err.message : 'Failed to disable overflow');
      if (!routingPolicy) await loadRoutingPolicy();
    } finally {
      setOverflowDisabling(false);
    }
  };

  const handleOverflowWindowChange = (minutes: number) => {
    overflowWindow.current = minutes;
    setOverflowWindowMinutes(minutes);
    void loadOverflowStats();
  };

  useEffect(() => {
    void load();
    void loadOverflowStats();
  }, []);

  useLayoutEffect(() => {
    if (activeTab === 'routing' || !listView.current) return;
    listView.current.scrollTop = listOffsets.current[activeTab];
  }, [activeTab]);

  const openCreateProvider = () => {
    setProviderForm(emptyProviderForm);
    setProviderPanelOpen(true);
  };

  const openEditProvider = (provider: GatewayProvider) => {
    setProviderForm({
      id: provider.id,
      name: provider.name || '',
      type: provider.type || 'openai',
      baseUrl: provider.baseUrl || '',
      apiKey: '',
      apiVersion: provider.apiVersion || '',
      enabled: provider.enabled !== false,
      allowPrivateNetwork: provider.allowPrivateNetwork === true,
      modelPrefix: provider.modelPrefix || '',
      defaultChatModel: provider.defaultChatModel || '',
      defaultResponsesModel: provider.defaultResponsesModel || '',
      defaultImageModel: provider.defaultImageModel || '',
      defaultVideoModel: provider.defaultVideoModel || '',
      defaultDecisionModel: provider.defaultDecisionModel || '',
      mediaProtocol: provider.mediaProtocol || '',
      decisionProtocol: provider.decisionProtocol || '',
      mediaAuthType: provider.mediaAuthType || 'API_KEY',
      googleCredentialsJson: '',
      hasGoogleCredentials: provider.hasGoogleCredentials === true,
      vertexProjectId: provider.vertexProjectId || '',
      vertexLocation: provider.vertexLocation || 'us-central1',
      vertexGcsBucket: provider.vertexGcsBucket || '',
      requestExtraBody: provider.requestExtraBody || '',
      creditUsdRate: provider.creditUsdRate == null ? '' : String(provider.creditUsdRate),
      timeoutSeconds: String(provider.timeoutSeconds || 120),
      connectTimeoutSeconds: String(provider.connectTimeoutSeconds || 10),
      pool: provider.pool || '',
      poolPriority: provider.poolPriority == null ? '' : String(provider.poolPriority),
      billingMode: provider.billingMode || '',
      monthlyFixedCostUsd: provider.monthlyFixedCostUsd == null ? '' : String(provider.monthlyFixedCostUsd),
      modelManagementMode: provider.modelManagementMode || 'EXPLICIT_ROWS',
      modelBindings: Object.entries(provider.modelBindings || {}).map(([modelId, upstreamModel]) => ({ modelId, upstreamModel })),
    });
    setProviderPanelOpen(true);
  };

  const changeType = (type: string) => {
    const preset = PROVIDER_TYPES.find(item => item.value === type) || PROVIDER_TYPES[0];
    setProviderForm(current => ({
      ...current,
      type,
      baseUrl: current.id ? current.baseUrl : preset.baseUrl,
      modelPrefix: current.id ? current.modelPrefix : preset.prefix,
    }));
  };

  const saveProvider = async () => {
    setSaving(true);
    setError('');
    try {
      const payload: GatewayProviderRequest = {
        name: providerForm.name,
        type: providerForm.type,
        baseUrl: providerForm.baseUrl,
        apiKey: providerForm.apiKey,
        apiVersion: providerForm.apiVersion,
        enabled: providerForm.enabled,
        allowPrivateNetwork: providerForm.allowPrivateNetwork,
        modelPrefix: providerForm.modelPrefix,
        defaultChatModel: providerForm.defaultChatModel,
        defaultResponsesModel: providerForm.defaultResponsesModel,
        defaultImageModel: providerForm.defaultImageModel,
        defaultVideoModel: providerForm.defaultVideoModel,
        defaultDecisionModel: providerForm.defaultDecisionModel,
        mediaProtocol: providerForm.mediaProtocol,
        decisionProtocol: providerForm.decisionProtocol,
        mediaAuthType: providerForm.mediaAuthType,
        googleCredentialsJson: providerForm.googleCredentialsJson,
        vertexProjectId: providerForm.vertexProjectId,
        vertexLocation: providerForm.vertexLocation,
        vertexGcsBucket: providerForm.vertexGcsBucket,
        requestExtraBody: providerForm.requestExtraBody,
        timeoutSeconds: Number(providerForm.timeoutSeconds || 120),
        connectTimeoutSeconds: Number(providerForm.connectTimeoutSeconds || 10),
        pool: providerForm.pool.trim() || null,
        poolPriority: optionalNumber(providerForm.poolPriority, 'Pool priority'),
        billingMode: providerForm.billingMode || null,
        monthlyFixedCostUsd: providerForm.billingMode === 'SUBSCRIPTION'
          ? optionalNumber(providerForm.monthlyFixedCostUsd, 'Monthly fixed cost')
          : null,
        modelManagementMode: providerForm.modelManagementMode || null,
        modelBindings: providerForm.modelManagementMode === 'BINDINGS'
          ? Object.fromEntries(
              providerForm.modelBindings
                .map(row => [row.modelId.trim(), row.upstreamModel.trim()] as const)
                .filter(([modelId]) => Boolean(modelId)),
            )
          : null,
      };
      if (providerForm.creditUsdRate !== '') payload.creditUsdRate = Number(providerForm.creditUsdRate);
      const saved = providerForm.id
        ? await api.gateway.updateProvider(providerForm.id, payload)
        : await api.gateway.createProvider(payload);
      setProviderPanelOpen(false);
      await load();
      if (!providerForm.id) setProviderModelsPanelId(saved.id);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to save gateway provider');
    } finally {
      setSaving(false);
    }
  };

  const removeProvider = async (provider: GatewayProvider) => {
    const modelCount = models.filter(model => model.providerId === provider.id).length;
    const confirmMessage = modelCount > 0
      ? `Delete ${provider.name}? This will also delete ${modelCount} model${modelCount === 1 ? '' : 's'} configured under this provider.`
      : `Delete ${provider.name}?`;
    if (!window.confirm(confirmMessage)) return;
    setError('');
    try {
      await api.gateway.deleteProvider(provider.id, modelCount > 0);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to delete gateway provider');
    }
  };

  const testProvider = async (provider: GatewayProvider) => {
    setTestingId(provider.id);
    setError('');
    try {
      await api.gateway.testProvider(provider.id);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to test gateway provider');
    } finally {
      setTestingId(null);
    }
  };

  const openDiscoverModels = () => {
    const providerId = providers[0]?.id || '';
    setDiscoveryProviderId(providerId);
    setDiscoveredModels([]);
    setSelectedDiscoveredModels(new Set());
    setDiscoveryPanelOpen(true);
    if (providerId) void discoverModels(providerId);
  };

  const openEditModel = (model: GatewayModel) => {
    setModelForm({
      id: model.id,
      modelId: model.modelId || '',
      displayName: model.displayName || '',
      providerId: model.providerId || '',
      upstreamModel: model.upstreamModel || '',
      endpointTypes: model.endpointTypes?.length ? model.endpointTypes : ['chat.completions'],
      enabled: model.enabled !== false,
      messagesFallback: model.messagesFallback === true,
      fallbackModelIds: model.fallbackModelIds?.join(', ') || '',
      priority: String(model.priority ?? 100),
      contextWindow: model.contextWindow ? String(model.contextWindow) : '',
      supportsStream: model.supportsStream === true,
      supportsTools: model.supportsTools === true,
      supportsVision: model.supportsVision == null ? '' : String(model.supportsVision),
      supportsVideo: model.supportsVideo === true,
      supportsFile: model.supportsFile == null ? '' : String(model.supportsFile),
      responseFormat: model.responseFormat || '',
      reasoningEfforts: model.reasoningEfforts?.join(', ') || '',
      supportsReasoningEffort: model.supportsReasoningEffort == null ? '' : String(model.supportsReasoningEffort),
      temperature: model.temperature == null ? '' : String(model.temperature),
      maxVideoBytes: model.maxVideoBytes == null ? '' : String(model.maxVideoBytes),
      maxVideoSeconds: model.maxVideoSeconds == null ? '' : String(model.maxVideoSeconds),
      maxImageReferences: model.maxImageReferences == null ? '' : String(model.maxImageReferences),
      maxVideoReferences: model.maxVideoReferences == null ? '' : String(model.maxVideoReferences),
      maxAudioReferences: model.maxAudioReferences == null ? '' : String(model.maxAudioReferences),
      maxMixedReferences: model.maxMixedReferences == null ? '' : String(model.maxMixedReferences),
      addressingSyntax: model.addressingSyntax || '',
      acceptsAudioReference: model.acceptsAudioReference == null ? '' : String(model.acceptsAudioReference),
      nativeAudio: model.nativeAudio == null ? '' : String(model.nativeAudio),
      maxOutputDurationSec: model.maxOutputDurationSec == null ? '' : String(model.maxOutputDurationSec),
      inputPricePer1MTokens: model.inputPricePer1MTokens == null ? '' : String(model.inputPricePer1MTokens),
      outputPricePer1MTokens: model.outputPricePer1MTokens == null ? '' : String(model.outputPricePer1MTokens),
      cacheReadInputPricePer1MTokens: model.cacheReadInputPricePer1MTokens == null ? '' : String(model.cacheReadInputPricePer1MTokens),
      peakPriceMultiplier: model.peakPriceMultiplier == null ? '' : String(model.peakPriceMultiplier),
      imagePricePerImage: model.imagePricePerImage == null ? '' : String(model.imagePricePerImage),
      videoPricePerSecond: model.videoPricePerSecond == null ? '' : String(model.videoPricePerSecond),
    });
    setModalityBaseline({
      supportsVision: model.supportsVision == null ? '' : String(model.supportsVision),
      supportsFile: model.supportsFile == null ? '' : String(model.supportsFile),
      supportsReasoningEffort: model.supportsReasoningEffort == null ? '' : String(model.supportsReasoningEffort),
    });
    setModelPanelOpen(true);
  };

  const openCreateModel = () => {
    setModelForm({
      ...emptyModelForm,
      providerId: providers[0]?.id || '',
    });
    setModalityBaseline({ supportsVision: '', supportsFile: '', supportsReasoningEffort: '' });
    setModelPanelOpen(true);
  };

  const saveModel = async () => {
    setSaving(true);
    setError('');
    try {
      const payload: GatewayModelRequest = {
        modelId: modelForm.modelId,
        displayName: modelForm.displayName,
        providerId: modelForm.providerId,
        upstreamModel: modelForm.upstreamModel,
        endpointTypes: modelForm.endpointTypes,
        enabled: modelForm.enabled,
        messagesFallback: modelForm.messagesFallback,
        fallbackModelIds: modelForm.fallbackModelIds.split(',').map(v => v.trim()).filter(Boolean),
        priority: optionalNumber(modelForm.priority, 'Priority'),
        supportsVideo: modelForm.supportsVideo,
        maxVideoBytes: optionalNumber(modelForm.maxVideoBytes, 'Max video bytes'),
        maxVideoSeconds: optionalNumber(modelForm.maxVideoSeconds, 'Max video seconds'),
        maxImageReferences: optionalNumber(modelForm.maxImageReferences, 'Max image references'),
        maxVideoReferences: optionalNumber(modelForm.maxVideoReferences, 'Max video references'),
        maxAudioReferences: optionalNumber(modelForm.maxAudioReferences, 'Max audio references'),
        maxMixedReferences: optionalNumber(modelForm.maxMixedReferences, 'Max mixed references'),
        addressingSyntax: modelForm.addressingSyntax || null,
        acceptsAudioReference: modelForm.acceptsAudioReference === '' ? null : modelForm.acceptsAudioReference === 'true',
        nativeAudio: modelForm.nativeAudio === '' ? null : modelForm.nativeAudio === 'true',
        maxOutputDurationSec: modelForm.maxOutputDurationSec === '' ? null : optionalNumber(modelForm.maxOutputDurationSec, 'Max output duration'),
      };
      // modality declarations drive routing; only send fields the admin actually touched,
      // otherwise a null (unknown, resolved via seed) would be silently rewritten on every save
      if (!modalityBaseline || modelForm.supportsVision !== modalityBaseline.supportsVision) {
        payload.supportsVision = modelForm.supportsVision === '' ? null : modelForm.supportsVision === 'true';
      }
      if (!modalityBaseline || modelForm.supportsFile !== modalityBaseline.supportsFile) {
        payload.supportsFile = modelForm.supportsFile === '' ? null : modelForm.supportsFile === 'true';
      }
      if (!modalityBaseline || modelForm.supportsReasoningEffort !== modalityBaseline.supportsReasoningEffort) {
        payload.supportsReasoningEffort = modelForm.supportsReasoningEffort === '' ? null : modelForm.supportsReasoningEffort === 'true';
      }
      const reasoningEfforts = modelForm.reasoningEfforts.split(',').map(v => v.trim().toLowerCase()).filter(Boolean);
      if (reasoningEfforts.length) payload.reasoningEfforts = reasoningEfforts;
      else if (modelForm.id) payload.reasoningEfforts = [];
      if (modelForm.responseFormat) payload.responseFormat = modelForm.responseFormat;
      else if (modelForm.id) payload.responseFormat = null;
      if (modelForm.contextWindow !== '') payload.contextWindow = optionalNumber(modelForm.contextWindow, 'Context window');
      else if (modelForm.id) payload.contextWindow = null;
      if (modelForm.temperature !== '') payload.temperature = optionalNumber(modelForm.temperature, 'Temperature');
      else if (modelForm.id) payload.temperature = null;
      if (modelForm.inputPricePer1MTokens !== '') payload.inputPricePer1MTokens = optionalNumber(modelForm.inputPricePer1MTokens, 'Input price per 1M');
      if (modelForm.outputPricePer1MTokens !== '') payload.outputPricePer1MTokens = optionalNumber(modelForm.outputPricePer1MTokens, 'Output price per 1M');
      if (modelForm.cacheReadInputPricePer1MTokens !== '') payload.cacheReadInputPricePer1MTokens = optionalNumber(modelForm.cacheReadInputPricePer1MTokens, 'Cache read price per 1M');
      if (modelForm.peakPriceMultiplier !== '') payload.peakPriceMultiplier = optionalNumber(modelForm.peakPriceMultiplier, 'Peak price multiplier');
      if (modelForm.imagePricePerImage !== '') payload.imagePricePerImage = optionalNumber(modelForm.imagePricePerImage, 'Image price per image');
      if (modelForm.videoPricePerSecond !== '') payload.videoPricePerSecond = optionalNumber(modelForm.videoPricePerSecond, 'Video price per second');
      if (modelForm.id) {
        await api.gateway.updateModel(modelForm.id, payload);
      } else {
        await api.gateway.createModel(payload);
      }
      setModelPanelOpen(false);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to save gateway model');
    } finally {
      setSaving(false);
    }
  };

  const discoverModels = async (providerId = discoveryProviderId) => {
    if (!providerId) return;
    setDiscovering(true);
    setError('');
    try {
      const response = await api.gateway.discoverModels(providerId);
      const rows = response.models || [];
      setDiscoveredModels(rows);
      setSelectedDiscoveredModels(new Set(rows.filter(model => !model.imported).map(model => model.id)));
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to sync provider models');
    } finally {
      setDiscovering(false);
    }
  };

  const changeDiscoveryProvider = (providerId: string) => {
    setDiscoveryProviderId(providerId);
    setDiscoveredModels([]);
    setSelectedDiscoveredModels(new Set());
    if (providerId) void discoverModels(providerId);
  };

  const openProviderModels = (providerId: string) => {
    setProviderModelsPanelId(providerId);
  };

  const syncProviderModels = (providerId: string) => {
    setProviderModelsPanelId(null);
    setDiscoveryProviderId(providerId);
    setDiscoveredModels([]);
    setSelectedDiscoveredModels(new Set());
    setDiscoveryPanelOpen(true);
    void discoverModels(providerId);
  };

  const addModelForProvider = (providerId: string) => {
    setProviderModelsPanelId(null);
    setModelForm({ ...emptyModelForm, providerId });
    setModalityBaseline({ supportsVision: '', supportsFile: '', supportsReasoningEffort: '' });
    setModelPanelOpen(true);
  };

  const editModelFromProviderPanel = (model: GatewayModel) => {
    setProviderModelsPanelId(null);
    openEditModel(model);
  };

  const toggleDiscoveredModel = (modelId: string, checked: boolean) => {
    setSelectedDiscoveredModels(current => {
      const next = new Set(current);
      if (checked) {
        next.add(modelId);
      } else {
        next.delete(modelId);
      }
      return next;
    });
  };

  const toggleSelectAllDiscoveredModels = () => {
    const nonImported = discoveredModels.filter(model => !model.imported);
    if (nonImported.length === 0) return;
    if (selectedDiscoveredModels.size === nonImported.length) {
      setSelectedDiscoveredModels(new Set());
    } else {
      setSelectedDiscoveredModels(new Set(nonImported.map(model => model.id)));
    }
  };

  const importDiscoveredModels = async () => {
    if (!discoveryProviderId || selectedDiscoveredModels.size === 0) return;
    setSaving(true);
    setError('');
    try {
      await api.gateway.importModels(discoveryProviderId, {
        models: Array.from(selectedDiscoveredModels).map(upstreamModel => ({ upstreamModel })),
      });
      setDiscoveryPanelOpen(false);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to import provider models');
    } finally {
      setSaving(false);
    }
  };

  const removeModel = async (model: GatewayModel) => {
    if (!window.confirm(`Delete ${model.modelId}?`)) return;
    setError('');
    try {
      await api.gateway.deleteModel(model.id);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to delete gateway model');
    }
  };

  const setDefaultModel = async (model: GatewayModel) => {
    setError('');
    try {
      if (model.isDefault) {
        await api.gateway.clearDefaultModel(model.id);
      } else {
        await api.gateway.setDefaultModel(model.id);
      }
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to update default model');
    }
  };

  // disabled models stop routing and disappear from every agent-facing list: the model
  // dropdowns, the generate_image / generate_video descriptions and the drama model hints
  const toggleModel = async (model: GatewayModel) => {
    setError('');
    try {
      await api.gateway.updateModel(model.id, { enabled: model.enabled === false });
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to update gateway model');
    }
  };

  const toggleEndpoint = (endpoint: string, checked: boolean) => {
    setModelForm(current => {
      const next = checked
        ? [...current.endpointTypes.filter(value => value !== endpoint), endpoint]
        : current.endpointTypes.filter(value => value !== endpoint);
      return { ...current, endpointTypes: next.length ? next : [endpoint] };
    });
  };

  const actions = (
    <div className="gateway-actions">
      {activeTab === 'routing' ? (
        <>
          {routingDraft && <span className="gateway-unsaved">Unsaved changes</span>}
          <button className="gateway-primary" onClick={saveRoutingPolicy} disabled={!policy || policyBusy}>
            <Save size={16} />{routingSaving ? 'Saving...' : 'Save Policy'}
          </button>
        </>
      ) : activeTab === 'providers' ? (
        <button className="gateway-primary" onClick={openCreateProvider}>
          <Plus size={16} />Provider
        </button>
      ) : (
        <>
          <button onClick={openDiscoverModels} disabled={!providers.length}>
            <RefreshCw size={15} />Sync
          </button>
          <button className="gateway-primary" onClick={openCreateModel}>
            <Plus size={16} />Model
          </button>
        </>
      )}
    </div>
  );

  const overflow = (
    <GatewayOverflowBanner
      stats={overflowStats}
      showSummary={activeTab === 'routing'}
      windowMinutes={overflowWindowMinutes}
      loading={overflowLoading}
      disabling={overflowDisabling}
      busy={policyBusy}
      onWindowChange={handleOverflowWindowChange}
      onRefresh={loadOverflowStats}
      onDisableOverflow={handleDisableOverflow}
    />
  );

  return (
    <div className="gateway-page h-full">
      <TabbedPage id="gateway" title="Gateway" tabs={GATEWAY_TABS} value={activeTab} onChange={selectTab} action={actions}>
        {configError && (
          <div role="alert" className="gateway-error">
            {configError}
            <button className="underline cursor-pointer" onClick={load}>Retry</button>
          </div>
        )}
        {activeTab !== 'models' && overflowError && (
          <div className="gateway-error" role="alert">{overflowError}</div>
        )}
        {activeTab !== 'routing' && (
          <div key={activeTab} ref={listView} className="gateway-view">
            {tabErrors[activeTab] && <div className="gateway-error" role="alert">{tabErrors[activeTab]}</div>}
            {activeTab === 'providers' ? (
              <>
                {overflow}
                <GatewaySearch tab="providers" value={providerSearch} onChange={setProviderSearch}
                  total={providers.length} count={visibleProviders.length} loading={loading} />
                {renderProvidersTable({
                  providers: visibleProviders,
                  filtered: !!providerSearch.trim(),
                  loading,
                  testingId,
                  modelCountByProvider,
                  testProvider,
                  openProviderModels,
                  openEditProvider,
                  removeProvider,
                })}
              </>
            ) : (
              <>
                <GatewaySearch tab="models" value={modelSearch} onChange={setModelSearch}
                  total={models.length} count={visibleModels.length} loading={loading} />
                {renderModelsTable({
                  models: visibleModels,
                  filtered: !!modelSearch.trim(),
                  loading,
                  sort: modelSort,
                  onSort: toggleModelSort,
                  providerById,
                  openEditModel,
                  removeModel,
                  setDefaultModel,
                  toggleModel,
                })}
              </>
            )}
          </div>
        )}
        {activeTab === 'routing' && routingError && (
          <div role="alert" className="gateway-error">
            {routingError}
            {!policy && <button className="underline cursor-pointer" onClick={loadRoutingPolicy}>Retry</button>}
          </div>
        )}
        {activeTab === 'routing' && routingSavedNotice && (
          <div role="status" className="gateway-saved"><CheckCircle2 size={15} />{routingSavedNotice}</div>
        )}
        <div className="gateway-view" hidden={activeTab !== 'routing'}>
          {activeTab === 'routing' && overflow}
          {policy && routingPolicy ? (
            <GatewayTrafficRouting
              policy={policy}
              savedPolicy={routingPolicy}
              saving={policyBusy}
              providers={providers}
              models={models}
              onPolicyChange={next => {
                setRoutingDraft(JSON.stringify(next) === JSON.stringify(routingPolicy) ? null : next);
                setRoutingSavedNotice('');
                setRoutingError('');
              }}
              onPreviewRoute={params => api.gateway.previewRoute(params)}
            />
          ) : policyBusy && (
            <div role="status" className="py-10 text-center text-sm">Loading routing policy...</div>
          )}
        </div>
      </TabbedPage>

      {providerPanelOpen && renderProviderPanel({
        form: providerForm,
        selectedType,
        saving,
        setForm: setProviderForm,
        changeType,
        close: () => setProviderPanelOpen(false),
        save: saveProvider,
      })}

      {modelPanelOpen && renderModelPanel({
        form: modelForm,
        provider: providerById.get(modelForm.providerId),
        providers,
        saving,
        setForm: setModelForm,
        toggleEndpoint,
        close: () => setModelPanelOpen(false),
        save: saveModel,
      })}

      {providerModelsPanelProvider && renderProviderModelsPanel({
        provider: providerModelsPanelProvider,
        models: models.filter(model => model.providerId === providerModelsPanelProvider.id),
        sync: syncProviderModels,
        addModel: addModelForProvider,
        editModel: editModelFromProviderPanel,
        close: () => setProviderModelsPanelId(null),
      })}

      {discoveryPanelOpen && renderDiscoverModelsPanel({
        providers,
        providerId: discoveryProviderId,
        models: discoveredModels,
        selectedModels: selectedDiscoveredModels,
        discovering,
        saving,
        changeProvider: changeDiscoveryProvider,
        discover: discoverModels,
        toggleModel: toggleDiscoveredModel,
        toggleSelectAll: toggleSelectAllDiscoveredModels,
        close: () => setDiscoveryPanelOpen(false),
        importModels: importDiscoveredModels,
      })}
    </div>
  );
}

function GatewaySearch({ tab, value, onChange, count, total, loading }: {
  tab: 'providers' | 'models';
  value: string;
  onChange: (value: string) => void;
  count: number;
  total: number;
  loading: boolean;
}) {
  return (
    <div className="gateway-search">
      <label>
        <Search size={16} aria-hidden="true" />
        <input type="search" aria-label={`Search ${tab}`} value={value} onChange={e => onChange(e.target.value)}
          placeholder={tab === 'providers' ? 'Search by provider, pool or URL' : 'Search by model, provider or pool'} />
      </label>
      <span role="status">
        {!loading && <>{count !== total && `${count} of `}{total} {total === 1 ? tab.slice(0, -1) : tab}</>}
      </span>
    </div>
  );
}

function renderProvidersTable(props: {
  filtered: boolean;
  providers: GatewayProvider[];
  loading: boolean;
  testingId: string | null;
  modelCountByProvider: Map<string, number>;
  testProvider: (provider: GatewayProvider) => void;
  openProviderModels: (providerId: string) => void;
  openEditProvider: (provider: GatewayProvider) => void;
  removeProvider: (provider: GatewayProvider) => void;
}) {
  const { providers, loading, testingId, modelCountByProvider, testProvider, openProviderModels, openEditProvider, removeProvider } = props;
  return (
    <div className="rounded-lg border overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
      <table className="w-full text-sm">
        <thead style={{ background: 'var(--color-bg-secondary)' }}>
          <tr className="text-left" style={{ color: 'var(--color-text-secondary)' }}>
            <th className="px-3 py-3 font-medium">Provider</th>
            <th className="px-3 py-3 font-medium">Pool</th>
            <th className="px-3 py-3 font-medium">Route Prefix</th>
            <th className="px-3 py-3 font-medium">Base URL</th>
            <th className="px-3 py-3 font-medium">Key</th>
            <th className="px-3 py-3 font-medium">Network</th>
            <th className="px-3 py-3 font-medium">Status</th>
            <th className="px-3 py-3 font-medium text-right">Actions</th>
          </tr>
        </thead>
        <tbody>
          {loading ? (
            <EmptyRow colSpan={8}>Loading...</EmptyRow>
          ) : providers.length === 0 ? (
            <EmptyRow colSpan={8}>{props.filtered ? 'No matching providers' : 'No providers configured'}</EmptyRow>
          ) : providers.map(provider => (
            <tr key={provider.id} className="border-t" style={{ borderColor: 'var(--color-border)' }}>
              <td className="px-3 py-3">
                <div className="font-medium">{provider.name}</div>
                <div className="text-xs uppercase mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                  {provider.type}
                  {provider.enabled === false && ' · disabled'}
                </div>
              </td>
              <td className="px-3 py-3 text-xs">
                {provider.pool ? (
                  <div className="flex flex-wrap items-center gap-1.5">
                    <span className="font-mono px-1.5 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)' }}>
                      {provider.pool}
                    </span>
                    {provider.poolPriority != null && (
                      <span style={{ color: 'var(--color-text-secondary)' }}>#{provider.poolPriority}</span>
                    )}
                  </div>
                ) : (
                  <span style={{ color: 'var(--color-text-secondary)' }}>-</span>
                )}
                {provider.modelManagementMode === 'BINDINGS' && (
                  <div className="text-[11px] mt-0.5 font-mono" style={{ color: 'var(--color-primary)' }}>
                    BINDINGS ({Object.keys(provider.modelBindings || {}).length})
                  </div>
                )}
              </td>
              <td className="px-3 py-3 font-mono text-xs">{provider.modelPrefix || '-'}</td>
              <td className="px-3 py-3 max-w-[200px] 2xl:max-w-sm truncate" title={provider.baseUrl}>{provider.baseUrl}</td>
              <td className="px-3 py-3">
                <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
                  <KeyRound size={14} style={{ color: provider.hasApiKey ? 'var(--color-success)' : 'var(--color-text-secondary)' }} />
                  {provider.apiKeyMasked || 'none'}
                </span>
              </td>
              <td className="px-3 py-3 text-xs" style={{ color: provider.allowPrivateNetwork ? 'var(--color-warning)' : 'var(--color-text-secondary)' }}>
                {provider.allowPrivateNetwork ? 'private' : 'public'}
              </td>
              <td className="px-3 py-3">
                {provider.lastTestStatus === 'ok' ? (
                  <span className="inline-flex items-center gap-1.5 text-xs" style={{ color: 'var(--color-success)' }}>
                    <CheckCircle2 size={14} /> OK
                  </span>
                ) : provider.lastTestStatus === 'failed' ? (
                  <span className="inline-flex items-center gap-1.5 text-xs" style={{ color: 'var(--color-error)' }} title={provider.lastTestMessage}>
                    <CircleAlert size={14} /> Failed
                  </span>
                ) : (
                  <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Untested</span>
                )}
              </td>
              <td className="px-3 py-3">
                <div className="flex items-center justify-end gap-1">
                  <IconButton
                    title={`View models (${modelCountByProvider.get(provider.id) ?? 0})`}
                    onClick={() => openProviderModels(provider.id)}>
                    <Boxes size={15} />
                  </IconButton>
                  <IconButton title="Test" onClick={() => testProvider(provider)} disabled={testingId === provider.id}>
                    <RefreshCw size={15} className={testingId === provider.id ? 'animate-spin' : ''} />
                  </IconButton>
                  <IconButton title="Edit" onClick={() => openEditProvider(provider)}>
                    <Pencil size={15} />
                  </IconButton>
                  <IconButton title="Delete" onClick={() => removeProvider(provider)}>
                    <Trash2 size={15} />
                  </IconButton>
                </div>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function renderModelsTable(props: {
  filtered: boolean;
  models: GatewayModel[];
  loading: boolean;
  sort: ModelSort;
  onSort: (field: ModelSortField) => void;
  providerById: Map<string, GatewayProvider>;
  openEditModel: (model: GatewayModel) => void;
  removeModel: (model: GatewayModel) => void;
  setDefaultModel: (model: GatewayModel) => void;
  toggleModel: (model: GatewayModel) => void;
}) {
  const { models, loading, sort, onSort, providerById, openEditModel, removeModel, setDefaultModel, toggleModel } = props;
  return (
    <div className="rounded-lg border overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
      <table className="w-full text-sm">
        <thead style={{ background: 'var(--color-bg-secondary)' }}>
          <tr className="text-left" style={{ color: 'var(--color-text-secondary)' }}>
            <SortableHeader label="Alias" field="alias" sort={sort} onSort={onSort} />
            <th className="px-3 py-3 font-medium hidden min-[1536px]:table-cell">Display Name</th>
            <SortableHeader label="Provider" field="provider" sort={sort} onSort={onSort} />
            <th className="px-3 py-3 font-medium">Pools &amp; Bindings</th>
            <SortableHeader label="Official Model" field="official" sort={sort} onSort={onSort} />
            <th className="px-3 py-3 font-medium">Endpoints</th>
            <th className="px-3 py-3 font-medium hidden min-[1650px]:table-cell">Priority</th>
            <th className="px-3 py-3 font-medium">Capabilities</th>
            <th className="px-3 py-3 font-medium text-right">Actions</th>
          </tr>
        </thead>
        <tbody>
          {loading ? (
            <EmptyRow colSpan={9}>Loading...</EmptyRow>
          ) : models.length === 0 ? (
            <EmptyRow colSpan={9}>{props.filtered ? 'No matching models' : 'No models configured'}</EmptyRow>
          ) : models.map(model => {
            const provider = providerById.get(model.providerId);
            const isBindingsProvider = provider?.modelManagementMode === 'BINDINGS';
            const fromBinding = Boolean(
              isBindingsProvider
              && provider?.modelBindings
              && Object.prototype.hasOwnProperty.call(provider.modelBindings, model.modelId),
            );
            return (
              <tr key={model.id} className="border-t" style={{ borderColor: 'var(--color-border)', opacity: model.enabled === false ? 0.55 : 1 }}>
                <td className="px-3 py-3 max-w-[130px] 2xl:max-w-[160px]">
                  <span className="font-medium font-mono block truncate" title={model.modelId}>
                    {model.modelId}
                  </span>
                  {model.enabled === false && <span className="text-xs ml-1" style={{ color: 'var(--color-warning)' }}>· disabled</span>}
                  {model.messagesFallback && <span className="text-xs ml-1" style={{ color: 'var(--color-accent)' }}>· anthropic fallback</span>}
                </td>
                <td className="px-3 py-3 max-w-[100px] 2xl:max-w-[200px] truncate hidden min-[1536px]:table-cell" title={model.displayName || undefined} style={{ color: 'var(--color-text-secondary)' }}>
                  {model.displayName || '-'}
                </td>
                <td className="px-3 py-3">
                  <div>{model.providerName || provider?.name || model.providerId}</div>
                  {provider?.enabled === false && <div className="text-xs" style={{ color: 'var(--color-warning)' }}>provider disabled</div>}
                </td>
                <td className="px-3 py-3 text-xs">
                  <div className="flex flex-wrap items-center gap-1.5">
                    {provider?.pool ? (
                      <span className="font-mono px-1.5 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)' }}>
                        {provider.pool}
                      </span>
                    ) : (
                      <span style={{ color: 'var(--color-text-secondary)' }}>-</span>
                    )}
                    {isBindingsProvider && (
                      <span
                        className="px-1.5 py-0.5 rounded font-medium"
                        style={fromBinding
                          ? { background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }
                          : { background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}
                        title={fromBinding
                          ? `Bound via provider modelBindings (${model.modelId} → ${provider?.modelBindings?.[model.modelId]})`
                          : 'Explicit model row on a BINDINGS provider'}>
                        {fromBinding ? 'binding' : 'explicit row'}
                      </span>
                    )}
                  </div>
                </td>
                <td className="px-3 py-3 font-mono text-xs max-w-[180px] 2xl:max-w-[220px] truncate" title={model.upstreamModel}>{model.upstreamModel}</td>
                <td className="px-3 py-3">{(model.endpointTypes || []).map(labelEndpoint).join(', ') || '-'}</td>
                <td className="px-3 py-3 hidden min-[1650px]:table-cell">{model.priority ?? 100}</td>
                <td className="px-3 py-3 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                  {[
                    model.supportsStream ? 'stream' : null,
                    model.supportsTools ? 'tools' : null,
                    model.supportsVision ? 'vision' : null,
                    model.supportsVideo ? 'video' : null,
                    model.supportsFile ? 'file' : null,
                    model.contextWindow ? `${model.contextWindow} ctx` : null,
                  ].filter(Boolean).join(', ') || '-'}
                </td>
                <td className="px-3 py-3">
                  <div className="flex items-center justify-end gap-1">
                    <IconButton title={model.isDefault ? 'Clear default' : 'Set as default'} onClick={() => setDefaultModel(model)}>
                      <Star size={15} style={model.isDefault ? { color: 'var(--color-warning)', fill: 'var(--color-warning)' } : undefined} />
                    </IconButton>
                    <IconButton
                      title={model.enabled === false
                        ? 'Enable — model becomes routable and visible to agents again'
                        : 'Disable — model stops routing and is hidden from agents (model lists, generate_image / generate_video)'}
                      onClick={() => toggleModel(model)}
                    >
                      {model.enabled === false
                        ? <Power size={15} />
                        : <Ban size={15} />}
                    </IconButton>
                    <IconButton title="Edit" onClick={() => openEditModel(model)}>
                      <Pencil size={15} />
                    </IconButton>
                    <IconButton title="Delete" onClick={() => removeModel(model)}>
                      <Trash2 size={15} />
                    </IconButton>
                  </div>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}

function renderProviderPanel(props: {
  form: ProviderFormState;
  selectedType: { baseUrl: string };
  saving: boolean;
  setForm: (form: ProviderFormState) => void;
  changeType: (type: string) => void;
  close: () => void;
  save: () => void;
}) {
  const { form, selectedType, saving, setForm, changeType, close, save } = props;
  return (
    <Panel title={form.id ? 'Edit Provider' : 'New Provider'} close={close}>
      <div className="p-5 space-y-4">
        <Field label="Name">
          <input className={inputClass} style={inputStyle} value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} />
        </Field>

        <div className="grid grid-cols-2 gap-4">
          <Field label="Type">
            <select className={inputClass} style={inputStyle} value={form.type} onChange={e => changeType(e.target.value)}>
              {PROVIDER_TYPES.map(type => <option key={type.value} value={type.value}>{type.label}</option>)}
            </select>
          </Field>
          <Field label="Enabled">
            <Checkbox checked={form.enabled} onChange={checked => setForm({ ...form, enabled: checked })}>Accept traffic</Checkbox>
          </Field>
        </div>

        <Field label="Network">
          <Checkbox checked={form.allowPrivateNetwork} onChange={checked => setForm({ ...form, allowPrivateNetwork: checked })}>Allow private hosts</Checkbox>
        </Field>

        <Field label="Base URL">
          <input
            className={inputClass}
            style={inputStyle}
            value={form.baseUrl}
            placeholder={selectedType.baseUrl || 'https://...'}
            onChange={e => setForm({ ...form, baseUrl: e.target.value })}
          />
        </Field>

        <Field label={form.id ? 'API Key (leave empty to keep current)' : 'API Key'}>
          <input
            className={inputClass}
            style={inputStyle}
            type="password"
            value={form.apiKey}
            onChange={e => setForm({ ...form, apiKey: e.target.value })}
          />
        </Field>

        <div className="rounded-lg border p-4 space-y-3" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
          <div className="text-xs font-semibold uppercase tracking-wide" style={{ color: 'var(--color-text-secondary)' }}>
            Traffic Routing &amp; Billing
          </div>

          <div className="grid grid-cols-2 gap-4">
            <Field label="Routing Pool" hint="Lowercase letters, digits, hyphens (e.g. coding, official)">
              <input
                className={inputClass}
                style={inputStyle}
                value={form.pool}
                placeholder="e.g. coding"
                onChange={e => setForm({ ...form, pool: e.target.value })}
              />
              {form.pool.trim() && !POOL_NAME_REGEX.test(form.pool.trim()) && (
                <span className="block text-xs mt-1" style={{ color: 'var(--color-error)' }}>
                  Must match ^[a-z0-9][a-z0-9-]&#123;0,31&#125;$
                </span>
              )}
            </Field>
            <Field label="Pool Priority" hint="Lower number is tried first inside the pool">
              <input
                className={inputClass}
                style={inputStyle}
                type="number"
                min={0}
                value={form.poolPriority}
                placeholder="e.g. 10"
                onChange={e => setForm({ ...form, poolPriority: e.target.value })}
              />
            </Field>
          </div>

          <div className="grid grid-cols-2 gap-4">
            <Field label="Billing Mode">
              <select
                className={inputClass}
                style={inputStyle}
                value={form.billingMode}
                onChange={e => setForm({ ...form, billingMode: e.target.value })}>
                {BILLING_MODES.map(mode => <option key={mode.value} value={mode.value}>{mode.label}</option>)}
                {form.billingMode && !BILLING_MODES.some(mode => mode.value === form.billingMode) && (
                  <option value={form.billingMode}>{form.billingMode}</option>
                )}
              </select>
            </Field>
            {form.billingMode === 'SUBSCRIPTION' && (
              <Field label="Monthly Fixed Cost (USD)">
                <input
                  className={inputClass}
                  style={inputStyle}
                  type="number"
                  min={0}
                  step="0.01"
                  value={form.monthlyFixedCostUsd}
                  placeholder="e.g. 200"
                  onChange={e => setForm({ ...form, monthlyFixedCostUsd: e.target.value })}
                />
              </Field>
            )}
          </div>

          <Field label="Model Management Mode">
            <select
              className={inputClass}
              style={inputStyle}
              value={form.modelManagementMode}
              onChange={e => setForm({ ...form, modelManagementMode: e.target.value })}>
              {MODEL_MANAGEMENT_MODES.map(mode => <option key={mode.value} value={mode.value}>{mode.label}</option>)}
              {form.modelManagementMode && !MODEL_MANAGEMENT_MODES.some(mode => mode.value === form.modelManagementMode) && (
                <option value={form.modelManagementMode}>{form.modelManagementMode}</option>
              )}
            </select>
          </Field>

          {form.modelManagementMode === 'BINDINGS' && (
            <div className="space-y-2">
              <div className="flex items-center justify-between">
                <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>
                  Model Bindings (modelId → upstreamModel)
                </span>
                <button
                  type="button"
                  onClick={() => setForm({ ...form, modelBindings: [...form.modelBindings, { modelId: '', upstreamModel: '' }] })}
                  className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-xs font-medium cursor-pointer"
                  style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
                  <Plus size={13} />
                  Add binding
                </button>
              </div>
              {form.modelBindings.length === 0 ? (
                <p className="text-xs" style={{ color: 'var(--color-text-tertiary)' }}>
                  No model bindings configured. Add a row to map a gateway model ID to an upstream model name.
                </p>
              ) : (
                <div className="space-y-2">
                  {form.modelBindings.map((row, index) => (
                    <div key={index} className="grid grid-cols-[1fr_1fr_auto] gap-2 items-center">
                      <input
                        aria-label={`Binding model ID ${index + 1}`}
                        className={inputClass}
                        style={inputStyle}
                        placeholder="modelId (e.g. gpt-4o)"
                        value={row.modelId}
                        onChange={e => {
                          const next = form.modelBindings.map((item, idx) => (idx === index ? { ...item, modelId: e.target.value } : item));
                          setForm({ ...form, modelBindings: next });
                        }}
                      />
                      <input
                        aria-label={`Binding upstream model ${index + 1}`}
                        className={inputClass}
                        style={inputStyle}
                        placeholder="upstreamModel (e.g. openai/gpt-4o)"
                        value={row.upstreamModel}
                        onChange={e => {
                          const next = form.modelBindings.map((item, idx) => (idx === index ? { ...item, upstreamModel: e.target.value } : item));
                          setForm({ ...form, modelBindings: next });
                        }}
                      />
                      <IconButton
                        title="Remove binding"
                        onClick={() => setForm({ ...form, modelBindings: form.modelBindings.filter((_, idx) => idx !== index) })}>
                        <Trash2 size={14} />
                      </IconButton>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </div>

        <div className="grid grid-cols-2 gap-4">
          <Field label="Model Prefix">
            <input className={inputClass} style={inputStyle} value={form.modelPrefix} onChange={e => setForm({ ...form, modelPrefix: e.target.value })} />
          </Field>
           <Field label="API Version">
             <input className={inputClass} style={inputStyle} value={form.apiVersion} onChange={e => setForm({ ...form, apiVersion: e.target.value })} />
           </Field>
           <Field label="Media Protocol">
             <select className={inputClass} style={inputStyle} value={form.mediaProtocol} onChange={e => setForm({ ...form, mediaProtocol: e.target.value })}>
               {MEDIA_PROTOCOLS.map(protocol => <option key={protocol.value} value={protocol.value}>{protocol.label}</option>)}
             </select>
           </Field>
            {usesGoogleCloudFields(form.mediaProtocol) && (
              <Field label="Google Credentials">
               <select className={inputClass} style={inputStyle} value={form.mediaAuthType} onChange={e => setForm({ ...form, mediaAuthType: e.target.value })}>
                 {(form.mediaProtocol === 'GOOGLE_SPEECH' ? GOOGLE_AUTH_TYPES : GOOGLE_AUTH_TYPES.slice(1)).map(authType => <option key={authType.value} value={authType.value}>{authType.label}</option>)}
               </select>
             </Field>
           )}
         </div>

         <Field
           label="Decision Protocol"
           hint="Profile for System One decision models. Automatic resolves azure → Azure AI Foundry, openai/openai-compatible → System One, openrouter → OpenRouter Decisions. Leave Automatic when this provider serves both chat and decision models."
         >
           <select className={inputClass} style={inputStyle} value={form.decisionProtocol} onChange={e => setForm({ ...form, decisionProtocol: e.target.value })}>
             {DECISION_PROTOCOLS.map(protocol => <option key={protocol.value} value={protocol.value}>{protocol.label}</option>)}
           </select>
         </Field>

          <Field
            label={form.id ? 'Credit USD Rate (leave empty to keep current)' : 'Credit USD Rate'}
            hint="USD value of one upstream credit, used to price credit-metered media providers (KIE: 1 credit = 0.005)"
          >
            <input
              className={inputClass}
              style={inputStyle}
              type="number"
              min={0}
              step="0.0001"
              value={form.creditUsdRate}
              placeholder="0.005"
              onChange={e => setForm({ ...form, creditUsdRate: e.target.value })}
            />
          </Field>

          {usesGoogleCloudFields(form.mediaProtocol) && (
            <>
              <div className="grid grid-cols-2 gap-4">
                <Field label="GCP Project ID">
                  <input className={inputClass} style={inputStyle} value={form.vertexProjectId} onChange={e => setForm({ ...form, vertexProjectId: e.target.value })} />
                </Field>
                <Field label="GCP Location">
                  <input className={inputClass} style={inputStyle} value={form.vertexLocation} onChange={e => setForm({ ...form, vertexLocation: e.target.value })} />
                </Field>
                {isVertexMediaProtocol(form.mediaProtocol) && (
                  <Field label="GCS Bucket (video understanding)">
                    <input className={inputClass} style={inputStyle} value={form.vertexGcsBucket} placeholder="my-gemini-video-bucket" onChange={e => setForm({ ...form, vertexGcsBucket: e.target.value })} />
                  </Field>
                )}
              </div>
             {form.mediaAuthType === 'GOOGLE_SERVICE_ACCOUNT_JSON' && (
               <Field label={form.hasGoogleCredentials ? 'Service Account JSON (leave empty to keep current)' : 'Service Account JSON'}>
                 <textarea className={`${inputClass} min-h-36 font-mono`} style={inputStyle} value={form.googleCredentialsJson} onChange={e => setForm({ ...form, googleCredentialsJson: e.target.value })} />
               </Field>
             )}
           </>
         )}

          <div className="grid grid-cols-2 gap-4">
            <Field label="Chat Model">
             <input className={inputClass} style={inputStyle} value={form.defaultChatModel} onChange={e => setForm({ ...form, defaultChatModel: e.target.value })} />
           </Field>
           <Field label="Responses Model">
             <input className={inputClass} style={inputStyle} value={form.defaultResponsesModel} onChange={e => setForm({ ...form, defaultResponsesModel: e.target.value })} />
           </Field>
           <Field label="Image Model">
             <input className={inputClass} style={inputStyle} value={form.defaultImageModel} onChange={e => setForm({ ...form, defaultImageModel: e.target.value })} />
           </Field>
           <Field label="Video Model">
             <input className={inputClass} style={inputStyle} value={form.defaultVideoModel} onChange={e => setForm({ ...form, defaultVideoModel: e.target.value })} />
           </Field>
           <Field label="Decision Model">
             <input className={inputClass} style={inputStyle} value={form.defaultDecisionModel} onChange={e => setForm({ ...form, defaultDecisionModel: e.target.value })} placeholder="e.g. Decision-1" />
           </Field>
         </div>

        <div className="grid grid-cols-2 gap-4">
          <Field label="Timeout Seconds">
            <input className={inputClass} style={inputStyle} type="number" min={1} value={form.timeoutSeconds} onChange={e => setForm({ ...form, timeoutSeconds: e.target.value })} />
          </Field>
          <Field label="Connect Timeout">
            <input className={inputClass} style={inputStyle} type="number" min={1} value={form.connectTimeoutSeconds} onChange={e => setForm({ ...form, connectTimeoutSeconds: e.target.value })} />
          </Field>
        </div>

        <Field label="Extra Body JSON">
          <textarea
            className={`${inputClass} min-h-24 font-mono`}
            style={inputStyle}
            value={form.requestExtraBody}
            onChange={e => setForm({ ...form, requestExtraBody: e.target.value })}
          />
        </Field>

        <PanelActions close={close} save={save} saving={saving} disabled={!form.name || !form.type || !form.baseUrl} />
      </div>
    </Panel>
  );
}

function renderModelPanel(props: {
  form: ModelFormState;
  provider?: GatewayProvider;
  providers: GatewayProvider[];
  saving: boolean;
  setForm: (form: ModelFormState) => void;
  toggleEndpoint: (endpoint: string, checked: boolean) => void;
  close: () => void;
  save: () => void;
}) {
  const { form, provider, providers, saving, setForm, toggleEndpoint, close, save } = props;
  const isCreate = !form.id;
  return (
    <Panel title={isCreate ? 'New Model' : 'Edit Model'} close={close}>
      <div className="p-5 space-y-4">
        {isCreate && (
          <Field label="Provider">
            <select
              className={inputClass}
              style={inputStyle}
              value={form.providerId}
              onChange={e => setForm({ ...form, providerId: e.target.value })}>
              <option value="">Select provider</option>
              {providers.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
            </select>
          </Field>
        )}

        <div className="grid grid-cols-2 gap-4">
          <Field label="Alias">
            <input className={inputClass} style={inputStyle} value={form.modelId} onChange={e => setForm({ ...form, modelId: e.target.value })} />
          </Field>
          <Field label="Display Name">
            <input className={inputClass} style={inputStyle} value={form.displayName} onChange={e => setForm({ ...form, displayName: e.target.value })} />
          </Field>
        </div>

        {!isCreate && <ReadOnlyField label="Provider">{provider?.name || form.providerId}</ReadOnlyField>}

        <Field label="Official Model">
          <input
            className={inputClass}
            style={inputStyle}
            value={form.upstreamModel}
            onChange={e => setForm({ ...form, upstreamModel: e.target.value })}
            placeholder="e.g. gpt-4o"
          />
        </Field>

        <div className="grid grid-cols-2 gap-4">
          <Field label="Enabled">
            <Checkbox checked={form.enabled} onChange={checked => setForm({ ...form, enabled: checked })}>Accept traffic</Checkbox>
            <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
              Disabled models stop routing and disappear from every agent-facing list — the model dropdowns and the generate_image / generate_video model lists.
            </p>
          </Field>
          <Field label="Priority">
            <input className={inputClass} style={inputStyle} type="number" min={0} value={form.priority} onChange={e => setForm({ ...form, priority: e.target.value })} />
          </Field>
        </div>

        <Field label="Context Window" hint="Input-token budget the agent uses to size context compression. Discovery fills it when the provider reports one; set it manually for a model the provider does not describe (e.g. 1000000 for a 1M-token context). Leave empty to fall back to the built-in catalog.">
          <input
            className={inputClass}
            style={inputStyle}
            type="number"
            min={1}
            step={1}
            placeholder="e.g. 1000000"
            value={form.contextWindow}
            onChange={e => setForm({ ...form, contextWindow: e.target.value })}
          />
        </Field>

        <Field label="Failover Models" hint="Gateway model aliases tried in this order when this model fails before producing output (network error, timeout, 5xx/429). Leave empty to disable failover. A model used as the default for agents should list at least one fallback.">
          <input
            className={inputClass}
            style={inputStyle}
            value={form.fallbackModelIds}
            onChange={e => setForm({ ...form, fallbackModelIds: e.target.value })}
            placeholder="e.g. gpt-6.1-sol, gemini-3.8-pro"
          />
        </Field>

        <Field label="Anthropic fallback" hint="Route /v1/messages requests whose model id is not registered here, e.g. Claude Code's claude-* names. Only one model can carry this flag.">
          <Checkbox checked={form.messagesFallback} onChange={checked => setForm({ ...form, messagesFallback: checked })}>
            Use this model for unregistered messages models
          </Checkbox>
        </Field>

        <Field label="Endpoints" hint="A decision model must be registered with the Decision endpoint only — chat endpoints send chat-shaped requests and cannot serve System One.">
          <div className="grid grid-cols-2 gap-2">
            {ENDPOINT_TYPES.map(endpoint => (
              <Checkbox
                key={endpoint.value}
                checked={form.endpointTypes.includes(endpoint.value)}
                onChange={checked => toggleEndpoint(endpoint.value, checked)}>
                {endpoint.label}
              </Checkbox>
            ))}
          </div>
        </Field>

        <div className="grid grid-cols-2 gap-4">
          <Field label="Input modalities">
            <div className="flex flex-col gap-2">
              <ModalityDeclarationSelect label="Image input (vision)" value={form.supportsVision}
                onChange={value => setForm({ ...form, supportsVision: value })} />
              <ModalityDeclarationSelect label="File / PDF input" value={form.supportsFile}
                onChange={value => setForm({ ...form, supportsFile: value })} />
              <Checkbox checked={form.supportsVideo} onChange={checked => setForm({ ...form, supportsVideo: checked })}>Supports video</Checkbox>
            </div>
          </Field>
          <Field label="Video limits">
            <div className="grid grid-cols-2 gap-2">
              <input className={inputClass} style={inputStyle} type="number" min={1} placeholder="Max bytes" value={form.maxVideoBytes} onChange={e => setForm({ ...form, maxVideoBytes: e.target.value })} />
              <input className={inputClass} style={inputStyle} type="number" min={1} placeholder="Max seconds" value={form.maxVideoSeconds} onChange={e => setForm({ ...form, maxVideoSeconds: e.target.value })} />
            </div>
          </Field>
        </div>

        <Field label="Reference capabilities" hint="Leave blank to use the built-in model-family defaults. Drives reference trimming and how @name mentions are rendered into the model's own token syntax.">
          <div className="grid grid-cols-4 gap-2">
            <input className={inputClass} style={inputStyle} type="number" min={0} placeholder="Max images" value={form.maxImageReferences} onChange={e => setForm({ ...form, maxImageReferences: e.target.value })} />
            <input className={inputClass} style={inputStyle} type="number" min={0} placeholder="Max videos" value={form.maxVideoReferences} onChange={e => setForm({ ...form, maxVideoReferences: e.target.value })} />
            <input className={inputClass} style={inputStyle} type="number" min={0} placeholder="Max audios" value={form.maxAudioReferences} onChange={e => setForm({ ...form, maxAudioReferences: e.target.value })} />
            <input className={inputClass} style={inputStyle} type="number" min={0} placeholder="Max mixed" value={form.maxMixedReferences} onChange={e => setForm({ ...form, maxMixedReferences: e.target.value })} />
          </div>
          <div className="grid grid-cols-2 gap-2 mt-2">
            <select className={inputClass} style={inputStyle} value={form.addressingSyntax} onChange={e => setForm({ ...form, addressingSyntax: e.target.value })}>
              <option value="">Addressing: family default</option>
              <option value="AT_TOKEN">AT_TOKEN (@Image1)</option>
              <option value="BRACKET">BRACKET ([Image1])</option>
              <option value="ANGLE_SUBJECT">ANGLE_SUBJECT (&lt;Picture 1&gt;)</option>
              <option value="REF_TAG">REF_TAG (&lt;IMAGE_REF_0&gt;, zero-based)</option>
              <option value="NONE">NONE (no addressing syntax)</option>
            </select>
            <select className={inputClass} style={inputStyle} value={form.acceptsAudioReference} onChange={e => setForm({ ...form, acceptsAudioReference: e.target.value })}>
              <option value="">Audio references: family default</option>
              <option value="true">Accepts audio references</option>
              <option value="false">No audio references</option>
            </select>
          </div>
        </Field>

        <Field label="Video render facts" hint="Read by the short-drama pipeline (drama_studio_status). A video model with max images 0 is never offered for shot rendering, because no character sheet could be attached.">
          <div className="grid grid-cols-2 gap-2">
            <select className={inputClass} style={inputStyle} value={form.nativeAudio} onChange={e => setForm({ ...form, nativeAudio: e.target.value })}>
              <option value="">Native audio: unknown</option>
              <option value="true">Emits its own audio track</option>
              <option value="false">Silent output (TTS route)</option>
            </select>
            <input className={inputClass} style={inputStyle} type="number" min={0} step="0.5" placeholder="Max output duration (sec)"
              value={form.maxOutputDurationSec} onChange={e => setForm({ ...form, maxOutputDurationSec: e.target.value })} />
          </div>
        </Field>

        <Field label="Reasoning Efforts">
          <input
            className={inputClass}
            style={inputStyle}
            value={form.reasoningEfforts}
            onChange={e => setForm({ ...form, reasoningEfforts: e.target.value })}
            placeholder="e.g. low, medium, high, xhigh"
          />
          <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
            reasoning_effort values this model accepts. The agent's thinking effort is mapped to the closest level here; leave empty to never send the parameter.
          </p>
          <ReasoningEffortMappingPreview values={form.reasoningEfforts.split(',').map(v => v.trim().toLowerCase()).filter(Boolean)} />
          <div className="mt-2">
            <ModalityDeclarationSelect label="Reasoning effort parameter" value={form.supportsReasoningEffort}
              onChange={value => setForm({ ...form, supportsReasoningEffort: value })} />
            <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
              Set "Not supported" (e.g. Azure gpt-5.x chat deployments) to strip the reasoning_effort field before forwarding.
            </p>
          </div>
        </Field>

        <Field label="Response Format">
          <select
            className={inputClass}
            style={inputStyle}
            value={form.responseFormat}
            onChange={e => setForm({ ...form, responseFormat: e.target.value })}>
            <option value="">JSON Schema (structured output)</option>
            <option value="json_object">JSON Object (JSON mode only)</option>
          </select>
          <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
            JSON-mode models (e.g. DeepSeek) cannot validate a response schema; the schema is injected into the prompt instead. Leave as JSON Schema for OpenAI-style structured outputs.
          </p>
        </Field>

        <Field label="Temperature">
          <input
            className={inputClass}
            style={inputStyle}
            type="number"
            min={0}
            max={2}
            step="0.1"
            placeholder="pass through"
            value={form.temperature}
            onChange={e => setForm({ ...form, temperature: e.target.value })}
          />
          <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
            Temperature forced onto every request to this model, replacing whatever the caller sent. Some deployments accept only the default value (Azure gpt-5/gpt-6 need 1). Leave empty to pass the request temperature through.
          </p>
        </Field>

        <div className="grid grid-cols-2 gap-4">
          <ReadOnlyField label="Capabilities">
            {formatCapabilities({
              supportsStream: form.supportsStream,
              supportsTools: form.supportsTools,
              supportsVision: form.supportsVision === 'true',
              supportsVideo: form.supportsVideo,
              supportsFile: form.supportsFile === 'true',
              contextWindow: optionalDisplayNumber(form.contextWindow),
            })}
          </ReadOnlyField>
          <Field label="Pricing (USD per 1M tokens)">
            <div className="grid grid-cols-2 gap-2">
              <input
                className={inputClass}
                style={inputStyle}
                value={form.inputPricePer1MTokens}
                onChange={e => setForm({ ...form, inputPricePer1MTokens: e.target.value })}
                placeholder="input (uncached)"
              />
              <input
                className={inputClass}
                style={inputStyle}
                value={form.outputPricePer1MTokens}
                onChange={e => setForm({ ...form, outputPricePer1MTokens: e.target.value })}
                placeholder="output"
              />
              <input
                className={inputClass}
                style={inputStyle}
                value={form.cacheReadInputPricePer1MTokens}
                onChange={e => setForm({ ...form, cacheReadInputPricePer1MTokens: e.target.value })}
                placeholder="cached input"
              />
              <input
                className={inputClass}
                style={inputStyle}
                value={form.peakPriceMultiplier}
                onChange={e => setForm({ ...form, peakPriceMultiplier: e.target.value })}
                placeholder="peak multiplier"
              />
            </div>
            <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
              Peak hours (Beijing 9:00-12:00, 14:00-18:00) multiply all prices by the peak multiplier, e.g. 2 for DeepSeek; empty = flat pricing. Cached input price optional; empty = cached input billed at the input price.
            </p>
          </Field>
          <Field label="Media pricing (USD)">
            <div className="grid grid-cols-2 gap-2">
              <input
                className={inputClass}
                style={inputStyle}
                value={form.imagePricePerImage}
                onChange={e => setForm({ ...form, imagePricePerImage: e.target.value })}
                placeholder="per image"
              />
              <input
                className={inputClass}
                style={inputStyle}
                value={form.videoPricePerSecond}
                onChange={e => setForm({ ...form, videoPricePerSecond: e.target.value })}
                placeholder="per video second"
              />
            </div>
            <p className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>
              Used to settle image/video generation cost (cost_source=gateway_model). Empty = fall back to upstream-reported cost, then the built-in model catalog; jobs with none of these are recorded as unpriced.
            </p>
          </Field>
        </div>

        <PanelActions close={close} save={save} saving={saving} disabled={!form.modelId || !form.providerId || !form.upstreamModel} />
      </div>
    </Panel>
  );
}

function renderProviderModelsPanel(props: {
  provider: GatewayProvider;
  models: GatewayModel[];
  sync: (providerId: string) => void;
  addModel: (providerId: string) => void;
  editModel: (model: GatewayModel) => void;
  close: () => void;
}) {
  const { provider, models, sync, addModel, editModel, close } = props;
  const bindings = Object.entries(provider.modelBindings || {});
  return (
    <Panel title={`Models · ${provider.name}`} close={close}>
      <div className="p-5 space-y-4">
        <div className="rounded-lg border p-3 text-xs space-y-1" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text-secondary)' }}>
          <div><span className="font-mono">{provider.type}</span> · <span className="font-mono">{provider.baseUrl}</span></div>
          <div>
            {models.length} configured model{models.length === 1 ? '' : 's'}
            {provider.modelManagementMode === 'BINDINGS' && ` · ${bindings.length} binding${bindings.length === 1 ? '' : 's'}`}
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            onClick={() => sync(provider.id)}
            className="inline-flex items-center gap-2 h-9 px-3 rounded-lg text-sm font-medium cursor-pointer"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
            <RefreshCw size={15} />
            Sync from upstream
          </button>
          <button
            onClick={() => addModel(provider.id)}
            className="inline-flex items-center gap-2 h-9 px-3 rounded-lg text-sm font-medium cursor-pointer"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
            <Plus size={15} />
            Add model
          </button>
        </div>

        <div className="rounded-lg border overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
          <table className="w-full text-sm">
            <thead style={{ background: 'var(--color-bg-secondary)' }}>
              <tr className="text-left" style={{ color: 'var(--color-text-secondary)' }}>
                <th className="px-3 py-2 font-medium">Alias</th>
                <th className="px-3 py-2 font-medium">Official Model</th>
                <th className="px-3 py-2 font-medium">Endpoints</th>
                <th className="px-3 py-2 font-medium">Status</th>
                <th className="px-3 py-2 font-medium text-right">Actions</th>
              </tr>
            </thead>
            <tbody>
              {models.length === 0 ? (
                <EmptyRow colSpan={5}>No models configured under this provider</EmptyRow>
              ) : models.map(model => (
                <tr key={model.id} className="border-t" style={{ borderColor: 'var(--color-border)', opacity: model.enabled === false ? 0.55 : 1 }}>
                  <td className="px-3 py-2">
                    <div className="font-mono font-medium">{model.modelId}</div>
                    {model.displayName && <div className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>{model.displayName}</div>}
                  </td>
                  <td className="px-3 py-2 font-mono text-xs">{model.upstreamModel}</td>
                  <td className="px-3 py-2">{(model.endpointTypes || []).map(labelEndpoint).join(', ') || '-'}</td>
                  <td className="px-3 py-2 text-xs">
                    {model.enabled === false
                      ? <span style={{ color: 'var(--color-warning)' }}>disabled</span>
                      : <span style={{ color: 'var(--color-success)' }}>enabled</span>}
                  </td>
                  <td className="px-3 py-2">
                    <div className="flex items-center justify-end">
                      <IconButton title="Edit" onClick={() => editModel(model)}>
                        <Pencil size={15} />
                      </IconButton>
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        {provider.modelManagementMode === 'BINDINGS' && bindings.length > 0 && (
          <div className="text-xs space-y-1" style={{ color: 'var(--color-text-secondary)' }}>
            <div className="font-medium" style={{ color: 'var(--color-text)' }}>Model bindings</div>
            {bindings.map(([modelId, upstreamModel]) => (
              <div key={modelId} className="font-mono">{modelId} → {upstreamModel}</div>
            ))}
          </div>
        )}

        <div className="flex justify-end pt-2">
          <button
            onClick={close}
            className="px-4 py-2 rounded-lg text-sm font-medium cursor-pointer"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
            Close
          </button>
        </div>
      </div>
    </Panel>
  );
}

function renderDiscoverModelsPanel(props: {
  providers: GatewayProvider[];
  providerId: string;
  models: GatewayDiscoveredModel[];
  selectedModels: Set<string>;
  discovering: boolean;
  saving: boolean;
  changeProvider: (providerId: string) => void;
  discover: (providerId?: string) => void;
  toggleModel: (modelId: string, checked: boolean) => void;
  toggleSelectAll: () => void;
  close: () => void;
  importModels: () => void;
}) {
  const { providers, providerId, models, selectedModels, discovering, saving, changeProvider, discover, toggleModel, toggleSelectAll, close, importModels } = props;
  const nonImportedCount = models.filter(model => !model.imported).length;
  const allSelected = nonImportedCount > 0 && selectedModels.size === nonImportedCount;
  return (
    <Panel title="Sync Models" close={close}>
      <div className="p-5 space-y-4">
        <div className="grid grid-cols-[1fr_auto] gap-2">
          <Field label="Provider">
            <select className={inputClass} style={inputStyle} value={providerId} onChange={e => changeProvider(e.target.value)}>
              <option value="">Select provider</option>
              {providers.map(provider => <option key={provider.id} value={provider.id}>{provider.name}</option>)}
            </select>
          </Field>
          <div className="pt-5">
            <button
              onClick={() => discover(providerId)}
              disabled={!providerId || discovering}
              className="inline-flex items-center gap-2 h-10 px-3 rounded-lg text-sm font-medium cursor-pointer disabled:opacity-50"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
              <RefreshCw size={16} className={discovering ? 'animate-spin' : ''} />
              Sync
            </button>
          </div>
        </div>

        {models.length > 0 && (
          <div className="flex items-center justify-between">
            <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              {models.length} model{models.length === 1 ? '' : 's'} found · {selectedModels.size} selected
            </span>
            <button
              onClick={toggleSelectAll}
              disabled={nonImportedCount === 0}
              className="text-xs font-medium cursor-pointer disabled:opacity-50"
              style={{ color: 'var(--color-primary)' }}>
              {allSelected ? 'Deselect All' : 'Select All'}
            </button>
          </div>
        )}
        <div className="rounded-lg border overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
          <table className="w-full text-sm">
            <thead style={{ background: 'var(--color-bg-secondary)' }}>
              <tr className="text-left" style={{ color: 'var(--color-text-secondary)' }}>
                <th className="px-3 py-2 font-medium w-10"></th>
                <th className="px-3 py-2 font-medium">Official Model</th>
                <th className="px-3 py-2 font-medium">Endpoints</th>
                <th className="px-3 py-2 font-medium">Metadata</th>
              </tr>
            </thead>
            <tbody>
              {discovering ? (
                <EmptyRow colSpan={4}>Syncing models...</EmptyRow>
              ) : models.length === 0 ? (
                <EmptyRow colSpan={4}>No provider models synced</EmptyRow>
              ) : models.map(model => (
                <tr key={model.id} className="border-t" style={{ borderColor: 'var(--color-border)' }}>
                  <td className="px-3 py-2">
                    <input
                      type="checkbox"
                      checked={selectedModels.has(model.id)}
                      onChange={e => toggleModel(model.id, e.target.checked)}
                    />
                  </td>
                  <td className="px-3 py-2">
                    <div className="font-mono font-medium">{model.id}</div>
                    <div className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                      {model.imported ? 'already imported' : model.displayName || 'alias defaults to official ID'}
                    </div>
                  </td>
                  <td className="px-3 py-2">{(model.endpointTypes || []).map(labelEndpoint).join(', ') || '-'}</td>
                  <td className="px-3 py-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                    {formatCapabilities(model)}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        <PanelActions close={close} save={importModels} saving={saving} disabled={!providerId || selectedModels.size === 0} saveLabel="Import" />
      </div>
    </Panel>
  );
}

function Panel({ title, close, children }: { title: string; close: () => void; children: ReactNode }) {
  return (
    <div className="fixed inset-0 z-40 flex justify-end" style={{ background: 'rgba(0,0,0,0.28)' }}>
      <div className="h-full w-full max-w-xl overflow-auto border-l" style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
        <div className="sticky top-0 z-10 flex items-center justify-between px-5 py-4 border-b" style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
          <div className="flex items-center gap-2">
            <PlugZap size={18} style={{ color: 'var(--color-primary)' }} />
            <h3 className="font-semibold">{title}</h3>
          </div>
          <button className="p-2 rounded-lg cursor-pointer" onClick={close} title="Close">
            <X size={18} />
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}

function PanelActions({ close, save, saving, disabled, saveLabel = 'Save' }: { close: () => void; save: () => void; saving: boolean; disabled: boolean; saveLabel?: string }) {
  return (
    <div className="flex justify-end gap-2 pt-2">
      <button
        onClick={close}
        className="px-4 py-2 rounded-lg text-sm font-medium cursor-pointer"
        style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
        Cancel
      </button>
      <button
        onClick={save}
        disabled={saving || disabled}
        className="inline-flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
        style={{ background: 'var(--color-primary)' }}>
        <Save size={16} />
        {saving ? 'Saving...' : saveLabel}
      </button>
    </div>
  );
}

function IconButton({ title, onClick, disabled, children }: { title: string; onClick: () => void; disabled?: boolean; children: ReactNode }) {
  return (
    <button
      title={title}
      onClick={onClick}
      disabled={disabled}
      className="p-2 rounded-lg cursor-pointer disabled:opacity-50"
      style={{ color: 'var(--color-text-secondary)' }}>
      {children}
    </button>
  );
}

function Checkbox({ checked, onChange, children }: { checked: boolean; onChange: (checked: boolean) => void; children: ReactNode }) {
  return (
    <label className="h-10 flex items-center gap-2 px-3 rounded-lg" style={{ background: 'var(--color-bg-tertiary)' }}>
      <input type="checkbox" checked={checked} onChange={e => onChange(e.target.checked)} />
      <span className="text-sm">{children}</span>
    </label>
  );
}

function EmptyRow({ colSpan, children }: { colSpan: number; children: ReactNode }) {
  return (
    <tr>
      <td colSpan={colSpan} className="px-4 py-10 text-center" style={{ color: 'var(--color-text-secondary)' }}>
        {children}
      </td>
    </tr>
  );
}

function Field({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return (
    <label className="block">
      <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>{label}</span>
      {hint && <span className="block text-xs mb-1" style={{ color: 'var(--color-text-tertiary)' }}>{hint}</span>}
      {children}
    </label>
  );
}

// mirrors the backend mapping in GatewayLLMProvider: internal levels (none/low/high/max)
// are mapped to the closest level the model declares in reasoningEfforts
const EFFORT_ORDER = ['minimal', 'low', 'medium', 'high', 'xhigh', 'max'];

function effortRank(value: string): number {
  const index = EFFORT_ORDER.indexOf(value);
  return index < 0 ? EFFORT_ORDER.length : index;
}

function resolveMappedEffort(effort: string, supported: string[]): string | null {
  if (!supported.length) return null;
  const ranked = supported.filter(v => v && v.toLowerCase() !== 'none').sort((a, b) => effortRank(a) - effortRank(b));
  // a none-only declaration sends an explicit none, matching GatewayLLMProvider.resolveReasoningEffort
  if (!ranked.length) return 'none';
  if (effort === 'none') return null;
  if (effort === 'max') return ranked[ranked.length - 1];
  const target = effortRank(effort);
  return ranked.find(v => effortRank(v) >= target) ?? ranked[ranked.length - 1];
}

function ReasoningEffortMappingPreview({ values }: { values: string[] }) {
  const rows = [
    { level: 'none', value: resolveMappedEffort('none', values) },
    { level: 'low', value: resolveMappedEffort('low', values) },
    { level: 'high', value: resolveMappedEffort('high', values) },
    { level: 'max', value: resolveMappedEffort('max', values) },
  ] as { level: string; value: string | null }[];
  return (
    <div className="mt-2 space-y-1 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
      {rows.map(row => (
        <div key={row.level} className="flex items-center gap-2">
          <span className="font-medium w-10" style={{ color: 'var(--color-text)' }}>{row.level}</span>
          <span>→</span>
          <span>{row.value ?? 'not sent'}</span>
        </div>
      ))}
    </div>
  );
}

function ReadOnlyField({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div>
      <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>{label}</span>
      <div className="min-h-10 flex items-center px-3 py-2 rounded-lg text-sm border" style={inputStyle}>
        {children || '-'}
      </div>
    </div>
  );
}

function isVertexMediaProtocol(protocol: string) {
  return protocol === 'VERTEX_GEMINI_GENERATE_CONTENT' || protocol === 'VERTEX_GEMINI_INTERACTIONS';
}

function usesGoogleCloudFields(protocol: string) {
  return isVertexMediaProtocol(protocol) || protocol === 'GOOGLE_SPEECH';
}

function providerDisplayName(model: GatewayModel, providerById: Map<string, GatewayProvider>) {
  return model.providerName || providerById.get(model.providerId)?.name || model.providerId || '';
}

function SortableHeader({ label, field, sort, onSort }: {
  label: string;
  field: ModelSortField;
  sort: ModelSort;
  onSort: (field: ModelSortField) => void;
}) {
  const direction = sort === `${field}_asc` ? 'asc' : sort === `${field}_desc` ? 'desc' : null;
  const next = direction === 'asc' ? 'descending' : direction === 'desc' ? 'server order' : 'ascending';
  return (
    <th
      className="px-3 py-3 font-medium"
      aria-sort={direction === 'asc' ? 'ascending' : direction === 'desc' ? 'descending' : 'none'}>
      <button
        type="button"
        className="inline-flex items-center gap-1 cursor-pointer text-inherit"
        title={`Sort by ${label.toLowerCase()} — next: ${next}`}
        onClick={() => onSort(field)}>
        {label}
        {direction === 'asc'
          ? <ChevronUp size={13} />
          : direction === 'desc'
            ? <ChevronDown size={13} />
            : <ArrowUpDown size={13} style={{ opacity: 0.35 }} />}
      </button>
    </th>
  );
}

function sortGatewayModels(models: GatewayModel[], sort: ModelSort, providerById: Map<string, GatewayProvider>): GatewayModel[] {
  if (sort === 'default') return models;
  const direction = sort.endsWith('_desc') ? -1 : 1;
  const field = sort.slice(0, sort.lastIndexOf('_')) as ModelSortField;
  const sortKey = field === 'provider'
    ? (model: GatewayModel) => providerDisplayName(model, providerById)
    : field === 'alias'
      ? (model: GatewayModel) => model.modelId || ''
      : (model: GatewayModel) => model.upstreamModel || '';
  return [...models].sort((a, b) => {
    const compared = sortKey(a).localeCompare(sortKey(b), undefined, { sensitivity: 'base', numeric: true });
    return compared !== 0 ? compared * direction : a.modelId.localeCompare(b.modelId);
  });
}

function labelEndpoint(value: string) {
  return ENDPOINT_TYPES.find(endpoint => endpoint.value === value)?.label || value;
}

function optionalNumber(value: string, label: string) {
  const trimmed = value.trim();
  if (!trimmed) return null;
  const number = Number(trimmed);
  if (!Number.isFinite(number)) throw new Error(`${label} must be a number`);
  return number;
}

function optionalDisplayNumber(value: string) {
  const trimmed = value.trim();
  if (!trimmed) return null;
  const number = Number(trimmed);
  return Number.isFinite(number) ? number : null;
}

function ModalityDeclarationSelect({ label, value, onChange }: { label: string; value: string; onChange: (value: string) => void }) {
  return (
    <label className="flex items-center gap-2 text-sm">
      <select className={inputClass + ' !w-44 !h-8 py-0'} style={inputStyle} value={value} onChange={e => onChange(e.target.value)}>
        <option value="">Unknown (auto)</option>
        <option value="true">Supported</option>
        <option value="false">Not supported</option>
      </select>
      <span>{label}</span>
    </label>
  );
}

function formatCapabilities(model: {
  supportsStream?: boolean | null;
  supportsTools?: boolean | null;
  supportsVision?: boolean | null;
  supportsVideo?: boolean | null;
  supportsFile?: boolean | null;
  contextWindow?: number | null;
}) {
  return [
    model.supportsStream ? 'stream' : null,
    model.supportsTools ? 'tools' : null,
    model.supportsVision ? 'vision' : null,
    model.supportsVideo ? 'video' : null,
    model.supportsFile ? 'file' : null,
    model.contextWindow ? `${model.contextWindow} ctx` : null,
  ].filter(Boolean).join(', ') || '-';
}

const inputClass = 'w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none';
const inputStyle = {
  background: 'var(--color-bg-tertiary)',
  borderColor: 'var(--color-border)',
  color: 'var(--color-text)',
};
