// Electron smoke test for the local Todo plugin page: loads the real package through
// PluginPageHost with an in-memory fake storage Map and a minimal fake supervisor.
// Run with: .\node_modules\.bin\electron.cmd test\todoPage.smoke.cjs
//
// Stable DOM selectors relied on by this test:
// - #list-rail, #list-items, .list-row, .list-select-btn, .list-name, .list-open-count
// - #add-list-form, #new-list-name
// - #active-list-title, #save-status, #error-banner
// - #quick-add, #quick-title, #quick-priority, #quick-due
// - #search-input, #search-clear
// - #todo-list, #todo-empty, #todo-open-list, #todo-completed-group, #todo-completed-count, #todo-completed-list
// - .todo-item, .todo-check, .todo-title, .todo-edit-btn, .todo-delete-btn, .todo-delete-confirm-btn
// - .todo-editor, .edit-title, .edit-description, .edit-priority, .edit-due
const { app, BrowserWindow, protocol } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, mkdirSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

protocol.registerSchemesAsPrivileged([
  { scheme: 'coreai-plugin-page', privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } },
  { scheme: 'coreai-plugin-asset', privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } },
]);

const packageDir = path.join(__dirname, '..', 'examples', 'plugins', 'todo');
const workspace = mkdtempSync(path.join(os.tmpdir(), 'coreai-todo-smoke-'));
mkdirSync(workspace, { recursive: true });

const storage = new Map();
const consoleErrors = [];
const pageErrors = [];

function page() {
  return {
    pluginId: 'core-ai.todo',
    pluginName: 'Todo',
    pageId: 'todo',
    title: 'Todo',
    view: 'pages/todo.html',
    scope: 'workspace',
    dir: packageDir,
    digest: 'digest',
    granted: ['ui.pages', 'plugin.storage'],
  };
}

async function waitFor(view, expression, timeoutMs = 8000) {
  const started = Date.now();
  for (;;) {
    const value = await view.webContents.executeJavaScript(expression);
    if (value) return value;
    if (Date.now() - started > timeoutMs) {
      throw new Error(`timed out waiting for: ${expression}`);
    }
    await new Promise((resolve) => setTimeout(resolve, 50));
  }
}

async function attachErrorCollectors(view) {
  view.webContents.on('console-message', (_event, level, message) => {
    console.log('page console', level, message);
    if (level >= 3) consoleErrors.push(message);
  });
  await view.webContents.executeJavaScript(`(() => {
    window.__smokeErrors = [];
    window.addEventListener('error', (event) => {
      window.__smokeErrors.push('error: ' + (event.message || String(event.error || 'unknown')));
    });
    window.addEventListener('unhandledrejection', (event) => {
      window.__smokeErrors.push('unhandledrejection: ' + String(event.reason || 'unknown'));
    });
  })()`);
}

async function collectPageErrors(view) {
  const errors = await view.webContents.executeJavaScript('window.__smokeErrors || []');
  for (const item of errors) pageErrors.push(item);
}

function readStoredJson(key) {
  const raw = storage.get(key);
  assert.ok(typeof raw === 'string', `expected storage key ${key} to exist`);
  return JSON.parse(raw);
}

