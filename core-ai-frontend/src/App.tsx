import { BrowserRouter, Routes, Route, Navigate, useParams, useLocation } from 'react-router-dom';
import { lazy, Suspense, useEffect, useState, useCallback } from 'react';
import Layout from './components/Layout';
import ErrorBoundary from './components/ErrorBoundary';
import RequirePermission from './components/RequirePermission';
import { CapabilitiesContext, fetchCapabilities } from './api/capabilities';
import type { Capabilities } from './api/capabilities';
import { AuthContext, getStoredUser, storeUser, clearUser } from './api/auth';
import type { AuthUser } from './api/auth';
import { authApi } from './api/client';
import { getSystemSettingsAccess } from './api/permissions';
import { clearListState } from './hooks/useListState';
import { clearCachedChat } from './pages/chat/cache';
import { sanitizeReturnTo } from './pages/login/returnTo';

const TraceList = lazy(() => import('./pages/traces/TraceList'));
const TraceDetail = lazy(() => import('./pages/traces/TraceDetail'));
const Generations = lazy(() => import('./pages/generations/Generations'));
const HubCalls = lazy(() => import('./pages/calls/HubCalls'));
const PromptList = lazy(() => import('./pages/prompts/PromptList'));
const PromptEditor = lazy(() => import('./pages/prompts/PromptEditor'));
const Dashboard = lazy(() => import('./pages/dashboard/Dashboard'));
const AdminSandboxes = lazy(() => import('./pages/admin/sandboxes/AdminSandboxes'));
const AgentList = lazy(() => import('./pages/agents/AgentList'));
const AgentEditor = lazy(() => import('./pages/agents/AgentEditor'));
const AgentQualityHistoryPage = lazy(() => import('./pages/agents/AgentQualityHistory'));
const WorkflowList = lazy(() => import('./pages/workflows/WorkflowList'));
const WorkflowExplore = lazy(() => import('./pages/workflows/WorkflowExplore'));
const WorkflowEditor = lazy(() => import('./pages/workflows/WorkflowEditor'));
const WorkflowRuns = lazy(() => import('./pages/workflows/WorkflowRuns'));
const AgentMemory = lazy(() => import('./pages/agents/AgentMemory'));
const RunDetail = lazy(() => import('./pages/agents/RunDetail'));
const Chat = lazy(() => import('./pages/chat/Chat'));
const SystemPromptList = lazy(() => import('./pages/system-prompts/SystemPromptList'));
const SystemPromptEditor = lazy(() => import('./pages/system-prompts/SystemPromptEditor'));
const Login = lazy(() => import('./pages/login/Login'));
const Register = lazy(() => import('./pages/login/Register'));
const Authorize = lazy(() => import('./pages/login/Authorize'));
const UserManagement = lazy(() => import('./pages/users/UserManagement'));
const SettingsPage = lazy(() => import('./pages/settings/Settings'));
const WorkspaceDetailPage = lazy(() => import('./pages/settings/WorkspaceDetail'));
const GatewayProvidersPage = lazy(() => import('./pages/settings/GatewayProviders'));
const SystemSettingsPage = lazy(() => import('./pages/settings/SystemSettings'));
const QualityPage = lazy(() => import('./pages/settings/Quality'));
const AgentQualityDetailPage = lazy(() => import('./pages/settings/quality/AgentQualityDetail'));
const SkillQualityDetailPage = lazy(() => import('./pages/settings/quality/SkillQualityDetail'));
const Scheduler = lazy(() => import('./pages/scheduler/Scheduler'));
const Tasks = lazy(() => import('./pages/tasks/Tasks'));
const Mcp = lazy(() => import('./pages/mcp/Mcp'));
const McpDetail = lazy(() => import('./pages/mcp/McpDetail'));
const ApiTools = lazy(() => import('./pages/api-tools/ApiTools'));
const ApiToolDetail = lazy(() => import('./pages/api-tools/ApiToolDetail'));
const SkillList = lazy(() => import('./pages/skills/SkillList'));
const SkillDetail = lazy(() => import('./pages/skills/SkillDetail'));
const SkillEditor = lazy(() => import('./pages/skills/SkillEditor'));
const MarketplaceRepoDetail = lazy(() => import('./pages/skills/MarketplaceRepoDetail'));
const KnowledgeSpacesPage = lazy(() => import('./pages/knowledge/KnowledgeSpacesPage'));
const KnowledgeWorkspacePage = lazy(() => import('./pages/knowledge/KnowledgeWorkspacePage'));
const PluginList = lazy(() => import('./pages/plugins/PluginList'));
const DatasetList = lazy(() => import('./pages/datasets/DatasetList'));
const DatasetEditor = lazy(() => import('./pages/datasets/DatasetEditor'));
const DatasetRecords = lazy(() => import('./pages/datasets/DatasetRecords'));
const ReportList = lazy(() => import('./pages/reports/ReportList'));
const ReportDetail = lazy(() => import('./pages/reports/ReportDetail'));
const ProjectList = lazy(() => import('./pages/projects/ProjectList'));
const ProjectDetail = lazy(() => import('./pages/projects/ProjectDetail'));
const SubjectDetail = lazy(() => import('./pages/projects/SubjectDetail'));
const PlaybookPage = lazy(() => import('./pages/projects/PlaybookPage'));
const TriggersWebhook = lazy(() => import('./pages/triggers/TriggersWebhook'));
const Channels = lazy(() => import('./pages/channels/Channels'));
const CostAlerts = lazy(() => import('./pages/cost-alerts/CostAlerts'));
const OpenClaw = lazy(() => import('./pages/openclaw/OpenClaw'));
const ForYou = lazy(() => import('./pages/for-you/ForYou'));
const PendingApprovalsPage = lazy(() => import('./pages/approvals/PendingApprovalsPage'));
const ApprovalPage = lazy(() => import('./pages/approvals/ApprovalPage'));
const ArtifactList = lazy(() => import('./pages/artifacts/ArtifactList'));
const YearReview = lazy(() => import('./pages/year-review/YearReview'));
const SharedArtifact = lazy(() => import('./pages/shared/SharedArtifact'));
const SharedSession = lazy(() => import('./pages/shared/SharedSession'));
const NotificationsPage = lazy(() => import('./pages/notifications/Notifications'));
const MemoryExperiment = lazy(() => import('./pages/experiments/MemoryExperimentList'));
const MemoryExperimentRunDetail = lazy(() => import('./pages/experiments/MemoryExperimentRunDetail'));
const MemoryExperimentConfigDetail = lazy(() => import('./pages/experiments/MemoryExperimentConfigDetail'));
const ReplayExperimentList = lazy(() => import('./pages/experiments/ReplayExperimentList'));
const ReplayWorkbench = lazy(() => import('./pages/experiments/ReplayWorkbench'));
const AgentComparison = lazy(() => import('./pages/experiments/AgentComparison'));
const AgentComparisonDetail = lazy(() => import('./pages/experiments/AgentComparisonDetail'));
const AgentVersionEditor = lazy(() => import('./pages/experiments/AgentVersionEditor'));
const EvaluationList = lazy(() => import('./pages/experiments/EvaluationList'));
const EvaluationDetail = lazy(() => import('./pages/experiments/EvaluationDetail'));
const EvaluationRun = lazy(() => import('./pages/experiments/EvaluationRun'));
const RegistryLayout = lazy(() => import('./pages/registry/RegistryLayout'));
const RegistryHome = lazy(() => import('./pages/registry/RegistryLayout').then(module => ({ default: module.RegistryHome })));
const AdminLayout = lazy(() => import('./pages/admin/AdminLayout'));
const AdminHome = lazy(() => import('./pages/admin/AdminLayout').then(module => ({ default: module.AdminHome })));

