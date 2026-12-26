// A stand-in for OpenAI's sign-in service and Responses API with the rules that matter to the app:
// PKCE, a client ID issued on registration, refresh tokens that work once, and refused request fields.
import { createHash, createSign, generateKeyPairSync, randomUUID } from 'node:crypto';
import http from 'node:http';

export async function startFakeOpenAi() {
  const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const jwk = { ...publicKey.export({ format: 'jwk' }), kid: 'key-1', alg: 'RS256', use: 'sig' };
  const encode = (value) => Buffer.from(JSON.stringify(value)).toString('base64url');
  const fake = {
    /** Who answers the browser: change these between sign-ins. */
    user: { sub: 'user-1', email: 'someone@example.com' },
    allowPlan: true,
    decline: false,
    tamper: (claims) => claims,
    lifetime: 3600,
    models: [
      { slug: 'gpt-6.1-sol', visibility: 'list', supported_reasoning_levels: [{ effort: 'low' }, { effort: 'medium' }, { effort: 'high' }, { effort: 'xhigh' }] },
      { slug: 'gpt-6-luna', visibility: 'list', supported_reasoning_levels: [{ effort: 'low' }, { effort: 'medium' }, { effort: 'high' }] },
      { slug: 'internal-model', visibility: 'hide' },
    ],
    modelsStatus: 200,
    /** Runs before a request is answered, to delay the answer or change something meanwhile. */
    before: async (_path) => undefined,
    authorizations: [], tokenRequests: [], revoked: [], responses: [],
    reply: () => [{ type: 'response.output_text.delta', output_index: 0, delta: 'Hello from the plan' }, { type: 'response.completed', response: { status: 'completed', usage: { input_tokens: 9, output_tokens: 4, total_tokens: 13 } } }],
  };
  const codes = new Map();
  const refreshTokens = new Map();
  const accessTokens = new Set();
  let issuedClients = 0;

  const issue = (clientId, nonce, user, scope) => {
    const now = Math.floor(Date.now() / 1000);
    const claims = fake.tamper({ iss: fake.issuer, aud: clientId, sub: user.sub, email: user.email, iat: now, exp: now + 3600, nonce });
    const unsigned = `${encode({ alg: 'RS256', kid: 'key-1' })}.${encode(claims)}`;
    const accessToken = `access-${randomUUID()}`;
    const refreshToken = `refresh-${randomUUID()}`;
    accessTokens.add(accessToken);
    refreshTokens.set(refreshToken, { clientId, user, scope });
    return {
      access_token: accessToken, refresh_token: refreshToken, token_type: 'Bearer', expires_in: fake.lifetime, scope,
      id_token: `${unsigned}.${createSign('RSA-SHA256').update(unsigned).sign(privateKey, 'base64url')}`,
    };
  };

  const server = http.createServer(async (request, response) => {
    const url = new URL(request.url, 'http://127.0.0.1');
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    const body = Buffer.concat(chunks).toString('utf8');
    await fake.before(url.pathname);
    const json = (status, value) => {
      response.writeHead(status, { 'content-type': 'application/json' });
      response.end(value === undefined ? '' : JSON.stringify(value));
    };
    const authorized = accessTokens.has((request.headers.authorization ?? '').replace('Bearer ', ''));
    if (url.pathname === '/.well-known/openid-configuration') {
      return json(200, { issuer: fake.issuer, authorization_endpoint: `${fake.issuer}/authorize`, token_endpoint: `${fake.issuer}/token`, revocation_endpoint: `${fake.issuer}/revoke`, jwks_uri: `${fake.issuer}/jwks` });
    }
    if (url.pathname === '/jwks') return json(200, { keys: [jwk] });
    if (url.pathname === '/authorize') {
      const query = Object.fromEntries(url.searchParams);
      fake.authorizations.push(query);
      const registering = query.client_id === 'dynamic_agent_client';
      const clientId = registering ? `oaiapp_${issuedClients += 1}` : query.client_id;
      const back = new URL(query.redirect_uri);
      back.searchParams.set('state', query.state);
      if (fake.decline) back.searchParams.set('error', 'access_denied');
      else {
        const code = randomUUID();
        const scope = fake.allowPlan ? query.scope : query.scope.replace(' chatgpt.tokens.use.direct', '');
        codes.set(code, { clientId, query, user: fake.user, scope });
        back.searchParams.set('code', code);
        if (registering) back.searchParams.set('client_id', clientId);
      }
      response.writeHead(302, { location: back.toString() }).end();
      return undefined;
    }
    if (url.pathname === '/token') {
      const form = Object.fromEntries(new URLSearchParams(body));
      fake.tokenRequests.push(form);
      if (form.grant_type === 'refresh_token') {
        const session = refreshTokens.get(form.refresh_token);
        refreshTokens.delete(form.refresh_token);
        if (!session || session.clientId !== form.client_id) return json(400, { error: 'invalid_grant' });
        return json(200, issue(session.clientId, undefined, session.user, session.scope));
      }
      const grant = codes.get(form.code);
      codes.delete(form.code);
      const challenge = createHash('sha256').update(form.code_verifier ?? '').digest('base64url');
      if (!grant || grant.clientId !== form.client_id || grant.query.code_challenge !== challenge || grant.query.redirect_uri !== form.redirect_uri || form.resource !== 'https://api.openai.com/v1') {
        return json(400, { error: 'invalid_grant' });
      }
      return json(200, issue(grant.clientId, grant.query.nonce, grant.user, grant.scope));
    }
    if (url.pathname === '/revoke') {
      const form = Object.fromEntries(new URLSearchParams(body));
      fake.revoked.push(form);
      refreshTokens.delete(form.token);
      response.writeHead(200).end();
      return undefined;
    }
    if (url.pathname === '/v1/models') {
      if (!authorized) return json(401, { detail: 'invalid token' });
      return fake.modelsStatus === 200 ? json(200, { models: fake.models }) : json(fake.modelsStatus, { detail: 'not available in your region' });
    }
    if (url.pathname === '/v1/responses') {
      if (!authorized) return json(401, { detail: 'invalid token' });
      const parsed = JSON.parse(body);
      fake.responses.push(parsed);
      const refused = ['temperature', 'top_p', 'max_output_tokens', 'metadata', 'previous_response_id', 'truncation', 'user', 'reasoning_effort'].find((field) => field in parsed);
      const flatTool = (parsed.tools ?? []).find((tool) => tool.type === 'function');
      if (refused || flatTool || parsed.store !== false || parsed.stream !== true) {
        return json(400, { error: { code: 'subscription_sharing_unsupported_capability', message: `unsupported: ${refused ?? flatTool?.name ?? 'store or stream'}`, param: refused } });
      }
      const events = await fake.reply(parsed, fake.responses.length);
      if (!Array.isArray(events)) return json(events.status, events.body);
      // the live service names no content type here either
      response.writeHead(200);
      for (const event of events) response.write(`event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`);
      response.end();
      return undefined;
    }
    return json(404, { error: 'not found' });
  });
  await new Promise((resolve) => { server.listen(0, '127.0.0.1', resolve); });
  fake.issuer = `http://127.0.0.1:${server.address().port}`;
  fake.api = `${fake.issuer}/v1`;
  /** What the system browser would do: follow the redirect back to the app. */
  fake.browse = (url) => void fetch(url).catch(() => undefined);
  fake.expireAccessTokens = () => accessTokens.clear();
  fake.close = () => new Promise((resolve) => { server.closeAllConnections(); server.close(resolve); });
  return fake;
}