async function main() {
  await app.whenReady();
  const watchdog = setTimeout(() => {
    console.error('todo page smoke timed out');
    app.exit(2);
  }, 60000);
  watchdog.unref();

  const { PluginPageHost } = require('../dist/test/pluginPageHost.js');
  const window = new BrowserWindow({
    show: false,
    paintWhenInitiallyHidden: true,
    width: 1120,
    height: 780,
    webPreferences: { contextIsolation: true, nodeIntegration: false },
  });

  const host = new PluginPageHost({
    pluginHost: () => ({
      resolvePage: async () => page(),
      list: async () => [],
      storageGet: async (_pluginId, key) => storage.get(key) ?? null,
      storageSet: async (_pluginId, key, value) => { storage.set(key, value); },
      storageDelete: async (_pluginId, key) => storage.delete(key),
      storageKeys: async () => [...storage.keys()],
    }),
    supervisor: () => ({ ensureTrustState: async () => ({ state: 'trusted' }), call: async () => ({}) }),
    preloadPath: path.join(__dirname, '..', 'dist', 'pluginPagePreload.js'),
    onLog: (line) => console.log('[page]', line),
  });

  const openPage = async () => {
    const opened = await host.open({
      window,
      workspace,
      pluginId: 'core-ai.todo',
      pageId: 'todo',
      bounds: { x: 0, y: 0, width: 1100, height: 740 },
    });
    const view = host.instances.get(opened.token).view;
    await attachErrorCollectors(view);
    return { token: opened.token, view };
  };

  // 1) First open: Inbox created, empty state shown, todo.state.v1 written.
  let session = await openPage();
  await waitFor(session.view, 'document.querySelectorAll("#list-items .list-row").length === 1 && document.getElementById("save-status").textContent === "Saved"');
  assert.equal(
    await session.view.webContents.executeJavaScript('document.querySelector("#list-items .list-name").textContent'),
    'Inbox',
  );
  assert.equal(
    await session.view.webContents.executeJavaScript('document.getElementById("todo-empty").hidden'),
    false,
  );
  const initialState = readStoredJson('todo.state.v1');
  assert.equal(initialState.version, 1);
  assert.equal(initialState.lists.length, 1);
  assert.equal(initialState.lists[0].name, 'Inbox');
  assert.equal(initialState.activeListId, initialState.lists[0].id);
  const inboxId = initialState.lists[0].id;

  // 2) Add a high-priority todo with a due date and verify DOM + storage.
  await session.view.webContents.executeJavaScript(`(() => {
    document.getElementById('quick-title').value = 'Prepare release checklist';
    document.getElementById('quick-priority').value = 'high';
    document.getElementById('quick-due').value = '2026-12-15';
    document.getElementById('quick-add').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 1');
  await waitFor(session.view, 'document.getElementById("quick-title").value === ""');
  let inboxItems = readStoredJson(`todo.items.v1.${inboxId}`);
  assert.equal(inboxItems.version, 1);
  assert.equal(inboxItems.items.length, 1);
  assert.equal(inboxItems.items[0].title, 'Prepare release checklist');
  assert.equal(inboxItems.items[0].priority, 'high');
  assert.equal(inboxItems.items[0].dueDate, '2026-12-15');
  assert.equal(inboxItems.items[0].completed, false);

  // 3) Toggle it completed; verify completed group/count and storage.
  await session.view.webContents.executeJavaScript(`(() => {
    document.querySelector('#todo-open-list .todo-item .todo-check').click();
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 0 && document.getElementById("todo-completed-count").textContent === "1"');
  assert.equal(
    await session.view.webContents.executeJavaScript('document.getElementById("todo-completed-group").hidden'),
    false,
  );
  inboxItems = readStoredJson(`todo.items.v1.${inboxId}`);
  assert.equal(inboxItems.items[0].completed, true);
  assert.ok(typeof inboxItems.items[0].completedAt === 'string' && inboxItems.items[0].completedAt.length > 0);

  // 4) Add a second item, search for it, verify filtered count, then clear search.
  await session.view.webContents.executeJavaScript(`(() => {
    document.getElementById('quick-title').value = 'Audit plugin manifest';
    document.getElementById('quick-priority').value = 'normal';
    document.getElementById('quick-due').value = '';
    document.getElementById('quick-add').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 1');

  await session.view.webContents.executeJavaScript(`(() => {
    const input = document.getElementById('search-input');
    input.value = 'audit';
    input.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 1 && document.getElementById("todo-completed-group").hidden === true');

  await session.view.webContents.executeJavaScript(`(() => {
    document.getElementById('search-clear').click();
  })()`);
  await waitFor(session.view, 'document.getElementById("search-input").value === "" && document.getElementById("todo-completed-group").hidden === false && document.getElementById("todo-completed-count").textContent === "1"');

  // 5) Create list "Work", switch to it, add todos, verify activeListId persists in storage.
  await session.view.webContents.executeJavaScript(`(() => {
    document.getElementById('new-list-name').value = 'Work';
    document.getElementById('add-list-form').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#list-items .list-row").length === 2 && document.getElementById("active-list-title").textContent === "Work"');

  // Switch back to Inbox and then explicitly click Work to verify list switching.
  await session.view.webContents.executeJavaScript(`(() => {
    const btn = [...document.querySelectorAll('#list-items .list-select-btn')]
      .find((item) => item.querySelector('.list-name').textContent === 'Inbox');
    btn.click();
  })()`);
  await waitFor(session.view, 'document.getElementById("active-list-title").textContent === "Inbox"');

  await session.view.webContents.executeJavaScript(`(() => {
    const btn = [...document.querySelectorAll('#list-items .list-select-btn')]
      .find((item) => item.querySelector('.list-name').textContent === 'Work');
    btn.click();
  })()`);
  await waitFor(session.view, 'document.getElementById("active-list-title").textContent === "Work"');

  const stateAfterWork = readStoredJson('todo.state.v1');
  assert.equal(stateAfterWork.lists.length, 2);
  const workList = stateAfterWork.lists.find((list) => list.name === 'Work');
  assert.ok(workList);
  assert.equal(stateAfterWork.activeListId, workList.id);

  await session.view.webContents.executeJavaScript(`(() => {
    document.getElementById('quick-title').value = 'Draft architecture notes';
    document.getElementById('quick-priority').value = 'normal';
    document.getElementById('quick-due').value = '2026-12-20';
    document.getElementById('quick-add').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 1');

  await session.view.webContents.executeJavaScript(`(() => {
    document.getElementById('quick-title').value = 'Temporary item to delete';
    document.getElementById('quick-priority').value = 'low';
    document.getElementById('quick-due').value = '';
    document.getElementById('quick-add').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 2');

  // 6) Edit a todo's title, description, priority and due date; verify stored JSON.
  await session.view.webContents.executeJavaScript(`(() => {
    const row = [...document.querySelectorAll('#todo-open-list .todo-item')]
      .find((item) => item.textContent.includes('Draft architecture notes'));
    row.querySelector('.todo-edit-btn').click();
  })()`);
  await waitFor(session.view, 'document.querySelector(".todo-editor") !== null');

  await session.view.webContents.executeJavaScript(`(() => {
    const editor = document.querySelector('.todo-editor');
    editor.querySelector('.edit-title').value = 'Finalize local Todo plugin';
    editor.querySelector('.edit-description').value = 'Verify offline plugin.storage schema, keyboard shortcuts and responsive layout.';
    editor.querySelector('.edit-priority').value = 'high';
    editor.querySelector('.edit-due').value = '2026-12-08';
    editor.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  })()`);
  await waitFor(session.view, 'document.querySelector(".todo-editor") === null && document.querySelector("#todo-open-list").textContent.includes("Finalize local Todo plugin")');

  let workItems = readStoredJson(`todo.items.v1.${workList.id}`);
  const edited = workItems.items.find((item) => item.title === 'Finalize local Todo plugin');
  assert.ok(edited);
  assert.equal(edited.description, 'Verify offline plugin.storage schema, keyboard shortcuts and responsive layout.');
  assert.equal(edited.priority, 'high');
  assert.equal(edited.dueDate, '2026-12-08');

  // 7) Delete a todo via in-page confirmation; verify it is gone from DOM and storage.
  await session.view.webContents.executeJavaScript(`(() => {
    const row = [...document.querySelectorAll('#todo-open-list .todo-item')]
      .find((item) => item.textContent.includes('Temporary item to delete'));
    row.querySelector('.todo-delete-btn').click();
  })()`);
  await waitFor(session.view, 'document.querySelector(".todo-delete-confirm-btn") !== null');
  await session.view.webContents.executeJavaScript(`(() => {
    document.querySelector('.todo-delete-confirm-btn').click();
  })()`);
  await waitFor(session.view, 'document.querySelectorAll("#todo-open-list .todo-item").length === 1');

  workItems = readStoredJson(`todo.items.v1.${workList.id}`);
  assert.equal(workItems.items.length, 1);
  assert.equal(workItems.items.some((item) => item.title === 'Temporary item to delete'), false);

  await collectPageErrors(session.view);
  host.close(session.token);

  // 8) Reopen the page with the same fake storage; verify lists and todos reload.
  session = await openPage();
  await waitFor(session.view, 'document.querySelectorAll("#list-items .list-row").length === 2 && document.getElementById("active-list-title").textContent === "Work" && document.querySelectorAll("#todo-open-list .todo-item").length === 1');
  assert.equal(
    await session.view.webContents.executeJavaScript('document.querySelector("#todo-open-list .todo-title").textContent'),
    'Finalize local Todo plugin',
  );
  assert.equal(
    await session.view.webContents.executeJavaScript('typeof require'),
    'undefined',
  );

  // 9) Assert no console errors or unhandled rejections.
  await collectPageErrors(session.view);
  assert.deepEqual(consoleErrors, []);
  assert.deepEqual(pageErrors, []);

  // Capture screenshot: a hidden BrowserWindow has no compositor surface on Windows until shown,
  // so make it transparent and showInactive() briefly without stealing focus.
  window.setOpacity(0);
  window.showInactive();
  await session.view.webContents.executeJavaScript('new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))');
  const image = await session.view.webContents.capturePage();
  window.hide();
  const png = image.toPNG();
  assert.ok(png.length > 0, 'captured screenshot PNG should not be empty');
  const screenshotPath = path.join(os.tmpdir(), 'coreai-todo-page.png');
  writeFileSync(screenshotPath, png);
  console.log('screenshot:', screenshotPath);

  host.close(session.token);
  window.destroy();
  console.log('todo page smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});
