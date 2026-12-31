// Bundles the desktop app with esbuild: main + preload (Electron, cjs), renderer (browser, iife)
// and the engine client for the node:test suite. No watch mode: `npm start` rebuilds first.
import { build } from 'esbuild';
import { chmodSync, copyFileSync, existsSync, mkdirSync, readFileSync, rmSync } from 'node:fs';
import { readChangelog } from './changelog.mjs';

// VERSION is the release's single source of truth (packaging reads it too, see electron-builder.cjs).
const version = readFileSync('VERSION', 'utf8').trim();

rmSync('dist', { recursive: true, force: true });
mkdirSync('dist/renderer', { recursive: true });
mkdirSync('dist/test', { recursive: true });

const shared = {
  bundle: true,
  sourcemap: true,
  logLevel: 'warning',
  define: { __APP_VERSION__: JSON.stringify(version), __CHANGELOG__: JSON.stringify(readChangelog()) },
};

const targets = [
  { entryPoints: ['src/main/main.ts'], outfile: 'dist/main.js', platform: 'node', target: 'node20', format: 'cjs', external: ['electron', 'node-pty'] },
  { entryPoints: ['src/main/toolUsage/worker.ts'], outfile: 'dist/toolUsageWorker.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/preload/preload.ts'], outfile: 'dist/preload.js', platform: 'node', target: 'node20', format: 'cjs', external: ['electron'] },
  { entryPoints: ['src/preload/pluginPagePreload.ts'], outfile: 'dist/pluginPagePreload.js', platform: 'node', target: 'node20', format: 'cjs', external: ['electron'] },
  { entryPoints: ['src/main/engine/RpcClient.ts'], outfile: 'dist/test/rpcClient.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/engine/EngineSupervisor.ts'], outfile: 'dist/test/engineSupervisor.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/mcp/mcpService.ts'], outfile: 'dist/test/mcpService.js', platform: 'node', target: 'node20', format: 'cjs', external: ['electron'] },
  { entryPoints: ['src/main/mcp/mcpSanitizer.ts'], outfile: 'dist/test/mcpSanitizer.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/schedule/ScheduleWaker.ts'], outfile: 'dist/test/scheduleWaker.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/sessions/RunLedger.ts'], outfile: 'dist/test/runLedger.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/sessions/RunResumer.ts'], outfile: 'dist/test/runResumer.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/sessions/sessionDirs.ts'], outfile: 'dist/test/sessionDirs.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/sessions/ProjectList.ts'], outfile: 'dist/test/projectList.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/sessions/ArchivedSessions.ts'], outfile: 'dist/test/archivedSessions.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/browser/CdpBridge.ts'], outfile: 'dist/test/cdpBridge.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/browser/BrowserManager.ts'], outfile: 'dist/test/browserManager.js', platform: 'node', target: 'node20', format: 'cjs', external: ['electron'] },
  { entryPoints: ['src/main/computer/managedSkill.ts'], outfile: 'dist/test/managedSkill.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/skills/BuiltinSkills.ts'], outfile: 'dist/test/builtinSkills.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/skills/RuntimeTools.ts'], outfile: 'dist/test/runtimeTools.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/ChannelBridge.ts'], outfile: 'dist/test/channelBridge.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/OriginStore.ts'], outfile: 'dist/test/originStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/observations/WatchStore.ts'], outfile: 'dist/test/watchStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/observations/SubscriptionService.ts'], outfile: 'dist/test/subscriptionService.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/OcgClient.ts'], outfile: 'dist/test/ocgClient.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/OcgCli.ts'], outfile: 'dist/test/ocgCli.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/notifications/CompletionNotifier.ts'], outfile: 'dist/test/completionNotifier.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/notifications/SystemNotifier.ts'], outfile: 'dist/test/systemNotifier.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/notifications/ApprovalNotifier.ts'], outfile: 'dist/test/approvalNotifier.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/thinkingMenu.ts'], outfile: 'dist/test/thinkingMenu.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/modelDefaults.ts'], outfile: 'dist/test/modelDefaults.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/providers/ProviderStore.ts'], outfile: 'dist/test/providerStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/providers/ProviderProbe.ts'], outfile: 'dist/test/providerProbe.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/notifications.ts'], outfile: 'dist/test/notifications.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/OcgRouting.ts'], outfile: 'dist/test/ocgRouting.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/OcgConfig.ts'], outfile: 'dist/test/ocgConfig.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/channels/Bindings.ts'], outfile: 'dist/test/bindings.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/computer/CuaManager.ts'], outfile: 'dist/test/cuaManager.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/attachments/AttachmentStager.ts'], outfile: 'dist/test/attachmentStager.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/artifacts/artifactPath.ts'], outfile: 'dist/test/artifactPath.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/artifacts/imageActions.ts'], outfile: 'dist/test/imageActions.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/imageZoom.ts'], outfile: 'dist/test/imageZoom.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/inlineArtifacts.ts'], outfile: 'dist/test/inlineArtifacts.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/imageViewer.ts'], outfile: 'dist/test/imageViewer.js', platform: 'browser', target: 'chrome120', format: 'iife', globalName: 'CoreAiImageViewer' },
  { entryPoints: ['src/main/auth/AuthStore.ts'], outfile: 'dist/test/authStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/auth/LoginCallback.ts'], outfile: 'dist/test/loginCallback.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/remote/RemoteConversationClient.ts'], outfile: 'dist/test/remoteConversation.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/home/HomeDataClient.ts'], outfile: 'dist/test/homeData.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/usage/UsageStore.ts'], outfile: 'dist/test/usageStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/usage/UsageTracker.ts'], outfile: 'dist/test/usageTracker.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/toolUsage/ToolUsageLedger.ts'], outfile: 'dist/test/toolUsageLedger.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/toolUsage/ToolUsageClient.ts'], outfile: 'dist/test/toolUsageClient.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plans/planReaders.ts'], outfile: 'dist/test/planReaders.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plans/PlanQuotaService.ts'], outfile: 'dist/test/planQuotaService.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plans/cliSession.ts'], outfile: 'dist/test/cliSession.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/planQuota.ts'], outfile: 'dist/test/planQuota.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/usage.ts'], outfile: 'dist/test/usage.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/releaseNotes.ts'], outfile: 'dist/test/releaseNotes.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/window/WindowParker.ts'], outfile: 'dist/test/windowParker.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/update/UpdateService.ts'], outfile: 'dist/test/updateService.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/update/MacAutoUpdate.ts'], outfile: 'dist/test/macAutoUpdate.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/update/CliUpdate.ts'], outfile: 'dist/test/cliUpdate.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/composerCollapse.ts'], outfile: 'dist/test/composerCollapse.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/scrollFollow.ts'], outfile: 'dist/test/scrollFollow.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/composerKeyboard.ts'], outfile: 'dist/test/composerKeyboard.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/pastedFiles.ts'], outfile: 'dist/test/pastedFiles.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/voice.ts'], outfile: 'dist/test/voice.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/sessionSurfaces.ts'], outfile: 'dist/test/sessionSurfaces.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/localPaths.ts'], outfile: 'dist/test/localPaths.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/artifactList.ts'], outfile: 'dist/test/artifactList.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/richCard.ts'], outfile: 'dist/test/richCard.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/pluginManifest.ts'], outfile: 'dist/test/pluginManifest.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/protocolSchemes.ts'], outfile: 'dist/test/protocolSchemes.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/chatBackground.ts'], outfile: 'dist/test/chatBackground.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/linkTarget.ts'], outfile: 'dist/test/linkTarget.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/shared/themes.ts'], outfile: 'dist/test/themes.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/sessions/WaitingApprovals.ts'], outfile: 'dist/test/WaitingApprovals.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/christmas.ts'], outfile: 'dist/test/christmas.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/sidebarPolicy.ts'], outfile: 'dist/test/sidebarPolicy.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/projectTree.ts'], outfile: 'dist/test/projectTree.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/remoteMedia.ts'], outfile: 'dist/test/remoteMedia.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/chat/chatBackgroundStore.ts'], outfile: 'dist/test/chatBackgroundStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/zip.ts'], outfile: 'dist/test/pluginZip.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/pluginStore.ts'], outfile: 'dist/test/pluginStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/PluginHost.ts'], outfile: 'dist/test/pluginHost.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/PluginPageHost.ts'], outfile: 'dist/test/pluginPageHost.js', platform: 'node', target: 'node20', format: 'cjs', external: ['electron'] },
  { entryPoints: ['src/main/plugins/workspaceTrust.ts'], outfile: 'dist/test/workspaceTrust.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/pluginPagePaths.ts'], outfile: 'dist/test/pluginPagePaths.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/pluginTerminal.ts'], outfile: 'dist/test/pluginTerminal.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/plugins/registryClient.ts'], outfile: 'dist/test/registryClient.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/pluginView.ts'], outfile: 'dist/test/pluginView.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/transcript/reducer.ts'], outfile: 'dist/test/transcript.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/transcript/selectors.ts'], outfile: 'dist/test/transcriptSelectors.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/chat/transcriptView.ts'], outfile: 'dist/test/transcriptView.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/transcript/classify.ts'], outfile: 'dist/test/transcriptClassify.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/transcript/time.ts'], outfile: 'dist/test/transcriptTime.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/trace/traceModel.ts'], outfile: 'dist/test/traceModel.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/trace/traceRows.ts'], outfile: 'dist/test/traceRows.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/trace/traceTimeline.ts'], outfile: 'dist/test/traceTimeline.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/trace/traceStore.ts'], outfile: 'dist/test/traceStore.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/trace/traceFormat.ts'], outfile: 'dist/test/traceFormat.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/panels/GitChanges.ts'], outfile: 'dist/test/gitChanges.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/panels/WorkspaceFiles.ts'], outfile: 'dist/test/workspaceFiles.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/panels/TerminalService.ts'], outfile: 'dist/test/terminalService.js', platform: 'node', target: 'node20', format: 'cjs', external: ['node-pty'] },
  { entryPoints: ['src/shared/workspaceFiles.ts'], outfile: 'dist/test/rankPaths.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/panels/diffModel.ts'], outfile: 'dist/test/diffModel.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/panels/sessionEdits.ts'], outfile: 'dist/test/sessionEdits.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/panels/panelTools.ts'], outfile: 'dist/test/panelTools.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/chatgpt/ChatGptPlan.ts'], outfile: 'dist/test/chatGptPlan.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/chatgpt/ChatGptAccounts.ts'], outfile: 'dist/test/chatGptAccounts.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/chatgpt/idToken.ts'], outfile: 'dist/test/idToken.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/chatgpt/endpoints.ts'], outfile: 'dist/test/chatGptEndpoints.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/antigravity/Antigravity.ts'], outfile: 'dist/test/antigravity.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/main/antigravity/agySignIn.ts'], outfile: 'dist/test/agySignIn.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/modelMenu.ts'], outfile: 'dist/test/modelMenu.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/remoteProtocol.ts'], outfile: 'dist/test/remoteProtocol.js', platform: 'node', target: 'node20', format: 'cjs' },
  { entryPoints: ['src/renderer/app.ts'], outfile: 'dist/renderer/app.js', platform: 'browser', target: 'chrome120', format: 'iife' },
];

