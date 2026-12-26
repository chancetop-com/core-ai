// Scripted app-server for the sidebar smokes. It keeps sessions where the real engine does, so the app's own
// disk reads and the engine's answers describe the same conversations. A project with a `.slow` file starts its
// engine that many milliseconds late.
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';

const workspace = process.argv[process.argv.indexOf('--workspace') + 1];
const dir = path.join(os.homedir(), '.core-ai', 'sessions', path.basename(workspace));
const titlesFile = path.join(dir, 'titles.json');
const send = (frame) => process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', ...frame })}\n`);
const running = new Set();
const slowFile = path.join(workspace, '.slow');
const startDelay = existsSync(slowFile) ? Number(readFileSync(slowFile, 'utf8')) : 0;
const schedulesFile = path.join(os.homedir(), '.core-ai', 'schedules.json');
const tasks = () => (existsSync(schedulesFile) ? JSON.parse(readFileSync(schedulesFile, 'utf8')) : []);
let created = 0;

const titles = () => (existsSync(titlesFile) ? JSON.parse(readFileSync(titlesFile, 'utf8')) : {});
const fileOf = (sessionId) => path.join(dir, `${sessionId}.data`);

function setStatus(sessionId, status) {
  if (status === 'running') running.add(sessionId);
  else running.delete(sessionId);
  send({ method: 'session/event', params: { sessionId, event: { type: 'status_change', sessionId, status: status.toUpperCase() } } });
}

function save(sessionId, message) {
  mkdirSync(dir, { recursive: true });
  const messages = existsSync(fileOf(sessionId)) ? JSON.parse(readFileSync(fileOf(sessionId), 'utf8')).messages : [];
  writeFileSync(fileOf(sessionId), JSON.stringify({ messages: [...messages, { role: 'user', content: [{ type: 'TEXT', text: message }] }] }));
}

function list({ limit = 50, cursor = '0' }) {
  const names = existsSync(dir) ? readdirSync(dir).filter((name) => name.endsWith('.data')) : [];
  const rows = names.map((name) => ({ name, at: statSync(path.join(dir, name)).mtimeMs })).sort((a, b) => b.at - a.at).map(({ name, at }) => {
    const sessionId = name.slice(0, -5);
    const first = JSON.parse(readFileSync(path.join(dir, name), 'utf8')).messages[0].content[0].text;
    return { sessionId, title: titles()[sessionId] ?? first, updatedAt: new Date(at).toISOString(), status: running.has(sessionId) ? 'running' : 'idle' };
  });
  const end = Number(cursor) + limit;
  return { sessions: rows.slice(Number(cursor), end), ...end < rows.length ? { nextCursor: String(end) } : {} };
}

const methods = {
  initialize: () => ({ protocolVersion: '1.0', engineVersion: 'fake', capabilities: ['transcript'], trustState: { state: 'trusted', key: 'k', workspaceKey: 'k', fingerprint: 'f', hasExecutableInputs: false, reason: null, engineRestricted: false } }),
  'session/list': list,
  'session/create': () => ({ sessionId: `new-${++created}` }),
  'session/resume': ({ sessionId }) => ({ sessionId, status: running.has(sessionId) ? 'running' : 'idle' }),
  'session/rename': ({ sessionId, title }) => {
    writeFileSync(titlesFile, JSON.stringify({ ...titles(), [sessionId]: title }));
    return { sessionId };
  },
  'session/delete': ({ sessionIds }) => {
    for (const sessionId of sessionIds) rmSync(fileOf(sessionId), { force: true });
    return { deleted: sessionIds };
  },
  // "wait" keeps the turn running until it is cancelled.
  'session/send': ({ sessionId, parts }) => {
    const said = parts.map((part) => part.text ?? '').join(' ');
    save(sessionId, said);
    setTimeout(() => {
      setStatus(sessionId, 'running');
      if (!said.includes('wait')) setTimeout(() => setStatus(sessionId, 'idle'), 100);
    }, 20);
    return {};
  },
  'session/cancel': ({ sessionId }) => {
    setStatus(sessionId, 'idle');
    return {};
  },
  'schedules/list': () => ({ tasks: tasks() }),
  'schedules/get': ({ id }) => ({ task: tasks().find((task) => task.id === id), runs: [] }),
  'model/list': () => ({ models: [], connections: [] }),
  'artifacts/list': () => ({ files: [] }),
};

readline.createInterface({ input: process.stdin }).on('line', (line) => {
  const { id, method, params } = JSON.parse(line);
  const answer = () => {
    send({ id, result: methods[method]?.(params ?? {}) ?? {} });
    if (method === 'initialize') send({ method: 'engine/ready', params: {} });
    if (method === 'shutdown') process.exit(0);
  };
  if (method === 'initialize' && startDelay) setTimeout(answer, startDelay);
  else answer();
});
