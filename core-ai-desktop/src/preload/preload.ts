// contextBridge surface: the renderer gets an explicit, minimal API — no Node, no ipcRenderer.
import { contextBridge, ipcRenderer, webUtils } from 'electron';
import type { TerminalData, TerminalExit, TerminalStartRequest } from '../shared/terminal';

contextBridge.exposeInMainWorld('coreai', {
  call: (workspace: string, method: string, params: Record<string, unknown>) =>
    ipcRenderer.invoke('engine:call', workspace, method, params),
  chooseWorkspace: () => ipcRenderer.invoke('workspace:choose'),
  workspaceTrust: (workspace: string) => ipcRenderer.invoke('workspace:trust', workspace),
  workspaceSetTrust: (workspace: string, trusted: boolean) => ipcRenderer.invoke('workspace:setTrust', workspace, trusted),
  defaultWorkspace: () => ipcRenderer.invoke('workspace:default'),
  workspaceSummaries: () => ipcRenderer.invoke('workspaces:summaries'),
  workspacePin: (workspace: string, pinned: boolean) => ipcRenderer.invoke('workspace:pin', workspace, pinned),
  workspaceRemove: (workspace: string) => ipcRenderer.invoke('workspace:remove', workspace),
  workspaceUndoRemove: (workspace: string) => ipcRenderer.invoke('workspace:undoRemove', workspace),
  sessionArchive: (workspace: string, sessionId: string, archived: boolean) =>
    ipcRenderer.invoke('session:archive', workspace, sessionId, archived),
  sessionBusy: (workspace: string, sessionId: string) => ipcRenderer.invoke('session:busy', workspace, sessionId),
  onSessionUnarchived: (callback: (payload: { workspace: string; sessionId: string }) => void) => {
    const listener = (_event: unknown, payload: { workspace: string; sessionId: string }) => callback(payload);
    ipcRenderer.on('sessions:unarchived', listener);
    return () => {
      ipcRenderer.removeListener('sessions:unarchived', listener);
    };
  },
  mcpList: (workspace: string) => ipcRenderer.invoke('mcp:list', workspace),
  mcpSave: (workspace: string, request: Record<string, unknown>) => ipcRenderer.invoke('mcp:save', workspace, request),
  mcpSetEnabled: (workspace: string, id: string, enabled: boolean) => ipcRenderer.invoke('mcp:setEnabled', workspace, id, enabled),
  mcpRemove: (workspace: string, id: string) => ipcRenderer.invoke('mcp:remove', workspace, id),
  mcpStatus: (workspace: string) => ipcRenderer.invoke('mcp:status', workspace),
  mcpTest: (workspace: string, name: string, targetRevision?: number) =>
    ipcRenderer.invoke('mcp:test', workspace, name, targetRevision),
  mcpImportPreview: (workspace: string) => ipcRenderer.invoke('mcp:importPreview', workspace),
  mcpImport: (workspace: string, request: Record<string, unknown>) => ipcRenderer.invoke('mcp:import', workspace, request),
  authStatus: () => ipcRenderer.invoke('auth:status'),
  authServers: () => ipcRenderer.invoke('auth:servers'),
  authSwitch: (serverUrl: string) => ipcRenderer.invoke('auth:switch', serverUrl),
  authLogin: (serverUrl: string, insecure: boolean) => ipcRenderer.invoke('auth:login', serverUrl, insecure),
  authLoginWithKey: (serverUrl: string, apiKey: string, insecure: boolean) => ipcRenderer.invoke('auth:loginWithKey', serverUrl, apiKey, insecure),
  authSetInsecure: (serverUrl: string, insecure: boolean) => ipcRenderer.invoke('auth:setInsecure', serverUrl, insecure),
  authLogout: () => ipcRenderer.invoke('auth:logout'),
  providerList: () => ipcRenderer.invoke('providers:list'),
  providerSave: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:save', payload),
  providerDelete: (id: string) => ipcRenderer.invoke('providers:delete', id),
  providerSetDefault: (connectionId: string) => ipcRenderer.invoke('providers:setDefault', connectionId),
  providerRename: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:rename', payload),
  providerTest: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:test', payload),
  providerDiscover: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:discover', payload),
  providerReset: () => ipcRenderer.invoke('providers:reset'),
  onProvidersChanged: (callback: (payload: { reason?: string; reloadState?: string }) => void) => {
    const listener = (_event: unknown, payload: { reason?: string; reloadState?: string }) => callback(payload);
    ipcRenderer.on('providers:changed', listener);
    return () => ipcRenderer.removeListener('providers:changed', listener);
  },
  chatGptStatus: () => ipcRenderer.invoke('chatgpt:status'),
  chatGptSignIn: (clientId: string | null) => ipcRenderer.invoke('chatgpt:signIn', clientId),
  chatGptCancelSignIn: () => ipcRenderer.invoke('chatgpt:cancelSignIn'),
  chatGptUse: (clientId: string) => ipcRenderer.invoke('chatgpt:use', clientId),
  chatGptSignOut: (clientId: string) => ipcRenderer.invoke('chatgpt:signOut', clientId),
  chatGptRefreshModels: () => ipcRenderer.invoke('chatgpt:refreshModels'),
  onChatGptChanged: (callback: () => void) => {
    const listener = () => callback();
    ipcRenderer.on('chatgpt:changed', listener);
    return () => {
      ipcRenderer.removeListener('chatgpt:changed', listener);
    };
  },
  antigravityStatus: () => ipcRenderer.invoke('antigravity:status'),
  antigravityConnect: () => ipcRenderer.invoke('antigravity:connect'),
  antigravitySubmitCode: (code: string) => ipcRenderer.invoke('antigravity:submitCode', code),
  antigravityCancel: () => ipcRenderer.invoke('antigravity:cancel'),
  antigravityRefresh: () => ipcRenderer.invoke('antigravity:refresh'),
  antigravityDisconnect: () => ipcRenderer.invoke('antigravity:disconnect'),
  onAntigravityChanged: (callback: () => void) => {
    const listener = () => callback();
    ipcRenderer.on('antigravity:changed', listener);
    return () => {
      ipcRenderer.removeListener('antigravity:changed', listener);
    };
  },
  providers: {
    list: () => ipcRenderer.invoke('providers:list'),
    save: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:save', payload),
    delete: (id: string) => ipcRenderer.invoke('providers:delete', id),
    setDefault: (connectionId: string, model?: string | null) => ipcRenderer.invoke('providers:setDefault', connectionId, model),
    setNewChat: (connectionId: string, model?: string | null) => ipcRenderer.invoke('providers:setNewChat', connectionId, model),
    rename: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:rename', payload),
    test: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:test', payload),
    discover: (payload: Record<string, unknown>) => ipcRenderer.invoke('providers:discover', payload),
    reset: () => ipcRenderer.invoke('providers:reset'),
    onChanged: (callback: (payload: { reason?: string; reloadState?: string }) => void) => {
      const listener = (_event: unknown, payload: { reason?: string; reloadState?: string }) => callback(payload);
      ipcRenderer.on('providers:changed', listener);
      return () => ipcRenderer.removeListener('providers:changed', listener);
    },
  },
  onEngineReloaded: (callback: (payload: { workspace?: string; revision?: number }) => void) => {
    const listener = (_event: unknown, payload: { workspace?: string; revision?: number }) => callback(payload);
    ipcRenderer.on('engine:reloaded', listener);
    return () => ipcRenderer.removeListener('engine:reloaded', listener);
  },
  restartEngine: (workspace: string) => ipcRenderer.invoke('engine:restart', workspace),
  engineCapabilities: (workspace: string) => ipcRenderer.invoke('engine:capabilities', workspace),
  pickAttachments: () => ipcRenderer.invoke('attachments:pick'),
  checkAttachments: (paths: string[]) => ipcRenderer.invoke('attachments:check', paths),
  stageAttachments: (sessionId: string, paths: string[]) => ipcRenderer.invoke('attachments:stage', sessionId, paths),
  stageAttachmentBuffers: (sessionId: string, entries: Array<{ name: string; data: ArrayBuffer }>) =>
    ipcRenderer.invoke('attachments:stageBuffers', sessionId, entries),
  removeAttachment: (stagedPath: string) => ipcRenderer.invoke('attachments:remove', stagedPath),
  pathForFile: (file: File) => webUtils.getPathForFile(file),
  browserStart: (url?: string) => ipcRenderer.invoke('browser:start', url),
  browserStop: () => ipcRenderer.invoke('browser:stop'),
  browserStatus: () => ipcRenderer.invoke('browser:status'),
  browserSetBounds: (bounds: { x: number; y: number; width: number; height: number } | null) =>
    ipcRenderer.invoke('browser:setBounds', bounds),
  browserNavigate: (url: string) => ipcRenderer.invoke('browser:navigate', url),
  browserBack: () => ipcRenderer.invoke('browser:back'),
  browserForward: () => ipcRenderer.invoke('browser:forward'),
  browserReload: () => ipcRenderer.invoke('browser:reload'),
  browserStopLoading: () => ipcRenderer.invoke('browser:stopLoading'),
  browserNewTab: (url?: string) => ipcRenderer.invoke('browser:newTab', url),
  browserCloseTab: (id: string) => ipcRenderer.invoke('browser:closeTab', id),
  browserSelectTab: (id: string) => ipcRenderer.invoke('browser:selectTab', id),
  computerStatus: () => ipcRenderer.invoke('computer:status'),
  computerInstallCli: () => ipcRenderer.invoke('computer:installCli'),
  computerUpdateCli: () => ipcRenderer.invoke('computer:updateCli'),
  computerEnable: () => ipcRenderer.invoke('computer:enable'),
  computerDisable: () => ipcRenderer.invoke('computer:disable'),
  computerRemoveService: () => ipcRenderer.invoke('computer:removeService'),
  builtinSkills: () => ipcRenderer.invoke('builtinSkills:list'),
  builtinInstall: (name: string, force?: boolean) => ipcRenderer.invoke('builtinSkills:install', name, force),
  builtinRemove: (name: string) => ipcRenderer.invoke('builtinSkills:remove', name),
  browserToolStatus: () => ipcRenderer.invoke('browser:toolStatus'),
  browserInstallTool: () => ipcRenderer.invoke('browser:installTool'),
  channelsStatus: () => ipcRenderer.invoke('channels:status'),
  channelsSetEnabled: (enabled: boolean) => ipcRenderer.invoke('channels:setEnabled', enabled),
  channelsInstallTool: () => ipcRenderer.invoke('channels:installTool'),
  channelsBridgeStatus: () => ipcRenderer.invoke('channels:bridgeStatus'),
  channelsBridgeSetEnabled: (enabled: boolean) => ipcRenderer.invoke('channels:bridgeSetEnabled', enabled),
  channelsAdminOverview: () => ipcRenderer.invoke('channels:adminOverview'),
  channelsAdminOp: (channelId: string, op: 'start' | 'stop' | 'restart', accountId?: string) =>
    ipcRenderer.invoke('channels:adminOp', channelId, op, accountId),
  channelsRouteToDesktop: (channelId: string) => ipcRenderer.invoke('channels:routeToDesktop', channelId),
  channelsLoginStart: (channelId: string, accountId?: string) => ipcRenderer.invoke('channels:loginStart', channelId, accountId),
  channelsLoginStatus: (channelId: string, loginId: string) => ipcRenderer.invoke('channels:loginStatus', channelId, loginId),
  channelsLoginCancel: (channelId: string, loginId: string) => ipcRenderer.invoke('channels:loginCancel', channelId, loginId),
  notificationsTargets: () => ipcRenderer.invoke('notifications:targets'),
  notificationsSessionGet: (workspace: string, sessionId: string) => ipcRenderer.invoke('notifications:sessionGet', workspace, sessionId),
  notificationsSessionSet: (workspace: string, sessionId: string, enabled: boolean) =>
    ipcRenderer.invoke('notifications:sessionSet', workspace, sessionId, enabled),
  notificationsTest: () => ipcRenderer.invoke('notifications:test'),
  notificationsVerify: (workspace?: string, sessionId?: string) =>
    ipcRenderer.invoke('notifications:verify', workspace, sessionId),
  observationsList: () => ipcRenderer.invoke('observations:list'),
  observationsCancel: (watchId: string) => ipcRenderer.invoke('observations:cancel', watchId),
  onNotificationDelivery: (callback: (state: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('notifications:delivery', listener);
    return () => {
      ipcRenderer.removeListener('notifications:delivery', listener);
    };
  },
  onOpenSession: (callback: (payload: { workspace: string; sessionId: string }) => void) => {
    const listener = (_event: unknown, payload: { workspace: string; sessionId: string }) => callback(payload);
    ipcRenderer.on('notifications:openSession', listener);
    return () => {
      ipcRenderer.removeListener('notifications:openSession', listener);
    };
  },
  usageReport: (query: Record<string, unknown>) => ipcRenderer.invoke('usage:report', query),
  usageCloud: (range: string) => ipcRenderer.invoke('usage:cloud', range),
  plansList: () => ipcRenderer.invoke('plans:list'),
  plansRead: (id: string, force: boolean) => ipcRenderer.invoke('plans:read', id, force),
  usageTools: (range: string) => ipcRenderer.invoke('usage:tools', range),
  onUsageToolsUpdated: (callback: () => void) => {
    const listener = () => callback();
    ipcRenderer.on('usage:tools-updated', listener);
    return () => {
      ipcRenderer.removeListener('usage:tools-updated', listener);
    };
  },
  onUsageChanged: (callback: () => void) => {
    const listener = () => callback();
    ipcRenderer.on('usage:changed', listener);
    return () => {
      ipcRenderer.removeListener('usage:changed', listener);
    };
  },
  approvalsWaiting: () => ipcRenderer.invoke('approvals:waiting'),
  onApprovalsWaiting: (callback: (approvals: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('approvals:waiting', listener);
    return () => {
      ipcRenderer.removeListener('approvals:waiting', listener);
    };
  },
  onApprovalFocus: (callback: (payload: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('approvals:focus', listener);
    return () => {
      ipcRenderer.removeListener('approvals:focus', listener);
    };
  },
  runsLastResumed: () => ipcRenderer.invoke('runs:lastResumed'),
  onRunsResumed: (callback: (report: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('runs:resumed', listener);
    return () => {
      ipcRenderer.removeListener('runs:resumed', listener);
    };
  },
  updateStatus: () => ipcRenderer.invoke('update:status'),
  updateCheck: () => ipcRenderer.invoke('update:check'),
  updateDownload: () => ipcRenderer.invoke('update:download'),
  updateInstall: () => ipcRenderer.invoke('update:install'),
  updateRunningSessions: () => ipcRenderer.invoke('update:runningSessions'),
  updateNotesSeen: () => ipcRenderer.invoke('update:notesSeen'),
  pluginsList: () => ipcRenderer.invoke('plugins:list'),
  pluginsContributions: () => ipcRenderer.invoke('plugins:contributions'),
  pluginsInstallFolder: () => ipcRenderer.invoke('plugins:installFolder'),
  pluginsInstallZip: () => ipcRenderer.invoke('plugins:installZip'),
  pluginsEnable: (pluginId: string) => ipcRenderer.invoke('plugins:enable', pluginId),
  pluginsDisable: (pluginId: string) => ipcRenderer.invoke('plugins:disable', pluginId),
  pluginsGrant: (pluginId: string, capabilities: string[]) => ipcRenderer.invoke('plugins:grant', pluginId, capabilities),
  pluginsAuthorizeServices: (pluginId: string, input: { provides?: string[]; requires?: string[] }) =>
    ipcRenderer.invoke('plugins:authorizeServices', pluginId, input),
  pluginsRevoke: (pluginId: string) => ipcRenderer.invoke('plugins:revoke', pluginId),
  pluginsRemove: (pluginId: string) => ipcRenderer.invoke('plugins:remove', pluginId),
  pluginsSetSetting: (pluginId: string, key: string, value: string | number | boolean) =>
    ipcRenderer.invoke('plugins:setSetting', pluginId, key, value),
  pluginsRegistryInstall: (pluginId: string) => ipcRenderer.invoke('plugins:registryInstall', pluginId),
  pluginPageOpen: (request: { pluginId: string; pageId: string; workspace: string; bounds: { x: number; y: number; width: number; height: number }; artifactPath?: string }) =>
    ipcRenderer.invoke('pluginPage:open', request),
  pluginPageSetBounds: (token: string, bounds: { x: number; y: number; width: number; height: number }) =>
    ipcRenderer.invoke('pluginPage:setBounds', token, bounds),
  pluginPageClose: (token: string) => ipcRenderer.invoke('pluginPage:close', token),
  onPluginsChanged: (callback: () => void) => {
    const listener = () => callback();
    ipcRenderer.on('plugins:changed', listener);
    return () => {
      ipcRenderer.removeListener('plugins:changed', listener);
    };
  },
  onUpdateState: (callback: (state: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('update:state', listener);
    return () => {
      ipcRenderer.removeListener('update:state', listener);
    };
  },
  onBrowserState: (callback: (status: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('browser:state', listener);
    return () => {
      ipcRenderer.removeListener('browser:state', listener);
    };
  },
  info: () => ipcRenderer.invoke('app:info'),
  remoteServers: () => ipcRenderer.invoke('remote:servers'),
  remoteCapabilities: (serverUrl: string) => ipcRenderer.invoke('remote:capabilities', serverUrl),
  remoteAgents: (serverUrl: string, query: string, limit?: number) => ipcRenderer.invoke('remote:agents', serverUrl, query, limit),
  remoteSessions: (serverUrl: string, offset?: number, limit?: number) => ipcRenderer.invoke('remote:sessions', serverUrl, offset, limit),
  remoteCreate: (serverUrl: string, agentId: string) => ipcRenderer.invoke('remote:create', serverUrl, agentId),
  remoteFork: (serverUrl: string, sessionId: string, options?: Record<string, unknown>) =>
    ipcRenderer.invoke('remote:fork', serverUrl, sessionId, options),
  remoteSnapshot: (serverUrl: string, sessionId: string) => ipcRenderer.invoke('remote:snapshot', serverUrl, sessionId),
  remoteHistory: (serverUrl: string, sessionId: string, beforeSeq?: number | null, limit?: number) =>
    ipcRenderer.invoke('remote:history', serverUrl, sessionId, beforeSeq, limit),
  remoteSend: (serverUrl: string, sessionId: string, message: string, attachments?: unknown[]) => ipcRenderer.invoke('remote:send', serverUrl, sessionId, message, attachments),
  remoteUploadAttachment: (serverUrl: string, sessionId: string, filePath: string) =>
    ipcRenderer.invoke('remote:uploadAttachment', serverUrl, sessionId, filePath),
  remoteCancel: (serverUrl: string, sessionId: string) => ipcRenderer.invoke('remote:cancel', serverUrl, sessionId),
  remoteRename: (serverUrl: string, sessionId: string, title: string) => ipcRenderer.invoke('remote:rename', serverUrl, sessionId, title),
  remoteSubscribe: (serverUrl: string, sessionId: string) => ipcRenderer.invoke('remote:subscribe', serverUrl, sessionId),
  remoteUnsubscribe: (serverUrl: string, sessionId: string) => ipcRenderer.invoke('remote:unsubscribe', serverUrl, sessionId),
  onRemotePush: (callback: (payload: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('remote:push', listener);
    return () => {
      ipcRenderer.removeListener('remote:push', listener);
    };
  },
  getSettings: () => ipcRenderer.invoke('settings:get'),
  setSettings: (patch: Record<string, unknown>) => ipcRenderer.invoke('settings:set', patch),
  chatBackgroundPick: () => ipcRenderer.invoke('chatBackground:pick'),
  chatBackgroundClear: () => ipcRenderer.invoke('chatBackground:clear'),
  openPath: (workspace: string, relativePath: string) => ipcRenderer.invoke('shell:openPath', workspace, relativePath),
  revealPath: (workspace: string, relativePath: string) => ipcRenderer.invoke('shell:revealPath', workspace, relativePath),
  copyPath: (workspace: string, relativePath: string) => ipcRenderer.invoke('shell:copyPath', workspace, relativePath),
  copyImage: (input: { workspace?: string; relativePath?: string; dataUrl?: string }) => ipcRenderer.invoke('shell:copyImage', input),
  copyImageAt: (x: number, y: number) => ipcRenderer.invoke('shell:copyImageAt', x, y),
  saveFile: (input: { workspace?: string; relativePath?: string; dataUrl?: string; defaultName?: string }) => ipcRenderer.invoke('shell:saveFile', input),
  gitChanges: (workspace: string) => ipcRenderer.invoke('git:changes', workspace),
  gitDiff: (workspace: string, file: Record<string, unknown>) => ipcRenderer.invoke('git:diff', workspace, file),
  filesList: (workspace: string, directory: string) => ipcRenderer.invoke('files:list', workspace, directory),
  filesRead: (workspace: string, file: string) => ipcRenderer.invoke('files:read', workspace, file),
  filesSearch: (workspace: string, query: string) => ipcRenderer.invoke('files:search', workspace, query),
  terminalStart: (request: TerminalStartRequest) => ipcRenderer.invoke('terminal:start', request),
  terminalWrite: (id: string, data: string) => ipcRenderer.send('terminal:write', id, data),
  terminalResize: (id: string, cols: number, rows: number) => ipcRenderer.send('terminal:resize', id, cols, rows),
  terminalAck: (id: string, length: number) => ipcRenderer.send('terminal:ack', id, length),
  terminalKill: (id: string) => ipcRenderer.send('terminal:kill', id),
  onTerminalData: (callback: (event: TerminalData) => void) => {
    const listener = (_event: unknown, payload: TerminalData) => callback(payload);
    ipcRenderer.on('terminal:data', listener);
    return () => {
      ipcRenderer.removeListener('terminal:data', listener);
    };
  },
  onTerminalExit: (callback: (event: TerminalExit) => void) => {
    const listener = (_event: unknown, payload: TerminalExit) => callback(payload);
    ipcRenderer.on('terminal:exit', listener);
    return () => {
      ipcRenderer.removeListener('terminal:exit', listener);
    };
  },
  openExternal: (url: string) => ipcRenderer.invoke('shell:openExternal', url),
  artifactBase: (workspace: string) => ipcRenderer.invoke('artifacts:base', workspace),
  existingArtifacts: (workspace: string, relativePaths: string[]) => ipcRenderer.invoke('artifacts:existing', workspace, relativePaths),
  transcriptOpenBlob: (sessionId: string, path: string) => ipcRenderer.invoke('transcript:openBlob', sessionId, path),
  onEvent: (callback: (payload: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('engine:event', listener);
    return () => {
      ipcRenderer.removeListener('engine:event', listener);
    };
  },
  onLog: (callback: (payload: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('engine:log', listener);
    return () => {
      ipcRenderer.removeListener('engine:log', listener);
    };
  },
  onChannelState: (callback: (state: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('channels:state', listener);
    return () => {
      ipcRenderer.removeListener('channels:state', listener);
    };
  },
  onChannelSession: (callback: (event: unknown) => void) => {
    const listener = (_event: unknown, payload: unknown) => callback(payload);
    ipcRenderer.on('channels:session', listener);
    return () => {
      ipcRenderer.removeListener('channels:session', listener);
    };
  },
});
