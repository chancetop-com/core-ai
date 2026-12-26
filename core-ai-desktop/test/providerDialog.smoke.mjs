// End-to-end smoke for the provider dialog and the thinking menu: the built app in a throwaway home, in a
// window too low for the whole dialog.
// Run with: npm run build && node test/providerDialog.smoke.mjs (SMOKE_SHOTS=<dir> also saves screenshots)
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { launch, throwawayHome, until } from './fixtures/desktopApp.mjs';

const home = throwawayHome();
const workspace = path.join(home, 'alpha');
mkdirSync(path.join(home, '.core-ai'));
mkdirSync(workspace);
writeFileSync(path.join(home, '.core-ai', 'llm-providers.json'), JSON.stringify({
  version: 2, default: 'mock', serverModel: null,
  profiles: [{ id: 'mock', protocol: 'openai-compatible', label: 'Mock', baseUrl: 'http://127.0.0.1:9', apiKey: 'sk-test', models: ['mock'], defaultModel: 'mock', reasoningLevels: ['low', 'high'], reasoningEffortMap: {}, legacyAliases: [] }],
}));
const model = { model: 'mock', connectionId: 'mock', reasoningEfforts: ['low', 'high'] };
const app = await launch({
  home,
  settings: { workspaces: [workspace], lastWorkspace: workspace },
  answers: {
    'model/list': { defaultConnectionId: 'mock', models: [model], connections: [{ connectionId: 'mock', kind: 'direct', label: 'Mock', status: 'ready', defaultModel: 'mock', models: [model] }] },
    'model/get': { connectionId: 'mock', model: 'mock' },
    'thinking/get': { level: 'off' },
  },
});
const { run, send, shot, click, resize, failures } = app;

try {
  // --- the thinking menu
  const levels = () => run("[...document.querySelectorAll('.thinking-select option')].map((option) => option.textContent)");
  await until(async () => (await levels()).length === 3, 'the thinking levels of the model');
  assert.deepEqual(await levels(), ['Thinking: low', 'Thinking: high', 'Thinking: default']);
  assert.ok(await run("(() => { const node = document.querySelector('.thinking-select'); return node.offsetWidth < parseFloat(getComputedStyle(node).maxWidth); })()"), 'the label fits');
  const point = await run("(() => { const box = document.querySelector('.thinking-select').getBoundingClientRect(); return { x: box.x + box.width / 2, y: box.y + box.height / 2 }; })()");
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', ...point });
  await until(() => run("document.querySelector('.thinking-select').matches(':hover')"), 'the pointer over the menu');
  assert.match(await run("getComputedStyle(document.querySelector('.thinking-select')).backgroundImage"), /svg/, 'the arrow stays under the pointer');
  await shot('thinking-hover');

  // --- the dialog
  await resize(1280, 640);
  await run("document.querySelector('.settings-btn, [title=\"Settings\"], [aria-label=\"Settings\"]').click()");
  await until(() => run("[...document.querySelectorAll('button')].some((node) => node.innerText.trim() === 'Models & Gateway')"), 'the settings');
  await click('button', 'Models & Gateway');
  await until(() => run("[...document.querySelectorAll('button')].some((node) => node.innerText.trim() === 'Add provider')"), 'the provider list');
  await click('button', 'Add provider');
  await until(() => run("Boolean(document.querySelector('.provider-dialog'))"), 'the dialog');
  await shot('dialog');
  const { scrolls, fields } = await run(`(() => {
    const dialog = document.querySelector('.provider-dialog');
    return {
      scrolls: dialog.scrollHeight > dialog.clientHeight,
      fields: [...dialog.querySelectorAll('.login-input')].map((node) => {
        const style = getComputedStyle(node);
        return {
          name: node.dataset.providerField ?? 'protocol', tag: node.tagName, height: node.offsetHeight,
          room: node.clientHeight - parseFloat(style.paddingTop) - parseFloat(style.paddingBottom),
          arrow: style.backgroundImage.includes('svg'),
        };
      }),
    };
  })()`);
  assert.ok(scrolls, 'the window has to be too low for the dialog, or this proves nothing');
  assert.equal(fields.length, 10);
  for (const field of fields) {
    assert.ok(field.room >= (field.tag === 'TEXTAREA' ? 45 : 15), `the text of ${field.name} is cut off: ${JSON.stringify(field)}`);
    if (field.tag === 'SELECT') assert.ok(field.arrow, `${field.name} has to look like a menu`);
  }
  await run("document.querySelector('.provider-dialog').scrollTo(0, 9999)");
  await shot('dialog-end');
  assert.deepEqual(failures, []);
  console.log('provider dialog smoke passed', JSON.stringify(fields.map(({ name, height }) => [name, height])));
} finally {
  await app.close();
}
