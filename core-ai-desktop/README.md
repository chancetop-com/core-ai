# Desktop builds

`core-ai-desktop` is the Electron desktop client for Core AI: local agent sessions in a
lightweight GUI, backed by a pinned CLI engine. The [Desktop guide](../docs/en/desktop.md)
(中文: [桌面端上手](../docs/cn/desktop.md)) covers the user-facing side; this page covers
building and packaging the app.

```sh
npm ci
npm test
npm run check
npm run stage:engine
npm run dist
```

## Release notes

`CHANGELOG.md` holds what the app tells people about each release. Add a line under
`## Unreleased` with every change people will notice. When you bump `VERSION`, rename that
heading to `## <version> (<yyyy-mm-dd>)` and start a new `## Unreleased` with the next change.

The build puts the file into the app: a card shows the changes once after an update, and
**Settings → About & Diagnostics** lists the history. The release workflow puts the section
on the GitHub release, which is where older versions read what an update brings. `npm test`
and the release workflow fail when the version being released has no section.

## macOS previews

Use `npm run dist` to build both the DMG and ZIP. Its `postdist` step verifies
their sizes and SHA-512 checksums, then puts the DMG first in `latest-mac.yml`.
The top-level `path` and `sha512` still describe the ZIP. Clients through
0.1.122 use the first Mac asset returned by GitHub and the first checksum in
the feed. After publishing, check that GitHub lists the DMG first for arm64.
Newer clients look up the checksum by installer filename.

The Mac package targets Apple Silicon. Without `CSC_NAME` or `CSC_LINK`, the build
uses an ad-hoc signature with Hardened Runtime enabled. Signing is required so
the packaged app does not retain Electron's invalid pre-packaging signature.

Run `npm run verify:mac` after packaging. It checks the app and bundled engine
signatures, starts the Electron runtime, and checks the engine version. To check
an installed or mounted copy, pass its app path:

```sh
npm run verify:mac -- /Applications/core-ai-desktop.app
```

Ad-hoc signing does not establish an Apple developer identity or notarize the
app. Downloads remain previews and may require approval in System Settings >
Privacy & Security > Open Anyway. See [Apple's instructions](https://support.apple.com/102445).

For distribution without that exception, configure a Developer ID Application
certificate through electron-builder's `CSC_LINK` / `CSC_KEY_PASSWORD` or
`CSC_NAME`, supply Apple notarization credentials, and verify the notarized
download on a clean Mac before making the release stable. An explicitly
configured certificate that cannot be used fails the build instead of silently
producing an unsigned package.
