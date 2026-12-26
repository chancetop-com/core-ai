// End-to-end smoke for using a ChatGPT plan: the built app against a stand-in for OpenAI. With
// SMOKE_ENGINE=<path to core-ai-cli> it goes on with a real engine: a chat, a tool call, an expired
// token and a used-up plan.
// Run with: npm run build && node test/chatGptPlan.smoke.mjs   (SMOKE_SHOTS=<dir> saves screenshots)
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { launch, throwawayHome, until } from './fixtures/desktopApp.mjs';
import { startFakeOpenAi } from './fixtures/fakeOpenAi.mjs';

const enginePath = process.env.SMOKE_ENGINE ?? null;
const home = throwawayHome();
const workspace = path.join(home, 'project');
mkdirSync(workspace);
writeFileSync(path.join(workspace, 'notes.txt'), 'The answer is 42.\n');
const openAi = await startFakeOpenAi();
const completed = { type: 'response.completed', response: { status: 'completed', usage: { input_tokens: 9, output_tokens: 4, total_tokens: 13 } } };
const say = (text) => [{ type: 'response.output_text.delta', output_index: 0, delta: text }, completed];

const { run, text, click, shot, failures, close } = await launch({
  home, enginePath,
  settings: { workspaces: [workspace], lastWorkspace: workspace, theme: 'warm-paper', colorScheme: 'light', approvalPolicy: 'full' },
  env: { CORE_AI_CHATGPT_ISSUER: openAi.issuer, CORE_AI_CHATGPT_API: openAi.api, JAVA_OPTS: `-Duser.home=${home}` },
});
const options = () => run(`[...document.querySelectorAll('.model-select optgroup, .model-select > option')].map((node) => node.tagName === 'OPTGROUP' ? [node.label, ...[...node.children].map((option) => option.textContent)] : node.textContent)`);
const notices = () => text('.transcript .notice.error');

