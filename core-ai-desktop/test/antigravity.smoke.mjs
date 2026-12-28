// End-to-end smoke for chats that run in Antigravity: the built app against a stand-in for agy. With
// SMOKE_ENGINE=<path to core-ai-cli> it goes on with a real engine: a chat, an edit the user allows and one
// they refuse, a stop, a crash, a used-up plan, a lost sign-in and a reopened chat.
// Run with: npm run build && node test/antigravity.smoke.mjs   (SMOKE_SHOTS=<dir> saves screenshots)
import assert from 'node:assert/strict';
import { chmodSync, copyFileSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { launch, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';

const enginePath = process.env.SMOKE_ENGINE ?? null;
const home = throwawayHome();
const workspace = path.join(home, 'project');
const bin = path.join(home, 'bin');
mkdirSync(workspace);
mkdirSync(bin);
const notes = path.join(workspace, 'notes.txt');
writeFileSync(notes, 'hello\n');
const fake = path.join(bin, 'fakeAgy.mjs');
copyFileSync(fileURLToPath(new URL('./fixtures/fakeAgy.mjs', import.meta.url)), fake);
const agy = path.join(bin, 'agy');
writeFileSync(agy, `#!/bin/sh\nexport FAKE_AGY_DIR="${home}"\nexec "${process.execPath}" "${fake}" "$@"\n`);
chmodSync(agy, 0o755);
const log = () => readFileSync(path.join(home, 'log.jsonl'), 'utf8').trim().split('\n').map((line) => JSON.parse(line));
const sent = (method) => log().filter((entry) => entry.method === method);
// a second connection, so that Antigravity is not the default
mkdirSync(path.join(home, '.core-ai'));
const storeFile = path.join(home, '.core-ai', 'llm-providers.json');
writeFileSync(storeFile, JSON.stringify({ version: 2, default: null, profiles: [{ id: 'local', protocol: 'openai-compatible', label: 'Local', baseUrl: 'http://127.0.0.1:9/v1', apiKey: 'k', models: ['local-model'], defaultModel: 'local-model' }] }));

const { run, text, click, picker, shot, failures, close } = await launch({
  home, enginePath,
  settings: { workspaces: [workspace], lastWorkspace: workspace, theme: 'warm-paper', colorScheme: 'light', approvalPolicy: 'ask' },
  env: { PATH: `${bin}${path.delimiter}${process.env.PATH}`, JAVA_OPTS: `-Duser.home=${home}`, CORE_AI_ANTIGRAVITY_NO_BROWSER: '1' },
});
const input = `document.querySelector('.composer textarea')`;
const idle = () => until(() => run(`${input} && !document.querySelector('.composer-status.running')`), 'an idle composer', 60_000);
const ask = async (message) => {
  await idle();
  await run(`(() => { const box = ${input}; box.value = ${JSON.stringify(message)}; box.dispatchEvent(new Event('input', { bubbles: true })); })()`);
  await click('.composer-send-btn');
};
const says = (words, timeout = 60_000) => until(async () => (await text('.transcript')).join().includes(words), `"${words}"`, timeout);
// The buttons are off for a moment after a request appears, so that a double click cannot answer two.
const decide = async (label) => {
  await until(() => run(`Boolean(document.querySelector('.approval-actions .btn:not(:disabled)'))`), 'the approval buttons');
  await click('.approval-actions .btn', label);
};
const card = () => text('.antigravity .provider-name');

try {
  // --- connecting asks agy to sign in, and passes the code on
  await click('.footer-settings-btn');
  // Settings can be drawn a second time shortly after it opens, which goes back to its first page.
  const shown = async () => (await card())[0] === 'Use Antigravity';
  await until(async () => {
    if (!await shown()) await click('.settings-subnav-item', 'Models & Gateway');
    await sleep(600);
    return shown();
  }, 'the card');
  await shot('antigravity-off');
  await click('.antigravity .btn', 'Connect');
  await until(async () => (await card())[0] === 'Finish signing in to Antigravity', 'the code form');
  await shot('antigravity-code');
  const enter = (code) => run(`(() => { document.querySelector('.plan-card-code input').value = ${JSON.stringify(code)}; document.querySelector('.plan-card-code').requestSubmit(); })()`);
  await enter('bad-code');
  await until(async () => (await text('.plan-card-error'))[0] === 'the authorization code was not accepted', 'the refusal');
  await click('.antigravity .btn', 'Connect');
  await until(async () => (await card())[0] === 'Finish signing in to Antigravity', 'the code form again');
  await enter(' good-code ');
  await until(async () => (await text('.antigravity .provider-meta'))[0] === 'someone@example.com · 2 models', 'the connected card');
  await shot('antigravity-connected');
  const store = JSON.parse(readFileSync(storeFile, 'utf8'));
  assert.equal(store.default, 'local', 'new chats stay on the connection they used');
  assert.equal(store.profiles.length, 2);
  // The page is drawn anew when the connection arrives.
  await until(async () => (await text('.model-defaults .form-row-label')).length, 'the default model');
  assert.deepEqual(await text('.model-defaults .form-row-label'), ['New chats start with']);
  assert.equal(await run("document.querySelector('.model-default-select').selectedOptions[0].textContent"), 'local-model', 'connecting it changes nothing for new chats');

  // --- its models are in the menu
  await run(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`);
  await until(async () => (await picker.list()).includes('Antigravity'), 'its models in the composer');
  const everything = ['Local', '  local-model', 'Antigravity', '  gemini-4-neon-high', '  claude-opus-5-5-high'];
  assert.deepEqual(await picker.list(), everything);
  await picker.pick('claude-opus-5-5-high');
  await until(async () => (await text('.composer-plan-line'))[0] === 'Runs in Antigravity, with its own tools and memory', 'the line under the composer');
  assert.deepEqual(await picker.levels(), []);

  if (enginePath) {
    await ask('Say hi');
    await says('You said: Say hi', 90_000);
    await idle();
    assert.equal(sent('session/set_model')[0].params.modelId, 'claude-opus-5-5-high');
    assert.equal(sent('session/new')[0].params.cwd, workspace);
    assert.deepEqual(log().find((entry) => entry.started).coreAiEnv, [], 'agy gets none of core-ai\'s settings');
    assert.deepEqual(await picker.list(), everything, 'a chat that has begun can still go to every model');
    await shot('antigravity-chat');

    await ask('Please edit the notes');
    await until(async () => (await text('.approval-title'))[0]?.includes('edit_file needs approval'), 'the approval');
    await shot('antigravity-approval');
    await decide('Deny');
    await says('I left the notes alone.');
    assert.equal(readFileSync(notes, 'utf8'), 'hello\n');
    await ask('Now edit the notes');
    await until(async () => (await text('.approval-title'))[0]?.includes('edit_file needs approval'), 'the second approval');
    await decide('Allow once');
    await says('Edited the notes.');
    assert.equal(readFileSync(notes, 'utf8'), 'bye\n');

    await ask('Something slow');
    await says('Working on it');
    await picker.open();
    assert.deepEqual(await text('.model-menu-hint'), ['You can switch models when this reply is finished.']);
    await assert.rejects(picker.row('.model-menu', 'local-model'), /off: local-model/);
    await shot('antigravity-running');
    await picker.close();
    await click('.composer-send-btn');
    await idle();
    assert.equal(sent('session/cancel').length, 1);

    await ask('Use up the quota');
    await until(async () => (await text('.transcript .notice.error')).some((notice) => notice.includes('Weekly quota reached. Upgrade for higher limits. Resets in 2h30m0s.')), 'the limit message');
    await shot('antigravity-limit');

    await ask('Now crash');
    await until(async () => (await text('.transcript .notice.error')).some((notice) => notice.includes('Antigravity stopped before it finished')), 'the crash message');
    await ask('Still there?');
    await says('You said: Still there?');
    assert.equal(sent('session/new').length, 1);
    assert.equal(sent('session/resume')[0].params.sessionId, 'conversation-1');

    rmSync(path.join(home, 'signed-in'));
    await ask('Crash again');
    await ask('And now?');
    await until(async () => (await text('.transcript .notice.error')).some((notice) => notice.includes('Antigravity is signed out')), 'the signed-out message', 60_000);
    writeFileSync(path.join(home, 'signed-in'), '');

    // another chat stays with core-ai's own agent
    const engine = (method, params) => run(`window.coreai.call(${JSON.stringify(workspace)}, ${JSON.stringify(method)}, ${JSON.stringify(params)})`);
    const { result: { sessions } } = await engine('session/list', {});
    const { sessionId } = sessions[0];
    const resumed = sent('session/resume').length;
    await engine('session/close', { sessionId });
    // a project that brings its own hooks has to be allowed first
    mkdirSync(path.join(workspace, '.agents'));
    writeFileSync(path.join(workspace, '.agents', 'hooks.json'), '{}');
    await ask('Back again');
    await until(async () => (await text('.approval-title'))[0]?.includes('antigravity_project_setup needs approval'), 'the question about the hooks');
    await shot('antigravity-hooks');
    await decide('Always allow');
    await says('You said: Back again');
    assert.ok(readFileSync(path.join(home, '.core-ai', 'antigravity-projects.json'), 'utf8').includes(workspace));
    assert.equal(sent('session/resume').length, resumed + 1, 'a chat read back from disk goes on in the same conversation');
    for (const method of ['session/undo', 'session/compact', 'session/fork']) assert.match(JSON.stringify(await engine(method, { sessionId })), /not available in a chat that runs in Antigravity/, method);
    for (const [connectionId, model] of [['local', 'local-model'], ['antigravity', 'claude-opus-5-5-high']]) {
      assert.equal((await engine('model/set', { sessionId, connectionId, model })).ok, true);
      assert.equal((await engine('model/get', { sessionId })).result.connectionId, connectionId);
    }
    await ask('Only looked around');
    await says('You said: Only looked around');
    assert.equal(sent('session/new').length, 1, 'looking at another model does not cost Antigravity its memory of the chat');
    assert.match(JSON.stringify(await engine('model/set', { connectionId: 'antigravity', model: 'gemini-4-neon-high' })), /only be picked for a chat/);
    const fresh = (await engine('session/create', { connectionId: 'antigravity', model: 'gemini-4-neon-high' })).result.sessionId;
    assert.equal((await engine('model/get', { sessionId: fresh })).result.connectionId, 'antigravity');
    assert.equal((await engine('model/set', { sessionId: fresh, connectionId: 'local', model: 'local-model' })).ok, true);
    assert.equal((await engine('model/get', { sessionId: fresh })).result.connectionId, 'local');
    assert.ok((await engine('tools/list', { sessionId: fresh })).result.tools.length > 5, 'core-ai\'s tools are back');
    const records = (await engine('session/records', { sessionId })).result.records;
    assert.ok(records.some((record) => record.kind === 'tool_start' && record.toolName === 'edit_file' && record.diff?.includes('bye')), 'the edit is recorded with its diff');
  }

  // --- disconnecting takes the models away and leaves the sign-in alone
  await run(`window.coreai.antigravityDisconnect()`);
  await until(async () => !(await picker.list()).includes('Antigravity'), 'the models to disappear');
  assert.equal(log().some((entry) => entry.command?.includes('logout')), false);
  assert.deepEqual(failures, [], 'no uncaught errors');
  console.log(`antigravity smoke passed${enginePath ? ' with a real engine' : ''}`);
} catch (error) {
  await shot('antigravity-failure');
  throw error;
} finally {
  await close();
}