function PageFallback() {
  return (
    <div className="flex h-full items-center justify-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
      Loading...
    </div>
  );
}

function LegacyReportDetailRedirect() {
  const { id } = useParams<{ id: string }>();
  return <Navigate to={id ? `/datasets/reports/${encodeURIComponent(id)}` : '/datasets/reports'} replace />;
}

/** Keeps ?tab=... on the legacy settings URLs so old bookmarks still open the right section. */
function RedirectKeepSearch({ to }: { to: string }) {
  const { search } = useLocation();
  return <Navigate to={`${to}${search}`} replace />;
}

/** Maps any /settings/quality... deep link onto its new /quality... path. */
function LegacyQualityRedirect() {
  const { pathname, search } = useLocation();
  return <Navigate to={`${pathname.replace('/settings/quality', '/quality')}${search}`} replace />;
}

/** Unauthenticated deep links land on login and come back to the exact page they asked for. */
function RedirectToLogin() {
  const { pathname, search, hash } = useLocation();
  const returnTo = sanitizeReturnTo(`${pathname}${search}${hash}`);
  return <Navigate to={returnTo ? `/login?returnTo=${encodeURIComponent(returnTo)}` : '/login'} replace />;
}

export default function App() {
  if (/^\/shared\/sessions\/[^/]+\/?$/.test(window.location.pathname)) {
    return <BrowserRouter><ErrorBoundary><Suspense fallback={<PageFallback />}>
      <Routes><Route path="/shared/sessions/:token" element={<SharedSession />} /></Routes>
    </Suspense></ErrorBoundary></BrowserRouter>;
  }
  return <AuthenticatedApp />;
}

