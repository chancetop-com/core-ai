// Browser sign-in callback: only the request that carries the one-time path may finish the sign-in,
// and nothing from the query reaches the page as markup.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import loginCallback from '../dist/test/loginCallback.js';

const { waitForBrowserCallback } = loginCallback;
const SERVER = 'https://server.example.com';

/** Starts a sign-in and returns its pending result with the callback URL handed to the browser. */
async function startLogin(timeoutMs) {
  let opened;
  const url = new Promise((resolve) => { opened = resolve; });
  const result = waitForBrowserCallback(SERVER, opened, timeoutMs);
  const settled = result.then((key) => ({ key }), (error) => ({ error: error.message }));
  const loginUrl = new URL(await url);
  return { loginUrl, callback: loginUrl.searchParams.get('callback'), settled };
}

test('the key sent to the callback URL completes the sign-in', async () => {
  const { loginUrl, callback, settled } = await startLogin();
  assert.equal(`${loginUrl.origin}${loginUrl.pathname}`, `${SERVER}/login`);

  // The server's authorize page appends the query to the callback as it is.
  const response = await fetch(`${callback}?api_key=${encodeURIComponent('key+/= 1')}`);

  assert.equal(response.status, 200);
  assert.match(await response.text(), /Login Complete/);
  assert.deepEqual(await settled, { key: 'key+/= 1' });
});

test('requests without the one-time path neither complete nor abort the sign-in', async () => {
  const { callback, settled } = await startLogin();
  const { origin } = new URL(callback);

  for (const path of ['/callback?api_key=attacker', '/callback?error=denied', '/callback/guess?api_key=attacker', '/?api_key=attacker', '//?error=denied']) {
    assert.equal((await fetch(`${origin}${path}`)).status, 404, path);
  }

  await fetch(`${callback}?api_key=mine`);
  assert.deepEqual(await settled, { key: 'mine' });
});

test('every sign-in uses a new callback path', async () => {
  const first = await startLogin();
  const second = await startLogin();
  assert.notEqual(new URL(first.callback).pathname, new URL(second.callback).pathname);
  await Promise.all([fetch(`${first.callback}?error=denied`), fetch(`${second.callback}?error=denied`)]);
  await Promise.all([first.settled, second.settled]);
});

test('an error message is shown as text, not markup', async () => {
  const { callback, settled } = await startLogin();
  const message = '<img src=x onerror="alert(1)">';

  const response = await fetch(`${callback}?error=${encodeURIComponent(message)}`);
  const page = await response.text();

  assert.ok(!page.includes('<img'), page);
  assert.ok(page.includes('&lt;img src=x onerror=&quot;alert(1)&quot;&gt;'), page);
  assert.match(response.headers.get('content-security-policy'), /default-src 'none'/);
  assert.deepEqual(await settled, { error: message });
});

test('a callback without a key keeps waiting, then times out', async () => {
  const { callback, settled } = await startLogin(300);
  assert.equal((await fetch(callback)).status, 400);
  assert.deepEqual(await settled, { error: 'timed out waiting for browser confirmation' });
});
