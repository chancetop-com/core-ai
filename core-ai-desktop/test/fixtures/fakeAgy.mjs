#!/usr/bin/env node
// Stands in for the Antigravity CLI: the commands core-ai runs, answered the way agy 1.6.4 was recorded
// answering them. What it is asked goes to log.jsonl in FAKE_AGY_DIR; `signed-in` there is its sign-in.
import { appendFileSync, existsSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import readline from 'node:readline';

const dir = process.env.FAKE_AGY_DIR ?? path.dirname(process.argv[1]);
const args = process.argv.slice(2);
const at = (name) => path.join(dir, name);
const log = (entry) => appendFileSync(at('log.jsonl'), `${JSON.stringify(entry)}\n`);
const signedIn = () => existsSync(at('signed-in'));
const MODELS = [['gemini-4-neon-high', 'Gemini Neon (High)'], ['claude-opus-5-5-high', 'Claude Opus 5.5 (High)']];

const command = args.join(' ');
if (command !== 'acp') log({ command, leaked: Object.keys(process.env).filter((name) => /TOKEN|API_KEY/.test(name) && name.startsWith('CORE_AI_')) });
if (command === 'login --status') {
  if (signedIn()) console.log('Signed in as someone@example.com (Google OAuth).');
  else console.error("Error: not signed in; run 'agy login' to sign in");
  process.exit(signedIn() ? 0 : 1);
} else if (command === 'login --no-browser') {
  console.log('Open this URL in a browser to sign in with Google:\n\n  https://accounts.google.com/o/oauth2/auth?state=test\n\nPaste the authorization code (or full callback URL) and press Enter:');
  readline.createInterface({ input: process.stdin }).once('line', (code) => {
    if (code !== 'good-code') {
      console.error('Error: the authorization code was not accepted');
      process.exit(1);
    }
    writeFileSync(at('signed-in'), '');
    process.exit(0);
  });
} else if (command === 'models') {
  console.log(`Fetching available models...\n${MODELS.map((model) => model.join('\t')).join('\n')}`);
} else if (command === 'acp') {
  serve();
} else {
  process.exit(2);
}

function serve() {
  const send = (message) => process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', ...message })}\n`);
  const update = (value) => send({ method: 'session/update', params: { sessionId: 'conversation-1', update: value } });
  const say = (text, step) => update({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text }, messageId: `step-${step}` });
  const waiting = new Map();
  let cwd = null;
  let cancelled = () => undefined;
  let step = 0;
  log({ started: true, coreAiEnv: Object.keys(process.env).filter((name) => name.startsWith('CORE_AI_')) });

  const ask = (toolCall) => new Promise((resolve) => {
    const id = `ask-${++step}`;
    waiting.set(id, (answer) => resolve(answer.outcome.outcome === 'selected' ? answer.outcome.optionId : 'cancelled'));
    send({ id, method: 'session/request_permission', params: { sessionId: 'conversation-1', toolCall, options: [
      { optionId: 'allow', name: 'Allow', kind: 'allow_once' }, { optionId: 'deny', name: 'Deny', kind: 'reject_once' }] } });
  });

  async function edit(file) {
    const target = path.join(cwd, file);
    const before = readFileSync(target, 'utf8');
    const call = { toolCallId: `call-${++step}`, name: 'edit_file', kind: 'edit', title: `File ${file}`, rawInput: { Path: target, Target: 'hello', Replacement: 'bye' } };
    update({ sessionUpdate: 'tool_call', status: 'in_progress', ...call });
    const answer = await ask({ ...call, status: 'pending' });
    if (answer !== 'allow') {
      update({ sessionUpdate: 'tool_call_update', status: 'failed', rawOutput: 'user denied permission', ...call });
      return answer;
    }
    writeFileSync(target, before.replace('hello', 'bye'));
    update({ sessionUpdate: 'tool_call_update', status: 'completed', rawOutput: {}, content: [{ type: 'diff', path: target, oldText: 'hello', newText: 'bye' }], ...call });
    return answer;
  }

  async function answer(text) {
    if (/edit/i.test(text)) say((await edit('notes.txt')) === 'allow' ? 'Edited the notes.' : 'I left the notes alone.', ++step);
    else if (/slow/i.test(text)) {
      say('Working on it', ++step);
      await new Promise((resolve) => { cancelled = resolve; });
      return 'cancelled';
    } else if (/quota/i.test(text)) say('\n\u26a0 Weekly quota reached. Upgrade for higher limits. Resets in 2h30m0s.\n', ++step);
    else if (/crash/i.test(text)) process.exit(1);
    else {
      update({ sessionUpdate: 'agent_thought_chunk', content: { type: 'text', text: 'Thinking about it.' }, messageId: `step-${++step}` });
      say(`You said: ${text}`, ++step);
    }
    return 'end_turn';
  }

  readline.createInterface({ input: process.stdin }).on('line', async (line) => {
    const { id, method, params, result } = JSON.parse(line);
    if (!method) {
      waiting.get(id)?.(result);
      return;
    }
    log({ method, params });
    if (method === 'initialize') send({ id, result: { protocolVersion: 1, agentInfo: { name: 'Antigravity ACP Server', version: '1.6.4' } } });
    else if (method === 'session/new' || method === 'session/resume') {
      if (!signedIn()) return send({ id, error: { code: -32000, message: 'Authentication required' } });
      cwd = params.cwd;
      send({ id, result: { sessionId: 'conversation-1', models: { currentModelId: MODELS[0][0], availableModels: MODELS.map(([modelId, name]) => ({ modelId, name })) } } });
    } else if (method === 'session/set_model') send({ id, result: {} });
    else if (method === 'session/cancel') cancelled();
    else if (method === 'session/prompt') {
      const stopReason = await answer(params.prompt.map((block) => block.text ?? '').join(' '));
      send({ id, result: { stopReason, usage: { inputTokens: 100, outputTokens: 20, cachedReadTokens: 300, cachedWriteTokens: 0, thoughtTokens: 5, totalTokens: 420 } } });
    } else if (id !== undefined) send({ id, error: { code: -32601, message: 'unknown method' } });
  }).on('close', () => process.exit(0));
}
