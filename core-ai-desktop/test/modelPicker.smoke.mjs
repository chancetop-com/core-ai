// End-to-end smoke for the model picker below the message box: the built app with a scripted engine that offers as
// many models as a real account does. Mouse, keyboard, search, thinking levels, a running reply and a narrow window.
// Run with: npm run build && node test/modelPicker.smoke.mjs   (SMOKE_SHOTS=<dir> saves screenshots)
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { launch, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';

const home = throwawayHome();
const workspace = path.join(home, 'project');
mkdirSync(workspace);
mkdirSync(path.join(home, '.core-ai'));
const profile = (id, label, models, more = {}) => ({ id, label, protocol: 'openai-compatible', baseUrl: 'http://127.0.0.1:9/v1', apiKey: 'k', models, defaultModel: models[0], reasoningLevels: [], reasoningEffortMap: {}, legacyAliases: [], ...more });
const levels = (family) => ['high', 'medium', 'low'].map((level) => `${family}-${level}`);
const agy = profile('antigravity', 'Antigravity', [...levels('gemini-4-neon'), ...levels('gemini-4-carbon'), 'gemini-pro-orchestrator', ...levels('claude-opus-5-5'), ...levels('claude-sonnet-5-5')], { protocol: 'antigravity', baseUrl: 'https://antigravity.google', apiKey: null });
const efforts = ['low', 'medium', 'high', 'xhigh', 'max'];
const plan = profile('chatgpt', 'ChatGPT plan', ['gpt-6.3-astra', 'gpt-6.2-astra', 'gpt-6.2-sol', 'gpt-6.1-terra', 'gpt-6.1-sol', 'gpt-6-astra', 'gpt-6-sol', 'gpt-6-luna', 'gpt-5.6-luna'], { defaultModel: 'gpt-6.1-sol', reasoningLevels: efforts });
const gateway = profile('gateway', 'Team gateway', ['deepseek-flash', 'deepseek-v4-flash', 'deepseek/deepseek-v4-flash', 'deepseek-flash-3p-promax', 'deepseek-v4-pro', 'gemini-3.8-flash', 'glm-5.3', 'glm-5.3-flash', 'gpt-5.5', 'gpt-6.1-sol', 'kie-gemini-4-argon', 'kie-gpt-6.2-sol']);
writeFileSync(path.join(home, '.core-ai', 'llm-providers.json'), JSON.stringify({ version: 2, default: 'chatgpt', serverModel: null, thinkingLevels: { chatgpt: { 'gpt-6.1-sol': 'high' } }, profiles: [plan, agy, gateway] }));
const connection = ({ id, label, models, defaultModel }) => ({ connectionId: id, kind: 'direct', label, status: 'ready', defaultModel, models: models.map((model) => ({ model, connectionId: id, reasoningEfforts: id === 'chatgpt' ? efforts : undefined })) });
const vendors = { 'ark-volces': ['deepseek-flash', 'deepseek-v4-flash', 'deepseek/deepseek-v4-flash'], honmaas: ['glm-5.3', 'glm-5.3-flash'], azure: ['gpt-5-mini', 'gpt-5.2', 'gpt-5.5', 'gpt-5.6-luna', 'gpt-6-luna', 'gpt-6.1-sol'], google: ['gemini-3.8-flash'], 'kie-gemini': ['kie-gemini-4-argon'] };
const server = { connectionId: 'server', kind: 'server', label: 'core-ai server', status: 'ready', defaultModel: 'deepseek-flash', models: Object.entries(vendors).flatMap(([upstreamProvider, models]) => models.map((model) => ({ model, connectionId: 'server', upstreamProvider }))) };
writeFileSync(path.join(home, '.core-ai', 'auth.json'), JSON.stringify([{ server_url: 'http://127.0.0.1:9', api_key: 'k', name: 'Someone', active: true }]));
const connections = [...[plan, agy, gateway].map(connection), server];
const light = process.env.SMOKE_LIGHT === '1';

const app = await launch({
  home,
  settings: { workspaces: [workspace], lastWorkspace: workspace, theme: light ? 'warm-paper' : 'dark', colorScheme: light ? 'light' : 'dark' },
  answers: { 'model/list': { defaultConnectionId: 'chatgpt', models: connections.flatMap((item) => item.models), connections }, 'model/get': { connectionId: 'chatgpt', model: 'gpt-6.1-sol' }, 'thinking/get': { level: 'high' }, 'thinking/set': { level: 'max' } },
});
const { run, send, text, shot, resize, failures, close } = app;
const press = async (key, code = key) => {
  const virtual = { ArrowUp: 38, ArrowDown: 40, ArrowLeft: 37, ArrowRight: 39, Enter: 13, Escape: 27 }[key];
  await send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key, code, windowsVirtualKeyCode: virtual });
  await send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: virtual });
};
const middle = (selector, label = '') => run(`(() => {
  const node = [...document.querySelectorAll(${JSON.stringify(selector)})].find((item) => item.textContent.includes(${JSON.stringify(label)}));
  if (!node) throw new Error('not there: ' + ${JSON.stringify(`${selector} ${label}`)});
  node.scrollIntoView({ block: 'nearest' });
  const box = node.getBoundingClientRect();
  return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
})()`);
const point = async (selector, label) => send('Input.dispatchMouseEvent', { type: 'mouseMoved', ...await middle(selector, label) });
const press1 = async (selector, label) => {
  const at = await middle(selector, label);
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', ...at });
  for (const type of ['mousePressed', 'mouseReleased']) await send('Input.dispatchMouseEvent', { type, ...at, button: 'left', clickCount: 1 });
};
const pill = async () => (await text('.model-pill'))[0];
const main = '.model-menu:not(.model-flyout)';
const flyout = '.model-flyout';
const opened = (selector) => run(`Boolean(document.querySelector(${JSON.stringify(selector)}))`);
const inside = (selector) => run(`(() => { const box = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect(); return box.left >= 0 && box.top >= 0 && box.right <= innerWidth && box.bottom <= innerHeight; })()`);
const active = () => run("document.querySelector('.model-row.active')?.innerText.replace(/\\s+/g, ' ').trim() ?? null");