try {
  // --- sign in from Settings
  await click('.composer-provider-guide .btn', 'Add provider');
  await until(async () => (await text('.chatgpt-plan .provider-name'))[0] === 'Use your ChatGPT plan', 'the plan card');
  assert.deepEqual(await text('.chatgpt-continue'), ['Continue with ChatGPT']);
  await shot('chatgpt-signed-out');
  await click('.chatgpt-continue');
  await until(async () => (await text('.chatgpt-welcome .login-title'))[0] === "You're using your ChatGPT plan", 'the confirmation');
  await shot('chatgpt-welcome');
  await click('.chatgpt-welcome .btn', 'Got it');
  await until(async () => (await text('.chatgpt-plan .provider-meta'))[0] === 'someone@example.com · 2 models', 'the signed-in card');
  assert.equal((await text('.provider-card:not(.antigravity, .server)')).length, 1, 'the connection is not listed a second time as an API-key provider');
  await shot('chatgpt-signed-in');
  const store = readFileSync(path.join(home, '.core-ai', 'llm-providers.json'), 'utf8');
  assert.equal(JSON.parse(store).default, 'chatgpt');
  assert.equal(store.includes('access-'), false);

  // --- the models are in the composer
  await run(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`);
  await until(async () => (await options())?.includes('gpt-6.1-sol'), 'the plan models in the composer');
  assert.deepEqual((await text('.composer-plan-line'))[0], 'Using ChatGPT plan Manage usage');
  await shot('chatgpt-composer');

  if (enginePath) {
    const input = `document.querySelector('.composer textarea')`;
    const ask = async (message) => {
      await until(() => run(`${input} && !document.querySelector('.composer-status.running')`), 'an idle composer', 60_000);
      await run(`(() => { const box = ${input}; box.value = ${JSON.stringify(message)}; box.dispatchEvent(new Event('input', { bubbles: true })); })()`);
      await click('.composer-send-btn');
    };
    const mainRequests = () => openAi.responses.filter((request) => request.tools?.length);
    openAi.reply = (request) => say(request.tools?.length ? 'Hello from the plan' : 'A title');
    await ask('Say hello');
    await until(async () => (await text('.transcript')).join().includes('Hello from the plan'), 'the first answer', 90_000);
    const [first] = mainRequests();
    assert.equal(first.model, 'gpt-6.1-sol');
    assert.equal(first.tools[0].type, 'namespace');
    assert.ok(first.instructions.length > 100);
    assert.ok(first.prompt_cache_key);

    // a tool call: the reasoning that led to it goes back together with the result
    const callsBefore = mainRequests().length;
    const reasoning = { type: 'reasoning', id: 'rs_1', encrypted_content: 'sealed', summary: [{ type: 'summary_text', text: '**Reading notes**' }] };
    openAi.reply = (request) => {
      if (!request.tools?.length) return say('A title');
      if (request.input.some((item) => item.type === 'function_call_output')) return say('It says 42');
      const args = JSON.stringify({ file_path: path.join(workspace, 'notes.txt') });
      const call = { type: 'function_call', id: 'fc_1', call_id: 'call_1', namespace: 'core_ai', name: 'read_file', arguments: args };
      return [{ type: 'response.output_item.done', output_index: 0, item: reasoning }, { type: 'response.output_item.added', output_index: 1, item: { ...call, arguments: '' } },
        { type: 'response.function_call_arguments.done', output_index: 1, item_id: 'fc_1', arguments: args }, { type: 'response.output_item.done', output_index: 1, item: call }, completed];
    };
    // and the token runs out just before it: the engine renews it without anyone noticing
    openAi.expireAccessTokens();
    const renewals = openAi.tokenRequests.length;
    await ask('What do the notes say?');
    await until(async () => (await text('.transcript')).join().includes('It says 42'), 'the answer after the tool call', 60_000);
    const answered = mainRequests().slice(callsBefore).at(-1).input;
    const position = answered.findIndex((item) => item.type === 'function_call');
    assert.deepEqual(answered[position - 1], reasoning);
    assert.equal(answered[position].namespace, 'core_ai');
    assert.match(JSON.stringify(answered[position + 1]), /The answer is 42/);
    assert.equal(openAi.tokenRequests.length, renewals + 1);
    await shot('chatgpt-chat');

    openAi.reply = () => ({ status: 429, body: { error: { code: 'subscription_sharing_usage_limit_exceeded', message: 'Limit reached' } } });
    const before = openAi.responses.length;
    await ask('One more');
    await until(async () => (await notices()).some((notice) => notice.includes('usage limit of your ChatGPT plan')), 'the limit message', 60_000);
    assert.ok((await text('.notice-action')).includes('Manage usage'));
    assert.ok(openAi.responses.length - before <= 2, 'a reached limit is not hammered');
    await shot('chatgpt-limit');
  }

  // --- signing out takes the models away
  await run(`window.coreai.chatGptSignOut('oaiapp_1')`);
  await until(async () => !(await options())?.flat().includes('gpt-6.1-sol'), 'the models to disappear');
  assert.equal(openAi.revoked.length, 1);

  // --- a sign-in that ends by itself says so, and its connection can be removed
  assert.equal((await run(`window.coreai.chatGptSignIn('oaiapp_1')`)).ok, true);
  await until(async () => (await options())?.flat().includes('gpt-6.1-sol'), 'the models to come back');
  const accountsFile = path.join(home, '.core-ai', 'chatgpt-plan.json');
  const accounts = JSON.parse(readFileSync(accountsFile, 'utf8'));
  accounts.accounts[0].refreshToken = 'used';
  writeFileSync(accountsFile, JSON.stringify(accounts));
  openAi.expireAccessTokens();
  await run(`window.coreai.chatGptRefreshModels()`);
  await click('.footer-settings-btn');
  await until(async () => (await text('.chatgpt-plan .provider-name'))[0] === 'Your ChatGPT sign-in has ended', 'the ended sign-in');
  await shot('chatgpt-ended');
  await click('.chatgpt-plan .btn', 'Remove');
  await until(async () => (await text('.chatgpt-plan .provider-name'))[0] === 'Use your ChatGPT plan', 'the first card again');
  assert.deepEqual(JSON.parse(readFileSync(path.join(home, '.core-ai', 'llm-providers.json'), 'utf8')).profiles, []);
  assert.deepEqual(failures, [], 'no uncaught errors');
  console.log(`chatgpt plan smoke passed${enginePath ? ' with a real engine' : ''}`);
} finally {
  await close();
  await openAi.close();
}
