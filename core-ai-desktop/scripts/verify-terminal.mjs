// Starts one shell with the packaged runtime and the packaged node-pty, the way the Terminal panel
// does. A missing binary, a lost executable bit or a wrong path would otherwise first show up on a
// user's machine. The app itself is not opened.
// Usage: node scripts/verify-terminal.mjs [path/to/app.app | path/to/win-unpacked]
import { spawnSync } from 'node:child_process';
import path from 'node:path';

const windows = process.platform === 'win32';
const release = path.resolve(import.meta.dirname, '..', 'release');
const app = path.resolve(process.argv[2] ?? path.join(release, windows ? 'win-unpacked' : 'mac-arm64/core-ai-desktop.app'));
const executable = path.join(app, windows ? 'core-ai-desktop.exe' : 'Contents/MacOS/core-ai-desktop');
// The same choice as TerminalService: on Windows node-pty is loaded from outside the archive.
const resources = path.join(app, windows ? 'resources' : 'Contents/Resources', windows ? 'app.asar.unpacked' : 'app.asar');
const shell = windows
  ? { file: 'powershell.exe', args: ['-NoLogo', '-NoProfile'], input: 'echo ok-$(40+2); exit 5\r' }
  : { file: '/bin/sh', args: [], input: 'echo ok-$((40+2)); exit 5\r' };

const probe = `
const pty = require(${JSON.stringify(path.join(resources, 'node_modules', 'node-pty'))});
const shell = pty.spawn(${JSON.stringify(shell.file)}, ${JSON.stringify(shell.args)}, { name: 'xterm-256color', cols: 80, rows: 24, cwd: process.cwd(), env: process.env });
let output = '';
shell.onData((data) => { output += data; });
const finish = (ok, detail) => { console.log(detail + '\\n' + JSON.stringify(output.slice(-600))); process.exit(ok ? 0 : 1); };
shell.onExit(({ exitCode }) => setTimeout(() => finish(exitCode === 5 && output.includes('ok-42'), 'shell exit ' + exitCode), 300));
setTimeout(() => finish(false, 'the shell did not end in time'), 45000);
shell.write(${JSON.stringify(shell.input)});
`;
const result = spawnSync(executable, ['-e', probe], { encoding: 'utf8', timeout: 60_000, env: { ...process.env, ELECTRON_RUN_AS_NODE: '1' } });
if (result.status !== 0) {
  console.error(`Terminal verification failed (${result.error?.message ?? `exit ${result.status ?? result.signal}`}).\n${result.stdout ?? ''}${result.stderr ?? ''}`);
  process.exit(1);
}
console.log(`A shell runs in the packaged app: ${app}`);
