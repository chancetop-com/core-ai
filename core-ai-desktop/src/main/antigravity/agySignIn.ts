// Lets agy sign itself in: `agy login --no-browser` prints Google's page, and takes the code the user gets
// there on its standard input. The code only passes through; agy exchanges it and keeps the result.
import { spawn } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { augmentedProcessEnv, launchSpec } from '../skills/RuntimeTools';

/** Google's page stays usable for some minutes. */
const DEADLINE_MS = 10 * 60_000;
const SIGN_IN_HOSTS = ['google.com', 'antigravity.google'];

export interface SignInAttempt {
  /** Null when agy signed in, otherwise what it said. */
  done: Promise<string | null>;
  submit(code: string): void;
  cancel(): void;
}

export function startAgySignIn(file: string, onPage: (url: string) => void): SignInAttempt {
  const spec = launchSpec(file, ['login', '--no-browser']);
  const child = spawn(spec.command, spec.args, {
    cwd: os.tmpdir(),
    env: { ...augmentedProcessEnv([path.dirname(file)]), AGY_CLI_DISABLE_AUTO_UPDATE: 'true' },
    windowsHide: true,
    windowsVerbatimArguments: spec.verbatim,
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  let output = '';
  let opened = false;
  let ended: string | null = null;
  const stop = (reason: string): void => {
    ended ??= reason;
    child.kill();
  };
  const deadline = setTimeout(() => stop('The sign-in took too long. Try again.'), DEADLINE_MS);
  const read = (chunk: string): void => {
    output = `${output}${chunk}`.slice(-8_000);
    const url = opened ? null : signInPage(output);
    if (!url) return;
    opened = true;
    onPage(url);
  };
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8');
    stream.on('data', read);
  }
  child.stdin.on('error', () => undefined);
  const done = new Promise<string | null>((resolve) => {
    const finish = (message: string | null): void => {
      clearTimeout(deadline);
      resolve(message);
    };
    child.once('error', (error) => finish(error.message));
    child.once('close', (code) => finish(ended ?? (code === 0 ? null : lastLine(output))));
  });
  return {
    done,
    submit: (code) => void child.stdin.write(`${code.replace(/\s+/g, '')}\n`),
    cancel: () => stop('Sign-in cancelled.'),
  };
}

/** The page is opened in the user's browser, so it has to be Google's. The line must be complete. */
export function signInPage(output: string): string | null {
  const match = /(https:\/\/\S+)\s/.exec(output);
  if (!match || !URL.canParse(match[1])) return null;
  const { hostname } = new URL(match[1]);
  return SIGN_IN_HOSTS.some((host) => hostname === host || hostname.endsWith(`.${host}`)) ? match[1] : null;
}

function lastLine(output: string): string {
  const lines = output.split('\n').map((line) => line.trim()).filter((line) => line && !line.startsWith('https://') && !line.startsWith('Paste the '));
  return (lines.pop() ?? 'Antigravity could not sign in.').replace(/^Error:\s*/, '').slice(0, 300);
}
