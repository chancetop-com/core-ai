// End-to-end smoke for what new chats start with and how much each model thinks: the built app and a real
// engine against stand-ins for OpenAI and agy.
// Run with: npm run build && SMOKE_ENGINE=<path to bin/core-ai-cli of `gradlew :core-ai-cli:installDist`> node test/modelDefaults.smoke.mjs
// (SMOKE_SHOTS=<dir> saves screenshots)
import assert from 'node:assert/strict';
import { chmodSync, copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { launch, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';
import { startFakeOpenAi } from './fixtures/fakeOpenAi.mjs';

const enginePath = process.env.SMOKE_ENGINE;
assert.equal(readFileSync(enginePath).subarray(0, 2).toString(), '#!', 'SMOKE_ENGINE has to be the JVM launcher script: the native engine would use your own ~/.core-ai');
const home = throwawayHome();
const workspace = path.join(home, 'project');
const bin = path.join(home, 'bin');
mkdirSync(workspace);
mkdirSync(bin);
const fake = path.join(bin, 'fakeAgy.mjs');
copyFileSync(fileURLToPath(new URL('./fixtures/fakeAgy.mjs', import.meta.url)), fake);
writeFileSync(path.join(bin, 'agy'), `#!/bin/sh\nexport FAKE_AGY_DIR="${home}"\nexec "${process.execPath}" "${fake}" "$@"\n`);
chmodSync(path.join(bin, 'agy'), 0o755);
writeFileSync(path.join(home, 'signed-in'), '');
const openAi = await startFakeOpenAi();
const completed = { type: 'response.completed', response: { status: 'completed', usage: { input_tokens: 9, output_tokens: 4, total_tokens: 13 } } };
const say = (text) => [{ type: 'response.output_text.delta', output_index: 0, delta: text }, completed];
openAi.reply = (request) => say(request.tools?.length ? `Answer of ${request.model}` : 'A title');

const { run, text, click, shot, failures, close } = await launch({
  home, enginePath,
  settings: { workspaces: [workspace], lastWorkspace: workspace, theme: 'dark', colorScheme: 'dark', approvalPolicy: 'full' },
  env: { PATH: `${bin}${path.delimiter}${process.env.PATH}`, CORE_AI_CHATGPT_ISSUER: openAi.issuer, CORE_AI_CHATGPT_API: openAi.api, JAVA_OPTS: `-Duser.home=${home}` },
});
const store = () => JSON.parse(readFileSync(path.join(home, '.core-ai', 'llm-providers.json'), 'utf8'));
const settings = () => JSON.parse(readFileSync(path.join(home, 'user-data', 'settings.json'), 'utf8'));
const change = (selector, label) => run(`(() => {
  const box = document.querySelector(${JSON.stringify(selector)});
  const option = [...box.options].find((item) => item.textContent === ${JSON.stringify(label)});
  if (!option) throw new Error('not offered: ' + ${JSON.stringify(label)} + ' in ' + [...box.options].map((item) => item.textContent));
  box.value = option.value;
  box.dispatchEvent(new Event('change'));
})()`);
const chosen = (selector) => run(`document.querySelector(${JSON.stringify(selector)})?.selectedOptions[0]?.textContent ?? null`);
const levels = () => run("[...document.querySelectorAll('.thinking-select option')].map((option) => option.textContent.replace('Thinking: ', ''))");
const shows = (probe, expected, what, timeout = 20_000) => until(async () => JSON.stringify(await probe()) === JSON.stringify(expected), what, timeout)
  .catch(async () => assert.deepEqual(await probe(), expected, what));
const model = () => chosen('.model-select');
const thinking = () => chosen('.thinking-select');
const input = "document.querySelector('.composer textarea')";
const idle = () => until(() => run(`${input} && !document.querySelector('.composer-status.running')`), 'an idle composer', 60_000);
const ask = async (message) => {
  await idle();
  await run(`(() => { const box = ${input}; box.value = ${JSON.stringify(message)}; box.dispatchEvent(new Event('input', { bubbles: true })); })()`);
  await click('.composer-send-btn');
};
const says = (words) => until(async () => (await text('.transcript')).join().includes(words), `"${words}"`, 25_000);
const newChat = async () => {
  if ((await text('.settings-subnav-item')).length) await run("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
  await until(async () => (await text('.nav-item, button')).some((label) => label.startsWith('New chat')), 'the sidebar');
  await click('.nav-item, button', 'New chat');
};
const openModels = async () => {
  if ((await text('.footer-settings-btn')).length) await click('.footer-settings-btn');
  await until(async () => {
    if (!(await text('.model-defaults')).length) await click('.settings-subnav-item', 'Models & Gateway');
    await sleep(500);
    return (await text('.model-defaults')).length;
  }, 'the models page');
};
// A script is faster than a person: the engine refuses for a moment after the answer is on screen.
const switchTo = (label) => until(async () => {
  await run("document.getElementById('toast')?.replaceChildren()");
  await change('.model-select', label);
  const answer = await until(async () => (await run("document.getElementById('toast')?.textContent")) || null, 'an answer to the switch');
  if (answer.includes('while a turn is running')) return sleep(200).then(() => null);
  assert.ok(answer.includes(`Model: ${label} — this chat`), answer);
  return true;
}, `the switch to ${label}`);
const rows = () => text('.model-defaults .form-row-label');
const effortOf = (message) => openAi.responses.filter((request) => request.tools?.length && JSON.stringify(request.input).includes(message)).at(-1)?.reasoning?.effort ?? null;

await run(`(() => {
  window.__toasts = [];
  new MutationObserver(() => {
    const words = document.getElementById('toast')?.textContent;
    if (words && words !== window.__toasts.at(-1)) window.__toasts.push(words);
  }).observe(document.body, { childList: true, subtree: true, characterData: true });
})()`);

try {
  // --- the agent alone, then a model beside it: new chats stay where they are
  await click('.composer-provider-guide .btn', 'Add provider');
  await until(async () => (await text('.antigravity .btn')).includes('Connect'), 'the Antigravity card');
  await click('.antigravity .btn', 'Connect');
  await until(async () => (await text('.antigravity .provider-meta'))[0]?.includes('2 models'), 'Antigravity');
  await shows(rows, ['New chats start with', 'Everything else uses'], 'the agent as the only connection');
  assert.match((await text('.model-defaults')).join(), /Nothing yet/);
  await until(async () => (await text('.chatgpt-continue')).length, 'the ChatGPT card');
  await click('.chatgpt-continue');
  await until(async () => (await text('.chatgpt-welcome')).length, 'the confirmation');
  await click('.chatgpt-welcome .btn', 'Got it');
  await shows(() => chosen('.model-defaults .form-row:last-child select'), 'gpt-6.1-sol', 'a model for the rest');
  assert.equal(await chosen('.model-default-select'), 'gemini-4-neon-high');
  assert.deepEqual([store().default, settings().newChatAgent], ['chatgpt', 'antigravity']);
  await change('.model-default-select', 'gpt-6.1-sol');
  await shows(rows, ['New chats start with'], 'one model for everything');

  // --- an agent for new chats, a model for the rest
  await openModels();
  assert.equal(await chosen('.model-default-select'), 'gpt-6.1-sol');
  await shot('1-models-page');
  await change('.model-default-select', 'claude-opus-5-5-high');
  await shows(rows, ['New chats start with', 'Everything else uses'], 'the second choice');
  assert.equal(await chosen('.model-defaults .form-row:last-child select'), 'gpt-6.1-sol');
  assert.equal(store().default, 'chatgpt', 'the CLI and phone chats keep a model');
  assert.equal(settings().newChatAgent, 'antigravity');
  await shot('2-agent-for-new-chats');

  // --- a new chat starts in the agent, without an offer to leave that would be refused
  await newChat();
  await shows(model, 'claude-opus-5-5-high', 'the agent in the new chat');
  assert.deepEqual(await levels(), []);
  await ask('Say hi');
  await says('You said: Say hi');
  await idle();
  assert.deepEqual(await text('.header-badge'), []);
  await shot('3-agent-chat');

  // --- another model for one chat, then for all new ones
  await newChat();
  await shows(model, 'claude-opus-5-5-high', 'the agent again');
  await change('.model-select', 'gpt-6-luna');
  await shows(levels, ['low', 'medium', 'high', 'default'], 'the levels of luna');
  await until(async () => (await text('.toast-action')).includes('Use for new chats'), 'the offer');
  await shot('4-this-chat');
  await click('.toast-action', 'Use for new chats');
  await until(() => settings().newChatAgent === undefined && store().profiles.find((profile) => profile.id === 'chatgpt').defaultModel === 'gpt-6-luna', 'luna for new chats');
  await newChat();
  await shows(model, 'gpt-6-luna', 'luna in the next new chat');

  // --- each model keeps its own level, which applies without a restart
  await shows(thinking, 'Thinking: default', 'no level yet');
  await change('.thinking-select', 'Thinking: high');
  await until(async () => (await text('#toast')).join().includes('Thinking: high'), 'the confirmation');
  await ask('first question');
  await says('Answer of gpt-6-luna');
  await idle();
  assert.equal(effortOf('first question'), 'high');
  await switchTo('gpt-6.1-sol');
  await shows(levels, ['low', 'medium', 'high', 'xhigh', 'default'], 'the levels of sol');
  assert.equal(await thinking(), 'Thinking: default');
  await ask('second question');
  await says('Answer of gpt-6.1-sol');
  await idle();
  assert.equal(effortOf('second question'), null);
  await switchTo('gpt-6-luna');
  await shows(thinking, 'Thinking: high', 'the level luna had');
  assert.deepEqual(store().thinkingLevels, { chatgpt: { 'gpt-6-luna': 'high' } });
  await shot('5-thinking');

  // --- a level that changes while another chat of the project works does not cut it off
  let release;
  openAi.reply = async (request) => {
    if (request.tools?.length && JSON.stringify(request.input).includes('slow question')) await new Promise((resolve) => { release = resolve; });
    return say(request.tools?.length ? `Answer of ${request.model}` : 'A title');
  };
  await newChat();
  await shows(model, 'gpt-6-luna', 'a third chat');
  await ask('slow question');
  await until(() => release, 'the running turn', 60_000);
  await newChat();
  await shows(thinking, 'Thinking: high', 'the level in a new chat');
  await change('.thinking-select', 'Thinking: low');
  await until(() => store().thinkingLevels.chatgpt['gpt-6-luna'] === 'low', 'the new level');
  await sleep(500);
  release();
  await until(() => click('.session-sub-item', 'slow question').then(() => true), 'the chat in the sidebar');
  await says('Answer of gpt-6-luna');

  // --- the first message of the day: no project folder and no engine yet, but a model can be chosen
  await run(`(() => { const box = document.querySelector('.workspace-select'); box.value = 'default'; box.dispatchEvent(new Event('change')); })()`);
  await until(async () => (await chosen('.workspace-select')) === 'default' && (await text('.hero-title')).length, 'the window without a project');
  await shows(model, 'gpt-6-luna', 'the model for new chats');
  assert.equal(await thinking(), 'Thinking: low', 'the saved level, not a made-up one');
  await change('.model-select', 'gemini-4-neon-high');
  await shows(model, 'gemini-4-neon-high', 'the agent before the first message');
  assert.deepEqual(await levels(), []);
  await shot('6-no-project');
  await change('.model-select', 'gpt-6.1-sol');
  await shows(model, 'gpt-6.1-sol', 'another model before the first message');
  await change('.thinking-select', 'Thinking: xhigh');
  await ask('Good morning');
  for (let look = 0; look < 10; look += 1) {
    assert.equal(await model(), 'gpt-6.1-sol', 'the model stays while the engine starts');
    await sleep(100);
  }
  await says('Answer of gpt-6.1-sol');
  assert.equal(effortOf('Good morning'), 'xhigh');
  assert.equal(store().thinkingLevels.chatgpt['gpt-6.1-sol'], 'xhigh');

  // --- taking the agent away
  await openModels();
  await change('.model-default-select', 'claude-opus-5-5-high');
  await shows(rows, ['New chats start with', 'Everything else uses'], 'the agent for new chats');
  await click('.antigravity .btn', 'Disconnect');
  await shows(rows, ['New chats start with'], 'the page without it');
  assert.equal(await chosen('.model-default-select'), 'gpt-6-luna');

  // --- when it comes back it does not take over, and a pick does not outlive it
  await until(async () => (await text('.antigravity .btn')).includes('Connect'), 'the card to connect again');
  await click('.antigravity .btn', 'Connect');
  await until(async () => (await text('.antigravity .provider-meta'))[0]?.includes('2 models'), 'Antigravity again');
  await shows(() => chosen('.model-default-select'), 'gpt-6-luna', 'the same default');
  await newChat();
  await shows(model, 'gpt-6-luna', 'the new chat');
  await change('.model-select', 'claude-opus-5-5-high');
  await shows(model, 'claude-opus-5-5-high', 'the agent for this chat');
  await openModels();
  await click('.antigravity .btn', 'Disconnect');
  await until(async () => (await text('.antigravity .btn')).includes('Connect'), 'the agent to be gone');
  await run("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
  await shows(model, 'gpt-6-luna', 'a model that is there');
  await ask('Anyone there?');
  await says('Answer of gpt-6-luna');
  assert.deepEqual(failures, []);
  console.log('model defaults smoke passed');
} catch (error) {
  await shot('failed');
  console.error('toasts:', await run('window.__toasts'), 'transcript:', await text('.transcript'), 'requests:', openAi.responses.map((request) => request.model), 'failures:', failures);
  throw error;
} finally {
  await close();
  openAi.close?.();
}