try {
  await until(async () => (await pill()) === 'gpt-6.1-sol High', 'the model and its level in one control');
  await shot('picker-1-closed');

  // --- the first page is short, whatever is connected
  await press1('.model-pill');
  await until(() => opened(main), 'the menu');
  assert.deepEqual(await text(`${main} .model-row`), [
    'gpt-6.1-sol High Default ChatGPT plan', 'gemini-4-neon High Antigravity', 'deepseek-flash Team gateway', 'deepseek-flash core-ai server',
    'ChatGPT plan 9', 'Antigravity 5', 'Team gateway 12', 'core-ai server 13', 'Thinking High',
  ]);
  assert.ok(await inside(main));
  await shot('picker-2-open');

  await point(`${main} .model-row`, 'core-ai server13');
  await until(async () => (await text(`${flyout} .model-menu-heading`)).length === 5, 'the vendors behind the server');
  await shot('picker-3-server');

  // --- pointing at a connection lists its models; Antigravity's levels are not models of their own
  await point(`${main} .model-row`, 'Antigravity5');
  await until(async () => (await text(`${flyout} .model-row`)).length === 5, 'the models of Antigravity');
  assert.ok((await text(`${flyout} .model-row`)).includes('claude-opus-5-5 Medium'));
  assert.ok(await inside(flyout));
  await shot('picker-3-connection');
  await press1(`${flyout} .model-row`, 'claude-opus-5-5');
  await until(async () => (await pill()) === 'claude-opus-5-5 Medium', 'the picked model');
  assert.equal(await opened('.model-menu'), false);
  assert.equal(await run("document.querySelector('.model-pill').dataset.model"), 'claude-opus-5-5-medium');

  // --- its level is chosen in the same place as everybody's
  await press1('.model-pill');
  assert.equal((await text(`${main} .model-row`))[0], 'claude-opus-5-5 Medium Antigravity', 'a pick joins the first page');
  await press1(`${main} .model-row`, 'Thinking');
  assert.deepEqual(await text(`${flyout} .model-row`), ['Low', 'Medium', 'High']);
  await press1(`${flyout} .model-row`, 'High');
  await until(async () => (await pill()) === 'claude-opus-5-5 High', 'the picked level');

  // --- the keyboard alone: search, choose, then the level
  await press1('.model-pill');
  await send('Input.insertText', { text: 'gate sol' });
  await until(async () => (await text(`${main} .model-row`)).length === 2, 'what matches both words');
  await shot('picker-4-search');
  await press('ArrowDown');
  assert.equal(await active(), 'kie-gpt-6.2-sol Team gateway');
  await press('ArrowUp');
  await press('Enter');
  await until(() => run("document.querySelector('.model-pill').title.startsWith('gpt-6.1-sol · Team gateway')"), 'the same model from the other connection');
  await press1('.model-pill');
  await send('Input.insertText', { text: 'no such' });
  await until(async () => (await text('.model-menu-hint'))[0] === 'No model matches “no such”', 'a word about finding nothing');
  await press('Escape');
  await until(async () => !(await opened('.model-menu')), 'Escape to close it');
  await press1('.model-pill');
  for (const [at, expected] of (await text(`${main} .model-row`)).entries()) {
    await press('ArrowDown');
    assert.equal(await active(), expected, `line ${at}`);
  }
  for (let up = 0; up < 4; up += 1) await press('ArrowUp');
  assert.equal(await active(), 'ChatGPT plan 9', 'the connections stay in their order');
  await press('ArrowRight');
  assert.equal(await active(), 'gpt-6.3-astra', 'the second pane');
  await press('ArrowLeft');
  assert.equal(await opened(flyout), false);
  await press('ArrowRight');
  await press('ArrowDown');
  await press('Enter');
  await until(async () => (await run("document.querySelector('.model-pill').dataset.model")) === 'gpt-6.2-astra', 'a model picked with the arrows');

  // --- thinking, for a model that takes it as a setting
  await press1('.model-pill');
  await press1(`${main} .model-row`, 'Thinking');
  assert.deepEqual(await text(`${flyout} .model-row`), ['Low', 'Medium', 'High', 'Extra high', 'Max', 'Default Up to the model']);
  assert.ok(await inside(flyout));
  await shot('picker-5-thinking');
  await press1(`${flyout} .model-row`, 'Max');
  await until(async () => (await pill()) === 'gpt-6.2-astra Max', 'the level');

  // --- clicking elsewhere closes it; a low and narrow window still holds both panes
  await press1('.model-pill');
  await press1('#sidebar');
  await until(async () => !(await opened('.model-menu')), 'a click elsewhere to close it');
  await resize(960, 600);
  await press1('.model-pill');
  await press1(`${main} .model-row`, 'Team gateway12');
  assert.ok(await inside(main) && await inside(flyout));
  assert.ok(await inside(`${main} .model-menu-foot`), 'the thinking level stays in sight');
  await shot('picker-6-small');
  await press('Escape');
  await sleep(100);
  assert.deepEqual(failures, []);
  console.log('model picker smoke passed');
} catch (error) {
  await shot('picker-failure');
  throw error;
} finally {
  await close();
}