for (const target of targets) {
  await build({ ...shared, ...target });
}

copyFileSync('src/renderer/index.html', 'dist/renderer/index.html');
copyFileSync('src/renderer/styles.css', 'dist/renderer/styles.css');
copyFileSync('node_modules/@xterm/xterm/css/xterm.css', 'dist/renderer/xterm.css');
// node-pty publishes this helper without its executable bit, and every shell start fails without it.
for (const arch of ['arm64', 'x64']) {
  const helper = `node_modules/node-pty/prebuilds/darwin-${arch}/spawn-helper`;
  if (process.platform === 'darwin' && existsSync(helper)) chmodSync(helper, 0o755);
}
copyFileSync('src/assets/logo.svg', 'dist/renderer/logo.svg');
copyFileSync('src/assets/logo-light.svg', 'dist/renderer/logo-light.svg');
copyFileSync('src/assets/chatgpt-logo-black.svg', 'dist/renderer/chatgpt-logo-black.svg');
copyFileSync('src/assets/chatgpt-logo-white.svg', 'dist/renderer/chatgpt-logo-white.svg');
copyFileSync('src/assets/logo-christmas.svg', 'dist/renderer/logo-christmas.svg');
copyFileSync('src/assets/logo-light-christmas.svg', 'dist/renderer/logo-light-christmas.svg');
copyFileSync('src/assets/logo.png', 'dist/logo.png');
copyFileSync('src/assets/trayTemplate.png', 'dist/trayTemplate.png');
copyFileSync('src/assets/trayTemplate@2x.png', 'dist/trayTemplate@2x.png');
