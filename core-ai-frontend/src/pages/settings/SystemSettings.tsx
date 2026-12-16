import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Box, CheckCircle2, ChevronDown, CircleAlert, Cpu, Database, Gauge, Image as ImageIcon, Monitor, PlugZap, Radio, RefreshCw, Save, Settings, Sparkles } from 'lucide-react';
import { api, type GatewayModel, type SystemSettings as SystemSettingsData } from '../../api/client';
import { Navigate, useSearchParams } from 'react-router-dom';
import { useAuth } from '../../api/auth';
import { getSystemSettingsAccess } from '../../api/permissions';
import { isChatModel } from '../agents/modelOptions';
import KafkaPanel from './KafkaPanel';
import RuntimePanel from './RuntimePanel';
import SnapshotRetentionSettings from './SnapshotRetentionSettings';

type TabKey = 'llm' | 'media' | 'storage' | 'sandbox' | 'skills' | 'desktop' | 'runtime' | 'kafka' | 'integrations';

const TABS: { key: TabKey; label: string; icon: ReactNode }[] = [
  { key: 'llm', label: 'LLM Models', icon: <Cpu size={14} /> },
  { key: 'media', label: 'Media & Tools', icon: <ImageIcon size={14} /> },
  { key: 'storage', label: 'Storage', icon: <Database size={14} /> },
  { key: 'sandbox', label: 'Sandbox', icon: <Box size={14} /> },
  { key: 'skills', label: 'Skills', icon: <Sparkles size={14} /> },
  { key: 'desktop', label: 'Desktop', icon: <Monitor size={14} /> },
  { key: 'runtime', label: 'Runtime', icon: <Gauge size={14} /> },
  { key: 'kafka', label: 'Kafka', icon: <Radio size={14} /> },
  { key: 'integrations', label: 'Integrations', icon: <PlugZap size={14} /> },
];

function megabytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return '';
  return String(Math.round(bytes / (1024 * 1024)));
}

export default function SystemSettings() {
  const { user } = useAuth();
  const { canManageSystem, canManageSnapshots } = getSystemSettingsAccess(user);
  if (!canManageSystem && !canManageSnapshots) return <Navigate to="/for-you" replace />;
  return <SystemSettingsContent key={canManageSystem ? 'admin' : 'scoped'} canManageSystem={canManageSystem} canManageSnapshots={canManageSnapshots} />;
}

