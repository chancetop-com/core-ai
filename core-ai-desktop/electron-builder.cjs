// Electron packaging config (electron-builder auto-loads electron-builder.cjs).
//
// Keep the .cjs extension: cmd.exe resolves a bare `electron-builder` command against the project
// directory first, and a file named electron-builder.js would be "executed" through the .js file
// association (Notepad++, WScript) instead of node_modules/.bin/electron-builder.cmd. `.cjs` is not
// in PATHEXT, so the collision cannot happen.
//
// Version policy: core-ai-desktop/VERSION is the single source of truth; package.json keeps a 0.0.0
// placeholder. The real version is injected via extraMetadata, which lands in the packed app's
// package.json (app.getVersion), the artifact/installer metadata and the update feed files — so a
// release can never disagree with its VERSION.
const { existsSync, readFileSync } = require('node:fs');
const path = require('node:path');

const version = readFileSync(path.join(__dirname, 'VERSION'), 'utf8').trim();
// The pinned engine (scripts/stage-engine.mjs) is staged per release build; local dev builds may skip it.
const engineDir = path.join(__dirname, 'engine');
// Vendored agent skills the app installs itself (e.g. gui-automation for computer use).
const skillsDir = path.join(__dirname, 'skills');

const hasMacSigning = Boolean(process.env.CSC_NAME || process.env.CSC_LINK || process.env.CSC_KEYCHAIN);
const hasMacNotarize = Boolean(
  (process.env.APPLE_API_KEY && process.env.APPLE_API_KEY_ID && process.env.APPLE_API_ISSUER)
  || (process.env.APPLE_ID && process.env.APPLE_APP_SPECIFIC_PASSWORD && process.env.APPLE_TEAM_ID),
);

// node-pty ships sources, debug symbols and binaries for every platform; only its JavaScript and the
// binaries of the target platform are needed. The whole list is given per platform on purpose: a
// platform list made of exclusions alone counts as "everything", which packs the entire project.
const appFiles = (unusedBinaries) => [
  'dist/**/*',
  '!dist/test/**',
  '!**/node_modules/node-addon-api/**',
  '!**/node_modules/node-pty/{deps,scripts,src,third_party,typings}/**',
  '!**/node_modules/node-pty/**/*.pdb',
  `!**/node_modules/node-pty/prebuilds/${unusedBinaries}/**`,
];

module.exports = {
  // appId is the install identity (NSIS uninstall GUID, shortcut AppUserModelID, mac bundle id) and
  // stays stable across renames; productName is the displayed name (installer, shortcut, exe, taskbar).
  appId: 'com.chancetop.core-ai',
  productName: 'core-ai-desktop',
  artifactName: 'core-ai-desktop-${os}-${arch}.${ext}',
  directories: { output: 'release' },
  // The shell helper is started as a program of its own, which is impossible from inside the archive.
  asarUnpack: ['**/node_modules/node-pty/**'],
  // Its prebuilt binaries work with every Electron version. Rebuilding needs a C++ toolchain.
  npmRebuild: false,
  extraMetadata: { version },
  // Generates latest.yml / latest-mac.yml for the update feed; CI passes --publish never and the
  // release job uploads the files itself (the repo latest slot stays with the CLI).
  publish: [{ provider: 'github', owner: 'chancetop-com', repo: 'core-ai' }],
  extraResources: [
    ...(existsSync(engineDir) ? [{ from: 'engine', to: 'engine' }] : []),
    ...(existsSync(skillsDir) ? [{ from: 'skills', to: 'skills' }] : []),
  ],
  win: {
    target: [{ target: 'nsis', arch: ['x64'] }],
    icon: 'src/assets/logo.png',
    files: appFiles('{darwin-*,win32-arm64}'),
  },
  nsis: {
    oneClick: false,
    allowToChangeInstallationDirectory: true,
  },
  mac: {
    identity: process.env.CSC_NAME || ((process.env.CSC_LINK || process.env.CSC_KEYCHAIN) ? undefined : '-'),
    forceCodeSigning: true,
    hardenedRuntime: true,
    gatekeeperAssess: false,
    entitlements: 'scripts/entitlements.mac.plist',
    entitlementsInherit: 'scripts/entitlements.mac.plist',
    notarize: hasMacSigning && hasMacNotarize,
    extendInfo: {
      NSMicrophoneUsageDescription: 'Core AI Desktop uses the microphone for voice input in chat.',
      NSAppTransportSecurity: {
        NSAllowsLocalNetworking: true,
      },
    },
    // The CLI ships a single darwin (arm64) engine today, so the mac package is arm64 only.
    target: [
      { target: 'dmg', arch: ['arm64'] },
      { target: 'zip', arch: ['arm64'] },
    ],
    icon: 'src/assets/logo.png',
    category: 'public.app-category.developer-tools',
    files: appFiles('{win32-*,darwin-x64}'),
  },
};
