// Scripted app-server for subagentApproval.smoke.mjs. A message starts two background subagents whose
// approval requests interleave the way the real engine sends them: the second tool_start follows the
// first request, and the main turn completes while both are waiting.
import { appendFileSync } from 'node:fs';
import readline from 'node:readline';

const send = (frame) => process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', ...frame })}\n`);
let sessions = 0;

function emit(sessionId, event) {
  send({ method: 'session/event', params: { sessionId, event: { sessionId, ...event } } });
}

function startSubagents(sessionId) {
  emit(sessionId, { type: 'status_change', status: 'RUNNING' });
  for (const name of ['A', 'B']) {
    const call = { callId: `call-${name}`, taskId: `sa-${name}`, toolName: 'run_bash_command', arguments: `{"command":"echo ${name}"}` };
    emit(sessionId, { type: 'tool_start', ...call });
    emit(sessionId, { type: 'tool_approval_request', ...call, taskName: `job ${name}`, suggestedPattern: null });
  }
  emit(sessionId, { type: 'text_chunk', chunk: 'main turn over' });
  emit(sessionId, { type: 'turn_complete', output: 'main turn over' });
  emit(sessionId, { type: 'status_change', status: 'IDLE' });
}

const methods = {
  initialize: () => ({ protocolVersion: '1.0', engineVersion: 'fake', capabilities: [], trustState: { state: 'trusted', key: 'ws', workspaceKey: 'ws' } }),
  'session/list': () => ({ sessions: [] }),
  'session/create': () => ({ sessionId: `s${++sessions}` }),
  'session/send': ({ sessionId }) => {
    setTimeout(() => startSubagents(sessionId), 50);
    return {};
  },
  'session/approve': ({ sessionId, callId, decision }) => {
    appendFileSync(process.env.APPROVAL_LOG, `${callId} ${decision}\n`);
    emit(sessionId, { type: 'tool_approval_resolved', callId, taskId: callId.replace('call', 'sa'), decision });
    return {};
  },
};

readline.createInterface({ input: process.stdin }).on('line', (line) => {
  const { id, method, params } = JSON.parse(line);
  send({ id, result: methods[method]?.(params ?? {}) ?? {} });
  if (method === 'initialize') send({ method: 'engine/ready', params: {} });
  if (method === 'shutdown') process.exit(0);
});