function SystemSettingsContent({ canManageSystem, canManageSnapshots }: { canManageSystem: boolean; canManageSnapshots: boolean }) {
  const [searchParams, setSearchParams] = useSearchParams();
  const requestedTab = searchParams.get('tab');
  const activeTab: TabKey = canManageSystem
    ? TABS.find(tab => tab.key === requestedTab)?.key ?? 'llm'
    : 'sandbox';
  const visibleTabs = canManageSystem ? TABS : TABS.filter(tab => tab.key === 'sandbox');
  const [settings, setSettings] = useState<SystemSettingsData | null>(null);
  const [models, setModels] = useState<GatewayModel[]>([]);
  const [memoryExtractionModel, setMemoryExtractionModel] = useState('');
  const [llmModel, setLlmModel] = useState('');
  const [captionImageModel, setCaptionImageModel] = useState('');
  const [summarizePdfModel, setSummarizePdfModel] = useState('');
  const [imageGenerationModel, setImageGenerationModel] = useState('');
  const [videoGenerationModel, setVideoGenerationModel] = useState('');
  const [videoUnderstandingModel, setVideoUnderstandingModel] = useState('');
  const [speechTranscriptionModel, setSpeechTranscriptionModel] = useState('');
  const [speechSynthesisModel, setSpeechSynthesisModel] = useState('');
  const [storageProvider, setStorageProvider] = useState('');
  const [azureBlobArtifactContainer, setAzureBlobArtifactContainer] = useState('');
  const [azureBlobPublicArtifactContainer, setAzureBlobPublicArtifactContainer] = useState('');
  const [azureBlobAccountName, setAzureBlobAccountName] = useState('');
  const [azureBlobAccountKey, setAzureBlobAccountKey] = useState('');
  const [azureBlobMultimodalContainer, setAzureBlobMultimodalContainer] = useState('');
  const [azureBlobPublicBaseUrl, setAzureBlobPublicBaseUrl] = useState('');
  const [azureBlobCdnBaseUrl, setAzureBlobCdnBaseUrl] = useState('');
  const [azureSpeechKey, setAzureSpeechKey] = useState('');
  const [azureSpeechRegion, setAzureSpeechRegion] = useState('');
  const [azureSpeechEndpoint, setAzureSpeechEndpoint] = useState('');
  const [githubAppId, setGithubAppId] = useState('');
  const [githubAppInstallationId, setGithubAppInstallationId] = useState('');
  const [githubAppPrivateKey, setGithubAppPrivateKey] = useState('');
  const [sandboxSnapshotEnabled, setSandboxSnapshotEnabled] = useState(false);
  const [sandboxAttachmentMaxMb, setSandboxAttachmentMaxMb] = useState('');
  const [skillRepoSyncEnabled, setSkillRepoSyncEnabled] = useState(true);
  const [skillRepoSyncIntervalMinutes, setSkillRepoSyncIntervalMinutes] = useState('30');
  const [desktopMode, setDesktopMode] = useState('inherit');
  const [desktopAgents, setDesktopAgents] = useState('');
  const [decisionMultimodalEnabled, setDecisionMultimodalEnabled] = useState(false);
  const [decisionAllowedUriHosts, setDecisionAllowedUriHosts] = useState('');
  const [decisionAuditFullMediaPath, setDecisionAuditFullMediaPath] = useState(false);
  const [traceArchiveIntervalMinutes, setTraceArchiveIntervalMinutes] = useState('1440');
  const [loading, setLoading] = useState(canManageSystem);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');
  const savedTimer = useRef<number | null>(null);

  const chatModels = useMemo(
    () => models.filter(model => model.enabled !== false && isChatModel(model)),
    [models],
  );

  // mirrors the server resolution for agents without a model: the model set here, then the gateway
  // default (⭐, or the first by priority when none is starred), then the agent.properties fallback
  const gatewayDefaultModel = useMemo(() => {
    const starred = chatModels.find(model => model.isDefault);
    if (starred) return starred.modelId;
    const sorted = [...chatModels].sort((a, b) => (a.priority ?? 100) - (b.priority ?? 100) || a.modelId.localeCompare(b.modelId));
    return sorted[0]?.modelId || '';
  }, [chatModels]);

  const imageGenerationModels = useMemo(
    () => models.filter(model => model.enabled !== false
        && ((model.endpointTypes || []).includes('image.generations') || (model.endpointTypes || []).includes('image.edits'))),
    [models],
  );

  const videoGenerationModels = useMemo(
    () => models.filter(model => model.enabled !== false && (model.endpointTypes || []).includes('video.generations')),
    [models],
  );

  const speechTranscriptionModels = useMemo(
    () => models.filter(model => model.enabled !== false && (model.endpointTypes || []).includes('audio.transcriptions')),
    [models],
  );

  const speechSynthesisModels = useMemo(
    () => models.filter(model => model.enabled !== false && (model.endpointTypes || []).includes('audio.speech')),
    [models],
  );

  const speechModelOptions = useMemo(() => {
    const azureReady = settings?.has_azure_speech_key && settings?.azure_speech_region;
    return (list: GatewayModel[]): GatewayModel[] => {
      if (!azureReady || list.some(model => model.modelId === 'azure-speech')) return list;
      return [...list, { id: 'azure-speech', modelId: 'azure-speech', displayName: 'Azure Speech', providerId: '', upstreamModel: '', enabled: true }];
    };
  }, [settings?.has_azure_speech_key, settings?.azure_speech_region]);

  // caption and video understanding run on chat models that must accept image/video input;
  // keep unknown capability models (null = auto) and exclude explicitly unsupported ones
  const captionModels = useMemo(() => chatModels.filter(model => model.supportsVision !== false), [chatModels]);
  const videoUnderstandingModels = useMemo(() => chatModels.filter(model => model.supportsVideo !== false), [chatModels]);

  const effectiveModel = memoryExtractionModel || settings?.default_memory_extraction_model || '';

  const load = async () => {
    if (!canManageSystem) return;
    setLoading(true);
    setError('');
    setMessage('');
    try {
      const [settingsResponse, modelsResponse] = await Promise.all([
        api.systemSettings.get(),
        api.gateway.listModels(),
      ]);
      setSettings(settingsResponse);
      setModels(modelsResponse.models || []);
      setMemoryExtractionModel(settingsResponse.memory_extraction_model || '');
      setLlmModel(settingsResponse.llm_model || '');
      setCaptionImageModel(settingsResponse.caption_image_model || '');
      setSummarizePdfModel(settingsResponse.summarize_pdf_model || '');
      setImageGenerationModel(settingsResponse.image_generation_model || '');
      setVideoGenerationModel(settingsResponse.video_generation_model || '');
      setVideoUnderstandingModel(settingsResponse.video_understanding_model || '');
      setSpeechTranscriptionModel(settingsResponse.speech_transcription_model || '');
      setSpeechSynthesisModel(settingsResponse.speech_synthesis_model || '');
      setStorageProvider(settingsResponse.storage_provider || '');
      setAzureBlobArtifactContainer(settingsResponse.azure_blob_artifact_container || '');
      setAzureBlobPublicArtifactContainer(settingsResponse.azure_blob_public_artifact_container || '');
      setAzureBlobAccountName(settingsResponse.azure_blob_account_name || '');
      setAzureBlobAccountKey('');
      setAzureBlobMultimodalContainer(settingsResponse.azure_blob_multimodal_container || '');
      setAzureBlobPublicBaseUrl(settingsResponse.azure_blob_public_base_url || '');
      setAzureBlobCdnBaseUrl(settingsResponse.azure_blob_cdn_base_url || '');
      setAzureSpeechKey('');
      setAzureSpeechRegion(settingsResponse.azure_speech_region || '');
      setAzureSpeechEndpoint(settingsResponse.azure_speech_endpoint || '');
      setGithubAppId(settingsResponse.github_app_id || '');
      setGithubAppInstallationId(settingsResponse.github_app_installation_id || '');
      setDesktopMode(settingsResponse.desktop_direct_conversation_mode || 'inherit');
      setDesktopAgents((settingsResponse.desktop_direct_conversation_agents || []).join('\n'));
      setGithubAppPrivateKey('');
      setSandboxSnapshotEnabled(settingsResponse.sandbox_snapshot_enabled === true);
      setSandboxAttachmentMaxMb(megabytes(settingsResponse.sandbox_attachment_max_bytes));
      setSkillRepoSyncEnabled(settingsResponse.skill_repo_sync_enabled !== false);
      setSkillRepoSyncIntervalMinutes(String(settingsResponse.skill_repo_sync_interval_minutes ?? 30));
      setDecisionMultimodalEnabled(settingsResponse.decision_multimodal_enabled === true);
      setDecisionAllowedUriHosts(settingsResponse.decision_multimodal_allowed_uri_hosts || '');
      setDecisionAuditFullMediaPath(settingsResponse.decision_audit_full_media_path === true);
      setTraceArchiveIntervalMinutes(String(settingsResponse.trace_archive_interval_minutes ?? 1440));
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load system settings');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  const save = async () => {
    if (!canManageSystem || !settings) return;
    const syncInterval = Number(skillRepoSyncIntervalMinutes.trim());
    const syncIntervalValid = Number.isInteger(syncInterval) && syncInterval >= 5 && syncInterval <= 10080;
    if (skillRepoSyncEnabled && !syncIntervalValid) {
      setError('Skill repo sync interval must be between 5 and 10080 minutes.');
      setMessage('');
      return;
    }
    const traceInterval = Number(traceArchiveIntervalMinutes.trim());
    const traceIntervalValid = Number.isInteger(traceInterval) && traceInterval >= 5 && traceInterval <= 10080;
    if (!traceIntervalValid) {
      setError('Trace archive interval must be between 5 and 10080 minutes.');
      setMessage('');
      return;
    }
    const attachmentMaxMb = Number(sandboxAttachmentMaxMb.trim());
    const attachmentMaxValid = !sandboxAttachmentMaxMb.trim()
      || (Number.isInteger(attachmentMaxMb) && attachmentMaxMb >= 1 && attachmentMaxMb <= 256);
    if (!attachmentMaxValid) {
      setError('Sandbox attachment limit must be between 1 and 256 MB, or blank for the deployment default.');
      setMessage('');
      return;
    }
    setSaving(true);
    setError('');
    setMessage('');
    try {
      const response = await api.systemSettings.update({
        memory_extraction_model: memoryExtractionModel.trim() || null,
        llm_model: llmModel.trim() || null,
        caption_image_model: captionImageModel.trim() || null,
        summarize_pdf_model: summarizePdfModel.trim() || null,
        image_generation_model: imageGenerationModel.trim() || null,
        video_generation_model: videoGenerationModel.trim() || null,
        video_understanding_model: videoUnderstandingModel.trim() || null,
        speech_transcription_model: speechTranscriptionModel.trim() || null,
        speech_synthesis_model: speechSynthesisModel.trim() || null,
        storage_provider: storageProvider.trim() || null,
        azure_blob_artifact_container: azureBlobArtifactContainer.trim() || null,
        azure_blob_public_artifact_container: azureBlobPublicArtifactContainer.trim() || null,
        azure_blob_account_name: azureBlobAccountName.trim() || null,
        azure_blob_account_key: azureBlobAccountKey.trim() || null,
        azure_blob_multimodal_container: azureBlobMultimodalContainer.trim() || null,
        azure_blob_public_base_url: azureBlobPublicBaseUrl.trim() || null,
        azure_blob_cdn_base_url: azureBlobCdnBaseUrl.trim() || null,
        azure_speech_key: azureSpeechKey.trim() || null,
        azure_speech_region: azureSpeechRegion.trim() || null,
        azure_speech_endpoint: azureSpeechEndpoint.trim() || null,
        github_app_id: githubAppId.trim() || null,
        github_app_installation_id: githubAppInstallationId.trim() || null,
        github_app_private_key: githubAppPrivateKey.trim() || null,
        sandbox_snapshot_enabled: sandboxSnapshotEnabled,
        sandbox_attachment_max_bytes: sandboxAttachmentMaxMb.trim() ? Math.round(attachmentMaxMb * 1024 * 1024) : null,
        skill_repo_sync_enabled: skillRepoSyncEnabled,
        skill_repo_sync_interval_minutes: syncIntervalValid ? syncInterval : null,
        desktop_direct_conversation_mode: desktopMode,
        desktop_direct_conversation_agents: desktopMode === 'selected'
          ? desktopAgents.split(/[\n,]+/).map(value => value.trim()).filter(Boolean)
          : null,
        decision_multimodal_enabled: decisionMultimodalEnabled,
        decision_multimodal_allowed_uri_hosts: decisionAllowedUriHosts.trim() || null,
        decision_audit_full_media_path: decisionAuditFullMediaPath,
        trace_archive_interval_minutes: traceInterval,
      });
      setSettings(response);
      setMemoryExtractionModel(response.memory_extraction_model || '');
      setLlmModel(response.llm_model || '');
      setCaptionImageModel(response.caption_image_model || '');
      setSummarizePdfModel(response.summarize_pdf_model || '');
      setImageGenerationModel(response.image_generation_model || '');
      setVideoGenerationModel(response.video_generation_model || '');
      setVideoUnderstandingModel(response.video_understanding_model || '');
      setSpeechTranscriptionModel(response.speech_transcription_model || '');
      setSpeechSynthesisModel(response.speech_synthesis_model || '');
      setStorageProvider(response.storage_provider || '');
      setAzureBlobArtifactContainer(response.azure_blob_artifact_container || '');
      setAzureBlobPublicArtifactContainer(response.azure_blob_public_artifact_container || '');
      setAzureBlobAccountName(response.azure_blob_account_name || '');
      setAzureBlobAccountKey('');
      setAzureBlobMultimodalContainer(response.azure_blob_multimodal_container || '');
      setAzureBlobPublicBaseUrl(response.azure_blob_public_base_url || '');
      setAzureBlobCdnBaseUrl(response.azure_blob_cdn_base_url || '');
      setAzureSpeechKey('');
      setAzureSpeechRegion(response.azure_speech_region || '');
      setAzureSpeechEndpoint(response.azure_speech_endpoint || '');
      setGithubAppId(response.github_app_id || '');
      setGithubAppInstallationId(response.github_app_installation_id || '');
      setGithubAppPrivateKey('');
      setSandboxSnapshotEnabled(response.sandbox_snapshot_enabled === true);
      setSandboxAttachmentMaxMb(megabytes(response.sandbox_attachment_max_bytes));
      setSkillRepoSyncEnabled(response.skill_repo_sync_enabled !== false);
      setSkillRepoSyncIntervalMinutes(String(response.skill_repo_sync_interval_minutes ?? 30));
      setDesktopMode(response.desktop_direct_conversation_mode || 'inherit');
      setDesktopAgents((response.desktop_direct_conversation_agents || []).join('\n'));
      setDecisionMultimodalEnabled(response.decision_multimodal_enabled === true);
      setDecisionAllowedUriHosts(response.decision_multimodal_allowed_uri_hosts || '');
      setDecisionAuditFullMediaPath(response.decision_audit_full_media_path === true);
      setTraceArchiveIntervalMinutes(String(response.trace_archive_interval_minutes ?? 1440));
      setMessage('System settings saved. Changes take effect immediately.');
      setSaved(true);
      if (savedTimer.current) window.clearTimeout(savedTimer.current);
      savedTimer.current = window.setTimeout(() => setSaved(false), 2500);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to save system settings');
    } finally {
      setSaving(false);
    }
  };

  if (loading) {
    return <div className="p-8 text-sm" style={{ color: 'var(--color-text-secondary)' }}>Loading system settings...</div>;
  }

  return (
    <div className="p-8 max-w-4xl">
      <div className="flex items-center justify-between mb-6">
        <div>
          <h1 className="text-2xl font-semibold flex items-center gap-2">
            <Settings size={22} />
            System Configuration
          </h1>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Configure server-level behavior for background jobs and system services.
          </p>
        </div>
        {canManageSystem && <button
          onClick={load}
          disabled={saving}
          className="inline-flex items-center gap-2 px-3 py-2 rounded-lg text-sm font-medium cursor-pointer disabled:opacity-50"
          style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
          <RefreshCw size={16} />
          Refresh
        </button>}
      </div>

      {error && (
        <div className="mb-4 rounded-lg border px-4 py-3 text-sm flex items-center gap-2" style={{ borderColor: '#ef4444', background: 'rgba(239,68,68,0.08)', color: '#ef4444' }}>
          <CircleAlert size={16} className="shrink-0" />
          {error}
        </div>
      )}
      {message && (
        <div className="mb-4 rounded-lg border px-4 py-3 text-sm flex items-start gap-2" style={{ borderColor: '#22c55e', background: 'rgba(34,197,94,0.08)', color: '#22c55e' }}>
          <CheckCircle2 size={16} className="shrink-0 mt-0.5" />
          {message}
        </div>
      )}

      <div className="flex flex-wrap gap-1 p-1 rounded-lg w-fit" style={{ background: 'var(--color-bg-secondary)' }}>
        {visibleTabs.map(tab => (
          <button
            key={tab.key}
            onClick={() => setSearchParams(current => {
              const next = new URLSearchParams(current);
              next.set('tab', tab.key);
              return next;
            })}
            className="flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium transition-colors cursor-pointer"
            style={{
              background: activeTab === tab.key ? 'var(--color-bg-tertiary)' : 'transparent',
              color: activeTab === tab.key ? 'var(--color-text)' : 'var(--color-text-secondary)',
            }}>
            {tab.icon}
            {tab.label}
          </button>
        ))}
      </div>

      {activeTab === 'llm' && (
        <>
          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Memory Extraction</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Select the gateway chat model used by the hourly agent memory consolidation job.
              </p>
            </div>
            <div className="p-5 space-y-5">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Extraction model</span>
                <ModelSelect
                  value={memoryExtractionModel}
                  models={chatModels}
                  defaultModel={settings?.default_memory_extraction_model}
                  onChange={setMemoryExtractionModel}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Only enabled gateway models that support chat completions or the responses endpoint can be selected.
                </span>
              </label>

              <div className="rounded-lg p-4 text-sm" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div style={{ color: 'var(--color-text-secondary)' }}>Effective model</div>
                <div className="font-mono mt-1">{effectiveModel || 'Not configured'}</div>
              </div>
            </div>
          </section>

          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Default LLM Model</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Agents use this model unless they specify their own. Gateway chooses the provider for each request.
                Select Default to use the Gateway default model, with agent.properties as a fallback.
              </p>
            </div>
            <div className="p-5 space-y-5">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Text model</span>
                <ModelSelect
                  value={llmModel}
                  models={chatModels}
                  defaultModel={settings?.default_llm_model}
                  onChange={setLlmModel}
                />
              </label>
              <div className="rounded-lg p-4 text-sm" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div style={{ color: 'var(--color-text-secondary)' }}>Effective model</div>
                <div className="font-mono mt-1">{llmModel || gatewayDefaultModel || settings?.default_llm_model || 'Not configured'}</div>
              </div>
            </div>
          </section>

          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Decision Models</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Controls the optional multimodal input (image, audio, video, PDF) of decision models such as
                gemini-decision-1. Text-only decisions are always available; media blocks stay rejected while this is off.
              </p>
            </div>
            <div className="p-5 space-y-5">
              <label className="flex items-start gap-3">
                <input
                  type="checkbox"
                  checked={decisionMultimodalEnabled}
                  onChange={event => setDecisionMultimodalEnabled(event.target.checked)}
                />
                <span>
                  <span className="block text-sm font-medium">Allow multimodal decision input</span>
                  <span className="block text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Media requests are rejected with MULTIMODAL_DISABLED while off. Changes take effect immediately,
                    no restart required.
                  </span>
                </span>
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Allowed media URI hosts</span>
                <input
                  type="text"
                  value={decisionAllowedUriHosts}
                  onChange={event => setDecisionAllowedUriHosts(event.target.value)}
                  placeholder="storage.googleapis.com, *.blob.core.windows.net"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Comma-separated hosts; a leading <span className="font-mono">*.</span> matches subdomains. Blank accepts
                  any public HTTPS host (private addresses and inline base64 stay blocked). Use an allowlist in production.
                </span>
              </label>
              <label className="flex items-start gap-3">
                <input
                  type="checkbox"
                  checked={decisionAuditFullMediaPath}
                  onChange={event => setDecisionAuditFullMediaPath(event.target.checked)}
                />
                <span>
                  <span className="block text-sm font-medium">Record full media paths in decision audit</span>
                  <span className="block text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Off by default: the audit preview keeps only scheme://host/#hash.ext. Turn on temporarily when
                    debugging a media URI; query strings are still stripped.
                  </span>
                </span>
              </label>
            </div>
          </section>

          {chatModels.length === 0 && <NoChatModelsNotice />}
        </>
      )}

      {activeTab === 'media' && (
        <>
          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Default Media &amp; Tool Models</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Default models used by caption_image, summarize_pdf, image generation, video generation and video understanding
                when no model is specified on the agent. Gateway chooses the provider. Leave empty to fall back to Gateway routing.
              </p>
            </div>
            <div className="p-5 space-y-5">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Caption image model</span>
                <ModelSelect
                  value={captionImageModel}
                  models={captionModels}
                  defaultModel={settings?.default_caption_image_model}
                  onChange={setCaptionImageModel}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Image generation model</span>
                <ModelSelect
                  value={imageGenerationModel}
                  models={imageGenerationModels}
                  defaultModel={settings?.default_image_generation_model}
                  onChange={setImageGenerationModel}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Video generation model</span>
                <ModelSelect
                  value={videoGenerationModel}
                  models={videoGenerationModels}
                  defaultModel={settings?.default_video_generation_model}
                  onChange={setVideoGenerationModel}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Video understanding model</span>
                <ModelSelect
                  value={videoUnderstandingModel}
                  models={videoUnderstandingModels}
                  defaultModel={settings?.default_video_understanding_model}
                  onChange={setVideoUnderstandingModel}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Speech to text model</span>
                <ModelSelect
                  value={speechTranscriptionModel}
                  models={speechModelOptions(speechTranscriptionModels)}
                  defaultModel="server fallback"
                  onChange={setSpeechTranscriptionModel}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Default ASR model used by speech transcribe and the agent transcribe_audio tool. Leave
                  empty to use the first audio.transcriptions model, then Azure Speech.
                </span>
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Text to speech model</span>
                <ModelSelect
                  value={speechSynthesisModel}
                  models={speechModelOptions(speechSynthesisModels)}
                  defaultModel="server fallback"
                  onChange={setSpeechSynthesisModel}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Default TTS model for /api/speech/synthesis. Leave empty to use the first audio.speech
                  model, then Azure Speech.
                </span>
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Summarize PDF model</span>
                <ModelSelect
                  value={summarizePdfModel}
                  models={chatModels}
                  onChange={setSummarizePdfModel}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Model used by summarize_pdf to read PDF documents. Must support file/document input
                  (e.g. GPT-series models via the responses endpoint).
                </span>
              </label>
            </div>
          </section>

          {chatModels.length === 0 && <NoChatModelsNotice />}
        </>
      )}

      {activeTab === 'storage' && (
        <>
          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Object Storage</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Provider for file uploads and artifact downloads. Leave the account key blank to keep the existing value.
                Changes take effect immediately.
              </p>
            </div>
            <div className="p-5 space-y-4">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Provider</span>
                <select
                  value={storageProvider}
                  onChange={e => setStorageProvider(e.target.value)}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                >
                  <option value="">Auto (Azure first, then MinIO)</option>
                  <option value="azure">Azure Blob</option>
                  <option value="minio">MinIO / S3</option>
                </select>
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Account name</span>
                <input
                  type="text"
                  value={azureBlobAccountName}
                  onChange={e => setAzureBlobAccountName(e.target.value)}
                  placeholder="e.g. fbrdevbostorage"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Account key</span>
                <input
                  type="password"
                  value={azureBlobAccountKey}
                  onChange={e => setAzureBlobAccountKey(e.target.value)}
                  placeholder={settings?.has_azure_blob_account_key ? 'Already configured (leave blank to keep)' : 'Not configured'}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Multimodal container (public)</span>
                <input
                  type="text"
                  value={azureBlobMultimodalContainer}
                  onChange={e => setAzureBlobMultimodalContainer(e.target.value)}
                  placeholder="static"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Artifact container (private)</span>
                <input
                  type="text"
                  value={azureBlobArtifactContainer}
                  onChange={e => setAzureBlobArtifactContainer(e.target.value)}
                  placeholder="artifacts"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Public artifact container</span>
                <input
                  type="text"
                  value={azureBlobPublicArtifactContainer}
                  onChange={e => setAzureBlobPublicArtifactContainer(e.target.value)}
                  placeholder="public-artifacts"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Artifacts the agent marks public are stored here and served straight from object storage, so the
                  container must allow anonymous read. Leave blank for the default name; failed uploads fall back
                  to the private container.
                </span>
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Public base URL</span>
                <input
                  type="text"
                  value={azureBlobPublicBaseUrl}
                  onChange={e => setAzureBlobPublicBaseUrl(e.target.value)}
                  placeholder="https://<account>.blob.core.windows.net"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">CDN base URL (optional)</span>
                <input
                  type="text"
                  value={azureBlobCdnBaseUrl}
                  onChange={e => setAzureBlobCdnBaseUrl(e.target.value)}
                  placeholder="https://<front-door>.azurefd.net"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
            </div>
          </section>

          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Trace Archive</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Traces and spans older than the 30-day retention window are archived to private object storage, then
                deleted from PostgreSQL so the trace tables stay bounded. The interval controls how often the archive
                job checks for data that passed the window.
              </p>
            </div>
            <div className="p-5 space-y-5">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Archive interval (minutes)</span>
                <input
                  type="number"
                  min={5}
                  max={10080}
                  value={traceArchiveIntervalMinutes}
                  onChange={event => setTraceArchiveIntervalMinutes(event.target.value)}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Between 5 minutes and 7 days (10080); default 1440 (one day). Changes take effect within one
                  scheduler tick, no restart required.
                </span>
              </label>
            </div>
          </section>
        </>
      )}

      {activeTab === 'sandbox' && (
        <>
          {canManageSystem && <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">File Attachments</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Files up to this size are copied into the sandbox before the agent's first turn. Larger files stay
                in platform storage: the agent gets the attachment reference and, for videos, the direct URL.
              </p>
            </div>
            <div className="p-5 space-y-4">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Maximum attachment size (MB)</span>
                <input
                  type="number"
                  min={1}
                  max={256}
                  value={sandboxAttachmentMaxMb}
                  onChange={event => setSandboxAttachmentMaxMb(event.target.value)}
                  placeholder={`${megabytes(settings?.default_sandbox_attachment_max_bytes) || '32'} (deployment default)`}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Leave blank for the deployment default. The sandbox runtime must allow at least this size
                  (MAX_UPLOAD_FILE_SIZE, default 256 MB).
                </span>
              </label>
            </div>
          </section>}
          {canManageSystem && <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Sandbox Resume</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Preserve /workspace and /root/.claude when a sandbox is released. This is a release checkpoint, not continuous backup.
              </p>
            </div>
            <div className="p-5 space-y-4">
              <label className="flex items-start gap-3">
                <input
                  type="checkbox"
                  checked={sandboxSnapshotEnabled}
                  disabled={settings?.sandbox_snapshot_deployment_allowed !== true}
                  onChange={event => setSandboxSnapshotEnabled(event.target.checked)}
                />
                <span>
                  <span className="block text-sm font-medium">Enable filesystem snapshot and resume</span>
                  <span className="block text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Requires deployment authorization and configured private object storage.
                  </span>
                </span>
              </label>
              <div className="grid gap-3 sm:grid-cols-3 text-sm">
                <SnapshotStatus label="Deployment" active={settings?.sandbox_snapshot_deployment_allowed === true}
                  activeText="Allowed" inactiveText="Blocked" />
                <SnapshotStatus label="Private storage" active={settings?.sandbox_snapshot_storage_ready === true}
                  activeText="Ready" inactiveText="Not ready" />
                <SnapshotStatus label="Effective state" active={settings?.sandbox_snapshot_effective === true}
                  activeText="Active" inactiveText="Inactive" />
              </div>
            </div>
          </section>}
          {canManageSnapshots && <SnapshotRetentionSettings />}
        </>
      )}

      {activeTab === 'skills' && (
        <>
          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Skill Repo Sync</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Periodically pulls the latest version of skills registered from a git repository, so hub consumers never
                see a stale catalog. Turn it off to freeze the current versions — individual skills can still be synced
                manually from the Skills page.
              </p>
            </div>
            <div className="p-5 space-y-5">
              <label className="flex items-start gap-3">
                <input
                  type="checkbox"
                  checked={skillRepoSyncEnabled}
                  onChange={event => setSkillRepoSyncEnabled(event.target.checked)}
                />
                <span>
                  <span className="block text-sm font-medium">Keep repo-sourced skills up to date</span>
                  <span className="block text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Runs on every server instance and reads the registered repositories over the network.
                  </span>
                </span>
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Sync interval (minutes)</span>
                <input
                  type="number"
                  min={5}
                  max={10080}
                  value={skillRepoSyncIntervalMinutes}
                  disabled={!skillRepoSyncEnabled}
                  onChange={event => setSkillRepoSyncIntervalMinutes(event.target.value)}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
                <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                  How often each repository is checked for new versions — between 5 minutes and 7 days (10080).
                  Changes take effect on the next scheduled check, no restart required.
                </span>
              </label>
            </div>
          </section>
        </>
      )}

      {activeTab === 'desktop' && (
        <>
          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Desktop direct conversations</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Controls which server agents desktop users can open as a root conversation. Agent visibility and
                the user's existing agent permissions still apply — this only removes the extra desktop allowlist.
              </p>
            </div>
            <div className="p-5 space-y-4">
              {[
                { value: 'inherit', label: 'Deployment default', hint: 'Use the server deployment setting (SYS_CONVERSATION_AGENTS).' },
                { value: 'off', label: 'Off', hint: 'No desktop direct conversations. Existing conversations stay readable.' },
                { value: 'all', label: 'All visible agents', hint: 'Any published agent the signed-in user can already use on the server.' },
                { value: 'selected', label: 'Selected agents only', hint: 'Allow only the agent ids listed below.' },
              ].map(option => (
                <label key={option.value} className="flex items-start gap-3 cursor-pointer">
                  <input
                    type="radio"
                    name="desktop-direct-mode"
                    value={option.value}
                    checked={desktopMode === option.value}
                    onChange={() => setDesktopMode(option.value)}
                    className="mt-1"
                  />
                  <span>
                    <span className="block text-sm font-medium">{option.label}</span>
                    <span className="block text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>{option.hint}</span>
                  </span>
                </label>
              ))}
              {desktopMode === 'selected' && (
                <label className="block">
                  <span className="block text-sm font-medium mb-2">Agent ids</span>
                  <textarea
                    value={desktopAgents}
                    onChange={event => setDesktopAgents(event.target.value)}
                    rows={5}
                    placeholder="one agent id per line, or comma-separated"
                    className="w-full px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                    style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                  />
                  <span className="block text-xs mt-2" style={{ color: 'var(--color-text-secondary)' }}>
                    Use the id shown on the agent page (for example builtin-project-report-renderer or assistant:user@example.com).
                  </span>
                </label>
              )}
              <div className="rounded-lg p-4 text-sm" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div style={{ color: 'var(--color-text-secondary)' }}>Effective policy</div>
                <div className="font-mono mt-1">
                  {desktopMode === 'inherit' && 'Deployment allowlist (SYS_CONVERSATION_AGENTS)'}
                  {desktopMode === 'off' && 'Disabled'}
                  {desktopMode === 'all' && 'All visible agents'}
                  {desktopMode === 'selected' && `${desktopAgents.split(/[\n,]+/).map(value => value.trim()).filter(Boolean).length} selected agent(s)`}
                </div>
              </div>
            </div>
          </section>
        </>
      )}

      {activeTab === 'runtime' && (
        <RuntimePanel />
      )}

      {activeTab === 'kafka' && (
        <KafkaPanel />
      )}

      {activeTab === 'integrations' && (
        <>
          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">Azure Speech</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Credentials for speech token issuance. Leave the key blank to keep the existing value.
                Changes take effect immediately.
              </p>
            </div>
            <div className="p-5 space-y-4">
              <label className="block">
                <span className="block text-sm font-medium mb-2">Endpoint</span>
                <input
                  type="text"
                  value={azureSpeechEndpoint}
                  onChange={e => setAzureSpeechEndpoint(e.target.value)}
                  placeholder="https://xxx.cognitiveservices.azure.com/"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Key</span>
                <input
                  type="password"
                  value={azureSpeechKey}
                  onChange={e => setAzureSpeechKey(e.target.value)}
                  placeholder={settings?.has_azure_speech_key ? 'Already configured (leave blank to keep)' : 'Not configured'}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Region</span>
                <input
                  type="text"
                  value={azureSpeechRegion}
                  onChange={e => setAzureSpeechRegion(e.target.value)}
                  placeholder="eastus"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
            </div>
          </section>

          <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
              <h2 className="font-semibold">GitHub App</h2>
              <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Credentials for GitHub installation token generation. Leave the private key blank to keep the existing value.
                Changes take effect immediately.
              </p>
            </div>
            <div className="p-5 space-y-4">
              <label className="block">
                <span className="block text-sm font-medium mb-2">App ID</span>
                <input
                  type="text"
                  value={githubAppId}
                  onChange={e => setGithubAppId(e.target.value)}
                  placeholder="GitHub App ID"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Installation ID</span>
                <input
                  type="text"
                  value={githubAppInstallationId}
                  onChange={e => setGithubAppInstallationId(e.target.value)}
                  placeholder="GitHub App Installation ID"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
              <label className="block">
                <span className="block text-sm font-medium mb-2">Private key</span>
                <textarea
                  value={githubAppPrivateKey}
                  onChange={e => setGithubAppPrivateKey(e.target.value)}
                  placeholder={settings?.has_github_app_private_key ? 'Already configured (leave blank to keep)' : '-----BEGIN RSA PRIVATE KEY-----'}
                  rows={6}
                  className="w-full px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                  style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                />
              </label>
            </div>
          </section>
        </>
      )}

      {canManageSystem && activeTab !== 'kafka' && activeTab !== 'runtime' && <div className="flex justify-end mt-6">
        <button
          onClick={save}
          disabled={saving || !settings}
          className="inline-flex items-center gap-2 px-4 py-2.5 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50 transition-colors"
          style={{ background: saved ? '#22c55e' : 'var(--color-primary)' }}>
          {saved ? <CheckCircle2 size={16} /> : <Save size={16} />}
          {saving ? 'Saving...' : saved ? 'Saved' : 'Save Settings'}
        </button>
      </div>}
    </div>
  );
}

function NoChatModelsNotice() {
  return (
    <div className="mt-6 rounded-lg border px-4 py-3 text-sm" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
      No enabled chat gateway models are available. Add or enable a chat model under Gateway first.
    </div>
  );
}

function SnapshotStatus({ label, active, activeText, inactiveText }: {
  label: string;
  active: boolean;
  activeText: string;
  inactiveText: string;
}) {
  return (
    <div className="rounded-lg p-3" style={{ background: 'var(--color-bg-tertiary)' }}>
      <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>{label}</div>
      <div className="mt-1 font-medium" style={{ color: active ? '#22c55e' : '#ef4444' }}>
        {active ? activeText : inactiveText}
      </div>
    </div>
  );
}

function modelOptions(models: GatewayModel[]) {
  const groups = new Map<string, { providerIds: Set<string>; displayName?: string }>();
  for (const { modelId, providerId, displayName } of models) {
    if (!modelId) continue;
    const group = groups.get(modelId) ?? { providerIds: new Set<string>(), displayName };
    if (providerId) group.providerIds.add(providerId);
    if (group.displayName !== displayName) group.displayName = undefined;
    groups.set(modelId, group);
  }

  return Array.from(groups, ([value, { providerIds, displayName }]) => {
    if (providerIds.size > 1) return { value, label: `${value} (${providerIds.size} configured providers)` };
    if (!displayName || displayName === value) return { value, label: value };
    return { value, label: providerIds.size === 0 ? displayName : `${displayName} (${value})` };
  });
}

function ModelSelect({ value, models, defaultModel, onChange }: {
  value: string;
  models: GatewayModel[];
  defaultModel?: string;
  onChange: (value: string) => void;
}) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    const handlePointerDown = (event: PointerEvent) => {
      if (!ref.current?.contains(event.target as Node)) {
        setOpen(false);
      }
    };
    document.addEventListener('pointerdown', handlePointerDown);
    return () => document.removeEventListener('pointerdown', handlePointerDown);
  }, [open]);

  const options = useMemo(() => [
    { value: '', label: `Default (${defaultModel || 'not configured'})` },
    ...modelOptions(models),
  ], [models, defaultModel]);

  // the stored model may be missing from the options because it was disabled on the gateway page;
  // keep naming it instead of showing an empty selection, and the value is saved back unchanged
  const selectedLabel = options.find(o => o.value === value)?.label
    || (value ? `${value} (disabled)` : 'Select model...');

  return (
    <div className="relative" ref={ref}>
      <button
        onClick={() => setOpen(v => !v)}
        className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none flex items-center justify-between gap-2 cursor-pointer"
        style={{
          background: 'var(--color-bg-tertiary)',
          borderColor: 'var(--color-border)',
          color: value ? 'var(--color-text)' : 'var(--color-text-secondary)',
        }}>
        <span className="truncate">{selectedLabel}</span>
        <ChevronDown size={14} className={`shrink-0 transition-transform ${open ? 'rotate-180' : ''}`}
          style={{ color: 'var(--color-text-secondary)' }} />
      </button>
      {open && (
        <div className="absolute left-0 top-full mt-1 z-50 w-full rounded-lg border shadow-lg py-1 max-h-60 overflow-auto"
          style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}>
          {options.map(option => (
            <button key={option.value}
              onClick={() => { onChange(option.value); setOpen(false); }}
              className="w-full text-left px-3 py-2 text-sm cursor-pointer transition-colors"
              style={{
                color: option.value === value ? 'var(--color-primary)' : 'var(--color-text)',
                fontWeight: option.value === value ? 600 : 400,
                background: option.value === value ? 'var(--color-primary-bg)' : 'transparent',
              }}
              onMouseEnter={e => { if (option.value !== value) e.currentTarget.style.background = 'var(--color-bg-tertiary)'; }}
              onMouseLeave={e => { if (option.value !== value) e.currentTarget.style.background = 'transparent'; }}>
              {option.label}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
