// Runs a vendor CLI once, optionally talking line-delimited JSON over its stdio, and always ends it.
import { spawn } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { augmentedProcessEnv, launchSpec } from '../skills/RuntimeTools';

export interface CliResult {
  /** Null when the process was killed or never started. */
  code: number | null;
  stdout: string;
  stderr: string;
  timedOut: boolean;
}

export interface CliConversation {
  /** Lines to write as soon as the process starts. */
  open: string[];
  /** Answers one output line; return 'done' to end the session. */
  onLine: (line: string) => string[] | 'done';
}

export type CliRunner = (file: string, args: string[], timeoutMs: number, conversation?: CliConversation) => Promise<CliResult>;

const EXIT_GRACE_MS = 2_000;
const MAX_OUTPUT_CHARS = 4 * 1024 * 1024;

export const runCli: CliRunner = (file, args, timeoutMs, conversation) => new Promise((resolve) => {
  const spec = launchSpec(file, args);
  // A neutral directory: these reads are about the account, not about any project.
  const child = spawn(spec.command, spec.args, {
    cwd: os.tmpdir(),
    env: augmentedProcessEnv([path.dirname(file)]),
    windowsHide: true,
    windowsVerbatimArguments: spec.verbatim,
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  const result: CliResult = { code: null, stdout: '', stderr: '', timedOut: false };
  let pending = '';
  let ending = false;
  let grace: NodeJS.Timeout | null = null;
  const timeout = setTimeout(() => {
    result.timedOut = true;
    child.kill('SIGKILL');
  }, timeoutMs);
  const end = (): void => {
    if (ending) return;
    ending = true;
    child.stdin.end();
    // A server exits when its stdin closes; one that does not has already given its answer.
    if (conversation) grace = setTimeout(() => child.kill('SIGKILL'), EXIT_GRACE_MS);
  };
  const finish = (code: number | null): void => {
    clearTimeout(timeout);
    if (grace) clearTimeout(grace);
    resolve({ ...result, code });
  };

  child.stdin.on('error', () => undefined);
  child.stdout.setEncoding('utf8');
  child.stderr.setEncoding('utf8');
  child.stdout.on('data', (chunk: string) => {
    if (result.stdout.length < MAX_OUTPUT_CHARS) result.stdout += chunk;
    if (!conversation || ending) return;
    pending += chunk;
    const lines = pending.split('\n');
    pending = lines.pop() ?? '';
    for (const line of lines) {
      if (!line.trim()) continue;
      const answer = conversation.onLine(line);
      if (answer === 'done') {
        end();
        return;
      }
      for (const reply of answer) child.stdin.write(`${reply}\n`);
    }
  });
  child.stderr.on('data', (chunk: string) => {
    if (result.stderr.length < MAX_OUTPUT_CHARS) result.stderr += chunk;
  });
  child.once('error', (error) => {
    result.stderr ||= error.message;
    finish(null);
  });
  child.once('close', finish);

  if (conversation) for (const line of conversation.open) child.stdin.write(`${line}\n`);
  else end();
});
