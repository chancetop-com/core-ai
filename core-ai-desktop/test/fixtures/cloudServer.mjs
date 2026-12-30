// A stand-in for the core-ai server behind Cloud chats: one conversation, an upload target, and an
// agent that answers every message. It keeps what the desktop sent, for a test to look at.
import http from 'node:http';

export const SESSION = 'cloud-session-1';

export async function startCloudServer({ attachmentUpload = true } = {}) {
  const uploads = new Map();
  const sent = [];
  const history = [];
  const streams = new Set();
  const failures = [];
  let base = '';
  const push = (event) => { for (const stream of streams) stream.write(`data: ${JSON.stringify(event)}\n`); };

  const answer = (text) => {
    push({ type: 'status_change', status: 'RUNNING' });
    push({ type: 'text_chunk', content: text });
    history.push({ role: 'agent', content: text, seq: history.length + 1 });
    push({ type: 'turn_complete', output: text });
    push({ type: 'status_change', status: 'IDLE' });
  };

  const routes = {
    'GET /capabilities': () => ({ attachment_upload: attachmentUpload }),
    'GET /agents': () => ({ agents: [] }),
    'GET /sessions': () => ({ sessions: [{ id: SESSION, agent_id: 'a1', agent_name: 'Cloud helper', title: 'Look at pictures', last_message_at: new Date().toISOString() }], total: 1 }),
    [`GET /sessions/${SESSION}`]: () => ({ session_id: SESSION, agent_id: 'a1', agent_name: 'Cloud helper', title: 'Look at pictures', status: 'idle' }),
    [`GET /sessions/${SESSION}/history`]: () => ({ messages: history, has_more: false }),
    [`GET /sessions/${SESSION}/attachments/credential`]: (query) => {
      const category = query.get('category');
      const blob = `${category === 'sandbox' ? 'uploads' : 'ai'}/conv/${SESSION}/${uploads.size + 1}-${Math.random().toString(36).slice(2)}`;
      return { upload_url: `${base}/storage/${blob}?sig=1`, blob_url: `https://storage.example/${blob}`, container: category === 'sandbox' ? 'sandbox' : 'static', blob_name: blob };
    },
    [`POST /sessions/${SESSION}/messages`]: (query, body) => {
      const message = JSON.parse(body.toString('utf8'));
      sent.push(message);
      // What the server keeps: the text and, below it, a line for every attachment.
      const lines = (message.attachments ?? []).map((item) => (item.category === 'sandbox' ? `[File uploaded to sandbox: /tmp/${item.file_name}]` : item.url));
      history.push({ role: 'user', content: [message.message, lines.join('\n')].filter(Boolean).join('\n\n'), seq: history.length + 1 });
      setTimeout(() => answer(`Got ${message.attachments?.length ?? 0} attachments.`), 150);
      return { duplicate: false };
    },
  };

  const server = http.createServer((request, response) => {
    const url = new URL(request.url, 'http://cloud');
    const chunks = [];
    request.on('data', (chunk) => chunks.push(chunk));
    request.on('end', () => {
      const body = Buffer.concat(chunks);
      if (request.method === 'PUT' && url.pathname === '/api/sessions/events') {
        response.writeHead(200, { 'Content-Type': 'text/event-stream' });
        response.write(': connected\n');
        streams.add(response);
        response.on('close', () => streams.delete(response));
        return;
      }
      if (request.method === 'PUT' && url.pathname.startsWith('/storage/')) {
        uploads.set(url.pathname.slice('/storage/'.length), { type: request.headers['content-type'], bytes: body });
        response.writeHead(201).end();
        return;
      }
      const route = routes[`${request.method} ${url.pathname.replace('/api/conversations/v1', '')}`];
      const failure = request.method === 'POST' ? failures.shift() : null;
      setTimeout(() => {
        response.writeHead(failure?.status ?? (route ? 200 : 404), { 'Content-Type': 'application/json' });
        response.end(JSON.stringify(failure ? { message: 'try again' } : route ? route(url.searchParams, body) : {}));
      }, failure?.afterMs ?? 0);
    });
  });
  await new Promise((resolve) => { server.listen(0, '127.0.0.1', resolve); });
  base = `http://127.0.0.1:${server.address().port}`;
  const close = () => {
    server.closeAllConnections();
    server.close();
  };
  /** Answers the next message with an error, `afterMs` later. */
  const refuseNext = (status, afterMs) => failures.push({ status, afterMs });
  return { base, uploads, sent, refuseNext, close };
}