function AuthenticatedApp() {
  const [caps, setCaps] = useState<Capabilities | null>(null);
  const [loading, setLoading] = useState(true);
  const [user, setUser] = useState<AuthUser | null>(null);
  const { canManageSystem, canManageSnapshots } = getSystemSettingsAccess(user);

  // traceScope is not part of the login response / localStorage: refresh it from the session-backed
  // /api/auth/me so a role scope change applies on the next page load without touching stored keys
  const refreshProfile = useCallback((fallback: AuthUser) => {
    authApi.me().then(profile => {
      if (!profile) return;
      const refreshed: AuthUser = {
        apiKey: fallback.apiKey,
        userId: profile.user_id || fallback.userId,
        name: profile.name || fallback.name,
        role: profile.role || fallback.role,
        permissions: profile.permissions || fallback.permissions,
        traceScope: profile.trace_scope,
      };
      storeUser(refreshed.apiKey, refreshed.userId, refreshed.name, refreshed.role, refreshed.permissions);
      setUser(refreshed);
    }).catch(() => { /* keep stored user on network errors */ });
  }, []);

  useEffect(() => {
    fetchCapabilities().then(c => {
      setCaps(c);
      // Skip auth for local modes (cli serve / local server)
      if (!c.authRequired) {
        // Always use local user when auth is not required
        storeUser('local', 'local', 'Local', undefined, ['*']);
        setUser({ apiKey: 'local', userId: 'local', name: 'Local', permissions: ['*'] });
      } else {
        // Auth required - check stored user
        const stored = getStoredUser();
        if (stored) {
          setUser(stored);
          // Refresh profile/permissions from the session-backed /api/auth/me
          refreshProfile(stored);
        }
      }
      setLoading(false);
    });
  }, [refreshProfile]);

  const login = useCallback((apiKey: string, userId: string, name: string, role?: string, permissions?: string[]) => {
    clearListState();
    storeUser(apiKey, userId, name, role, permissions);
    const next: AuthUser = { apiKey, userId, name, role, permissions };
    setUser(next);
    // login response has no trace_scope; fetch it right away so the Traces filter is available
    refreshProfile(next);
  }, [refreshProfile]);

  const logout = useCallback(() => {
    // Invalidate the server session (cookie) so the browser can't resume it
    authApi.logout().catch(() => {});
    clearUser();
    // The chat page caches its conversation in sessionStorage for reload recovery;
    // it must not survive into the next account that signs in on this tab.
    clearCachedChat();
    clearListState();
    setUser(null);
  }, []);

  if (loading || caps === null) return null;

  const authRequired = caps.authRequired;
  const defaultPath = '/for-you';

  return (
    <AuthContext.Provider value={{ user, login, logout }}>
      <CapabilitiesContext.Provider value={caps}>
        <BrowserRouter>
          <ErrorBoundary>
            <Suspense fallback={<PageFallback />}>
              <Routes>
                <Route path="/shared/artifacts/:token" element={<SharedArtifact />} />
                <Route path="/shared/sessions/:token" element={<SharedSession />} />
                {authRequired && (
                  <>
                    <Route path="/login" element={
                      user
                        ? (() => {
                            const params = new URLSearchParams(window.location.search);
                            const cb = params.get('callback');
                            const returnTo = sanitizeReturnTo(params.get('returnTo'));
                            return cb
                              ? <Navigate to={`/authorize?callback=${encodeURIComponent(cb)}`} replace />
                              : <Navigate to={returnTo || defaultPath} replace />;
                          })()
                        : <Login />
                    } />
                    <Route path="/register" element={<Register />} />
                    <Route path="/authorize" element={user ? <Authorize /> : <Navigate to="/login" replace />} />
                  </>
                )}
                {(user || !authRequired) && <Route path="/year-in-review/:year" element={<YearReview />} />}
                {!user && authRequired ? (
                  <Route path="*" element={<RedirectToLogin />} />
                ) : (
                  <Route element={<Layout />}>
                    <Route path="/for-you" element={<RequirePermission permission="dashboard.view"><ForYou /></RequirePermission>} />
                    <Route path="/for-you/artifacts" element={<RequirePermission permission="dashboard.view"><ArtifactList /></RequirePermission>} />
                    <Route path="/approvals" element={<PendingApprovalsPage />} />
                    <Route path="/approvals/:approvalId" element={<ApprovalPage />} />
                    {caps.chat && <Route path="/chat" element={<RequirePermission permission="chat.use"><Chat /></RequirePermission>} />}
                    <Route path="/projects" element={<RequirePermission permission="project.view"><ProjectList /></RequirePermission>} />
                    <Route path="/projects/:id/subjects/:subjectId" element={<RequirePermission permission="project.view"><SubjectDetail /></RequirePermission>} />
                    <Route path="/projects/:id/playbook" element={<RequirePermission permission="project.view"><PlaybookPage /></RequirePermission>} />
                    <Route path="/projects/:id" element={<RequirePermission permission="project.view"><ProjectDetail /></RequirePermission>} />

                    {caps.traces && <Route path="/traces" element={<RequirePermission permission="trace.view"><TraceList /></RequirePermission>} />}
                    {caps.traces && <Route path="/traces/:id" element={<RequirePermission permission="trace.view"><TraceDetail /></RequirePermission>} />}
                    {caps.traces && <Route path="/generations" element={<RequirePermission permission="trace.view"><Generations /></RequirePermission>} />}
                    {caps.traces && <Route path="/calls" element={<RequirePermission permission="trace.view"><HubCalls /></RequirePermission>} />}
                    {caps.traces && <Route path="/observability" element={<Navigate to="/traces" replace />} />}

                    <Route element={<RegistryLayout />}>
                      <Route path="/registry" element={<RegistryHome />} />
                      <Route path="/agents" element={<RequirePermission permission="agent.view"><AgentList /></RequirePermission>} />
                      <Route path="/agents/:id" element={<RequirePermission permission="agent.view"><AgentEditor /></RequirePermission>} />
                      <Route path="/agents/:id/quality-history" element={<RequirePermission permission="agent.view"><AgentQualityHistoryPage /></RequirePermission>} />
                      <Route path="/agents/:id/memories" element={<RequirePermission permission="agent.view"><AgentMemory /></RequirePermission>} />
                      <Route path="/runs/:id" element={<RequirePermission permission="agent.view"><RunDetail /></RequirePermission>} />
                      <Route path="/workflows/explore" element={<RequirePermission permission="workflow.view"><WorkflowExplore /></RequirePermission>} />
                      <Route path="/workflows" element={<RequirePermission permission="workflow.view"><WorkflowList /></RequirePermission>} />
                      <Route path="/workflows/:id/runs" element={<RequirePermission permission="workflow.view"><WorkflowRuns /></RequirePermission>} />
                      <Route path="/workflows/:id" element={<RequirePermission permission="workflow.view"><WorkflowEditor /></RequirePermission>} />
                      {caps.systemPrompts && <Route path="/system-prompts" element={<RequirePermission permission="prompt.view"><SystemPromptList /></RequirePermission>} />}
                      {caps.systemPrompts && <Route path="/system-prompts/:promptId" element={<RequirePermission permission="prompt.view"><SystemPromptEditor /></RequirePermission>} />}
                      <Route path="/triggers/webhook" element={<RequirePermission permission="trigger.view"><TriggersWebhook /></RequirePermission>} />
                      <Route path="/triggers/channels" element={<RequirePermission permission="trigger.view"><Channels /></RequirePermission>} />
                      <Route path="/triggers/openclaw" element={<RequirePermission permission="trigger.view"><OpenClaw /></RequirePermission>} />
                      <Route path="/triggers/schedule" element={<RequirePermission permission="trigger.view"><Scheduler /></RequirePermission>} />
                      <Route path="/triggers" element={<Navigate to="/triggers/webhook" replace />} />
                      {/* Backward compat: old /scheduler redirects to /triggers/schedule */}
                      <Route path="/scheduler" element={<Navigate to="/triggers/schedule" replace />} />
                      {/* Backward compat: the builtin tools page was removed; old links land on the registry */}
                      <Route path="/tools" element={<Navigate to="/registry" replace />} />
                      <Route path="/tools/builtin" element={<Navigate to="/registry" replace />} />
                      <Route path="/mcp" element={<RequirePermission permission="mcp.view"><Mcp /></RequirePermission>} />
                      <Route path="/mcp/:id" element={<RequirePermission permission="mcp.view"><McpDetail /></RequirePermission>} />
                      <Route path="/api-tools" element={<RequirePermission permission="apitool.view"><ApiTools /></RequirePermission>} />
                      <Route path="/api-tools/:id" element={<RequirePermission permission="apitool.view"><ApiToolDetail /></RequirePermission>} />
                      <Route path="/skills" element={<RequirePermission permission="skill.view"><SkillList /></RequirePermission>} />
                      <Route path="/skills/marketplace/:repoId" element={<RequirePermission permission="skill.view"><MarketplaceRepoDetail /></RequirePermission>} />
                      <Route path="/skills/:id/edit" element={<RequirePermission permission="skill.view"><SkillEditor /></RequirePermission>} />
                      <Route path="/skills/:id" element={<RequirePermission permission="skill.view"><SkillDetail /></RequirePermission>} />
                      <Route path="/knowledge" element={<RequirePermission permission="knowledge.view"><KnowledgeSpacesPage /></RequirePermission>} />
                      <Route path="/knowledge/:kbId" element={<RequirePermission permission="knowledge.view"><KnowledgeWorkspacePage /></RequirePermission>} />
                      <Route path="/plugins" element={<RequirePermission permission="plugin.view"><PluginList /></RequirePermission>} />
                      <Route path="/datasets" element={<RequirePermission permission="dataset.view"><DatasetList /></RequirePermission>} />
                      {caps.datasetReports && <Route path="/datasets/reports" element={<RequirePermission permission="report.view"><ReportList /></RequirePermission>} />}
                      {caps.datasetReports && <Route path="/datasets/reports/:id" element={<RequirePermission permission="report.view"><ReportDetail /></RequirePermission>} />}
                      <Route path="/datasets/:id" element={<RequirePermission permission="dataset.view"><DatasetEditor /></RequirePermission>} />
                      <Route path="/datasets/:id/records" element={<RequirePermission permission="dataset.view"><DatasetRecords /></RequirePermission>} />
                      {caps.datasetReports && <Route path="/reports" element={<Navigate to="/datasets/reports" replace />} />}
                      {caps.datasetReports && <Route path="/reports/:id" element={<LegacyReportDetailRedirect />} />}
                      <Route path="/quality" element={<RequirePermission permission="agent.quality.manage"><QualityPage /></RequirePermission>} />
                      <Route path="/quality/agent/new" element={<RequirePermission permission="agent.quality.manage"><AgentQualityDetailPage /></RequirePermission>} />
                      <Route path="/quality/agent/:ruleId" element={<RequirePermission permission="agent.quality.manage"><AgentQualityDetailPage /></RequirePermission>} />
                      <Route path="/quality/skill/:ruleId" element={user?.role === 'admin' ? <SkillQualityDetailPage /> : <Navigate to="/quality" replace />} />
                      <Route path="/quality/agent-quality" element={<Navigate to="/quality?tab=agent" replace />} />
                      <Route path="/quality/skill-quality" element={<Navigate to="/quality?tab=skill" replace />} />
                    </Route>

                    <Route path="/experiments" element={<RequirePermission permission="experiment.view"><ReplayExperimentList origin="BLANK" /></RequirePermission>} />
                    <Route path="/experiments/playground" element={<RequirePermission permission="experiment.view"><ReplayExperimentList origin="BLANK" /></RequirePermission>} />
                    <Route path="/experiments/replay" element={<RequirePermission permission="experiment.view"><ReplayExperimentList /></RequirePermission>} />
                    <Route path="/experiments/replay/:id" element={<RequirePermission permission="experiment.view"><ReplayWorkbench /></RequirePermission>} />
                    <Route path="/experiments/memory" element={<RequirePermission permission="experiment.view"><MemoryExperiment /></RequirePermission>} />
                    <Route path="/experiments/memory/runs/:id" element={<RequirePermission permission="experiment.view"><MemoryExperimentRunDetail /></RequirePermission>} />
                    <Route path="/experiments/memory/configs/:id" element={<RequirePermission permission="experiment.view"><MemoryExperimentConfigDetail /></RequirePermission>} />
                    <Route path="/experiments/agent-comparison" element={<RequirePermission permission="experiment.view"><AgentComparison /></RequirePermission>} />
                    <Route path="/experiments/agent-comparison/:id" element={<RequirePermission permission="experiment.view"><AgentComparisonDetail /></RequirePermission>} />
                    <Route path="/experiments/agent-comparison/versions/:versionId" element={<RequirePermission permission="experiment.view"><AgentVersionEditor /></RequirePermission>} />
                    <Route path="/experiments/evaluations" element={<RequirePermission permission="evaluation.view"><EvaluationList /></RequirePermission>} />
                    <Route path="/experiments/evaluations/:id" element={<RequirePermission permission="evaluation.view"><EvaluationDetail /></RequirePermission>} />
                    <Route path="/experiments/evaluations/:id/runs/:runId" element={<RequirePermission permission="evaluation.view"><EvaluationRun /></RequirePermission>} />

                    <Route path="/gateway" element={<RequirePermission permission="gateway.manage"><GatewayProvidersPage /></RequirePermission>} />

                    {/* Settings is personal security only; legacy URLs redirect to their new homes. */}
                    <Route path="/settings" element={<SettingsPage />} />
                    <Route path="/settings/workspaces/:id" element={<WorkspaceDetailPage />} />
                    <Route path="/settings/api-keys" element={<Navigate to="/settings" replace />} />
                    <Route path="/settings/users" element={<Navigate to="/admin/users" replace />} />
                    <Route path="/settings/api-users" element={<Navigate to="/admin/users" replace />} />
                    <Route path="/settings/tasks" element={<Navigate to="/admin/tasks" replace />} />
                    <Route path="/settings/cost-alerts" element={<Navigate to="/admin/cost-alerts" replace />} />
                    <Route path="/settings/gateway" element={<Navigate to="/gateway" replace />} />
                    <Route path="/settings/system" element={<RedirectKeepSearch to="/admin/system" />} />
                    <Route path="/settings/sandbox" element={<Navigate to="/admin/system?tab=sandbox" replace />} />
                    <Route path="/settings/quality" element={<LegacyQualityRedirect />} />
                    <Route path="/settings/quality/agent/new" element={<Navigate to="/quality/agent/new" replace />} />
                    <Route path="/settings/quality/agent/:ruleId" element={<LegacyQualityRedirect />} />
                    <Route path="/settings/quality/skill/:ruleId" element={<LegacyQualityRedirect />} />
                    <Route path="/settings/agent-quality" element={<Navigate to="/quality?tab=agent" replace />} />
                    <Route path="/settings/skill-quality" element={<Navigate to="/quality?tab=skill" replace />} />

                    <Route path="/admin" element={<AdminLayout />}>
                      <Route index element={<AdminHome />} />
                      <Route path="dashboard" element={user?.role === 'admin' ? <Dashboard /> : <Navigate to="/for-you" replace />} />
                      <Route path="sandboxes" element={<RequirePermission permission="system.manage"><AdminSandboxes /></RequirePermission>} />
                      <Route path="users" element={<RequirePermission permission="user.manage"><UserManagement /></RequirePermission>} />
                      <Route path="tasks" element={<RequirePermission permission="task.view"><Tasks /></RequirePermission>} />
                      <Route path="system" element={canManageSystem || canManageSnapshots ? <SystemSettingsPage /> : <Navigate to="/for-you" replace />} />
                      <Route path="sandbox" element={<RequirePermission permission="sandbox.snapshot.manage"><Navigate to="/admin/system?tab=sandbox" replace /></RequirePermission>} />
                      <Route path="cost-alerts" element={<RequirePermission permission="costalert.manage"><CostAlerts /></RequirePermission>} />
                    </Route>
                    <Route path="/tasks" element={<Navigate to="/admin/tasks" replace />} />

                    {caps.prompts && <Route path="/prompts" element={<RequirePermission permission="prompt.view"><PromptList /></RequirePermission>} />}
                    {caps.prompts && <Route path="/prompts/:id" element={<RequirePermission permission="prompt.view"><PromptEditor /></RequirePermission>} />}
                    <Route path="/notifications" element={<RequirePermission permission="notification.view"><NotificationsPage /></RequirePermission>} />
                    <Route path="*" element={<Navigate to={defaultPath} replace />} />
                  </Route>
                )}
              </Routes>
            </Suspense>
          </ErrorBoundary>
        </BrowserRouter>
      </CapabilitiesContext.Provider>
    </AuthContext.Provider>
  );
}
