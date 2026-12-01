/*
 * Local Todo plugin page. Untrusted page code that talks only to window.coreaiPlugin.context()
 * and window.coreaiPlugin.storage, renders all user data via DOM APIs, and enforces v1 schema
 * validation plus 64 KiB storage limits before every write.
 */
(() => {
  'use strict';

  const api = window.coreaiPlugin;

  const STATE_KEY = 'todo.state.v1';
  const ITEMS_KEY_PREFIX = 'todo.items.v1.';
  const SCHEMA_VERSION = 1;

  const MAX_LISTS = 20;
  const MAX_ITEMS_PER_LIST = 300;
  const MAX_TITLE_LEN = 200;
  const MAX_DESC_LEN = 2000;
  const MAX_LIST_NAME_LEN = 40;
  const MAX_VALUE_BYTES = 64 * 1024;

  const SAFE_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
  const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
  const PRIORITY_ORDER = { high: 0, normal: 1, low: 2 };
  const PRIORITY_LABELS = { high: 'High', normal: 'Normal', low: 'Low' };

  const encoder = new TextEncoder();

  const state = {
    activeListId: null,
    lists: [],
    itemsByList: Object.create(null),
    corrupt: null,
    saving: false,
    saveStatus: 'loading',
    saveErrorText: '',
    errorBanner: '',
  };

  const ui = {
    search: '',
    statusFilter: 'all',
    priorityFilter: 'all',
    completedExpanded: false,
    editingTodoId: null,
    focusEditor: false,
    confirmDeleteTodoId: null,
    renamingListId: null,
    focusRename: false,
    confirmDeleteListId: null,
    confirmClearCompleted: false,
    confirmResetCorrupt: false,
  };

  const els = {};

  function $(id) {
    return document.getElementById(id);
  }

  function el(tag, className, textValue) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (textValue !== undefined && textValue !== null) element.textContent = String(textValue);
    return element;
  }

  function svgIcon(paths, size = 14) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 16 16');
    svg.setAttribute('width', String(size));
    svg.setAttribute('height', String(size));
    svg.setAttribute('fill', 'none');
    svg.setAttribute('stroke', 'currentColor');
    svg.setAttribute('stroke-width', '1.6');
    svg.setAttribute('stroke-linecap', 'round');
    svg.setAttribute('stroke-linejoin', 'round');
    svg.setAttribute('aria-hidden', 'true');
    for (const d of paths) {
      const path = document.createElementNS(ns, 'path');
      path.setAttribute('d', d);
      svg.append(path);
    }
    return svg;
  }

  const ICON_PENCIL = ['M11.5 2.5l2 2L5.5 12.5 3 13l.5-2.5 8-8z'];
  const ICON_TRASH = ['M2.5 4.5h11', 'M6 4.5V3h4v1.5', 'M4.5 4.5l.6 8.5h5.8l.6-8.5'];

  function createId(prefix) {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return `${prefix}-${crypto.randomUUID()}`;
    }
    const rand = Math.random().toString(36).slice(2, 10);
    return `${prefix}-${Date.now().toString(36)}-${rand}`;
  }

  function nowIso() {
    return new Date().toISOString();
  }

  function todayYmd() {
    const d = new Date();
    const y = String(d.getFullYear());
    const m = String(d.getMonth() + 1).padStart(2, '0');
    const day = String(d.getDate()).padStart(2, '0');
    return `${y}-${m}-${day}`;
  }

  function isValidYmd(value) {
    if (typeof value !== 'string' || !DATE_RE.test(value)) return false;
    const [y, m, d] = value.split('-').map(Number);
    const date = new Date(Date.UTC(y, m - 1, d));
    return date.getUTCFullYear() === y && date.getUTCMonth() === m - 1 && date.getUTCDate() === d;
  }

  function isPlainObject(value) {
    return Boolean(value) && typeof value === 'object' && !Array.isArray(value);
  }

  function itemsKey(listId) {
    return `${ITEMS_KEY_PREFIX}${listId}`;
  }

  function utf8ByteLength(textValue) {
    return encoder.encode(textValue).length;
  }

  function cleanErrorMessage(error) {
    const raw = error && typeof error.message === 'string' ? error.message : String(error || 'Unknown error');
    return raw.replace(/^Error invoking remote method '[^']+':\s*(?:[A-Za-z]+Error:\s*)?/, '').trim() || 'Storage request failed';
  }

  function setErrorBanner(message) {
    state.errorBanner = message || '';
    renderBanner();
  }

  function clearErrorBanner() {
    state.errorBanner = '';
    renderBanner();
  }

  function setSaveStatus(status, errorText = '') {
    state.saveStatus = status;
    state.saveErrorText = errorText;
    renderSaveStatus();
  }

  function renderSaveStatus() {
    if (state.saveStatus === 'saving') {
      els.saveStatus.textContent = 'Saving…';
      els.saveStatus.className = 'save-status saving';
    } else if (state.saveStatus === 'saved') {
      els.saveStatus.textContent = 'Saved';
      els.saveStatus.className = 'save-status saved';
    } else if (state.saveStatus === 'error') {
      els.saveStatus.textContent = state.saveErrorText || 'Save failed';
      els.saveStatus.className = 'save-status error';
    } else {
      els.saveStatus.textContent = 'Loading…';
      els.saveStatus.className = 'save-status';
    }
  }

  function renderBanner() {
    if (!state.errorBanner) {
      els.errorBanner.hidden = true;
      els.errorBannerText.textContent = '';
      return;
    }
    els.errorBannerText.textContent = state.errorBanner;
    els.errorBanner.hidden = false;
  }

  function serializeStatePayload(activeListId, lists) {
    return JSON.stringify({
      version: SCHEMA_VERSION,
      activeListId,
      lists: lists.map((list) => ({
        id: list.id,
        name: list.name,
        createdAt: list.createdAt,
      })),
    });
  }

  function serializeItemsPayload(items) {
    return JSON.stringify({
      version: SCHEMA_VERSION,
      items: items.map((item) => ({
        id: item.id,
        title: item.title,
        description: item.description,
        priority: item.priority,
        dueDate: item.dueDate,
        completed: item.completed,
        createdAt: item.createdAt,
        updatedAt: item.updatedAt,
        completedAt: item.completedAt,
      })),
    });
  }

  function validateStateJson(raw) {
    let parsed;
    try {
      parsed = JSON.parse(raw);
    } catch {
      return { ok: false, error: `${STATE_KEY} contains invalid JSON.` };
    }
    if (!isPlainObject(parsed) || parsed.version !== SCHEMA_VERSION || !Array.isArray(parsed.lists)) {
      return { ok: false, error: `${STATE_KEY} does not match schema v${SCHEMA_VERSION}.` };
    }
    if (parsed.lists.length === 0 || parsed.lists.length > MAX_LISTS) {
      return { ok: false, error: `${STATE_KEY} must contain between 1 and ${MAX_LISTS} lists.` };
    }
    const lists = [];
    const seen = new Set();
    for (const entry of parsed.lists) {
      if (!isPlainObject(entry)) {
        return { ok: false, error: `${STATE_KEY} contains an invalid list entry.` };
      }
      if (typeof entry.id !== 'string' || !SAFE_ID_RE.test(entry.id) || seen.has(entry.id)) {
        return { ok: false, error: `${STATE_KEY} contains a missing, unsafe or duplicate list id.` };
      }
      if (typeof entry.name !== 'string' || !entry.name.trim()) {
        return { ok: false, error: `${STATE_KEY} contains a list without a valid name.` };
      }
      const createdAt = typeof entry.createdAt === 'string' && entry.createdAt ? entry.createdAt : nowIso();
      seen.add(entry.id);
      lists.push({
        id: entry.id,
        name: entry.name.trim().slice(0, MAX_LIST_NAME_LEN),
        createdAt,
      });
    }
    const activeListId = typeof parsed.activeListId === 'string' && seen.has(parsed.activeListId)
      ? parsed.activeListId
      : lists[0].id;
    return { ok: true, value: { activeListId, lists } };
  }

  function validateItemsJson(key, raw) {
    let parsed;
    try {
      parsed = JSON.parse(raw);
    } catch {
      return { ok: false, error: `${key} contains invalid JSON.` };
    }
    if (!isPlainObject(parsed) || parsed.version !== SCHEMA_VERSION || !Array.isArray(parsed.items)) {
      return { ok: false, error: `${key} does not match schema v${SCHEMA_VERSION}.` };
    }
    if (parsed.items.length > MAX_ITEMS_PER_LIST) {
      return { ok: false, error: `${key} exceeds the ${MAX_ITEMS_PER_LIST} items limit.` };
    }
    const items = [];
    const seen = new Set();
    for (const entry of parsed.items) {
      if (!isPlainObject(entry)) {
        return { ok: false, error: `${key} contains an invalid todo item.` };
      }
      if (typeof entry.id !== 'string' || !entry.id || seen.has(entry.id)) {
        return { ok: false, error: `${key} contains a missing or duplicate todo id.` };
      }
      if (typeof entry.title !== 'string' || !entry.title.trim()) {
        return { ok: false, error: `${key} contains a todo without a title.` };
      }
      if (typeof entry.completed !== 'boolean') {
        return { ok: false, error: `${key} contains a todo with an invalid completed flag.` };
      }
      const priority = entry.priority === 'high' || entry.priority === 'low' || entry.priority === 'normal'
        ? entry.priority
        : 'normal';
      const dueDate = entry.dueDate === null || entry.dueDate === undefined
        ? null
        : (isValidYmd(entry.dueDate) ? entry.dueDate : null);
      const createdAt = typeof entry.createdAt === 'string' && entry.createdAt ? entry.createdAt : nowIso();
      const updatedAt = typeof entry.updatedAt === 'string' && entry.updatedAt ? entry.updatedAt : createdAt;
      const completedAt = entry.completed
        ? (typeof entry.completedAt === 'string' && entry.completedAt ? entry.completedAt : updatedAt)
        : null;
      const description = typeof entry.description === 'string' ? entry.description.slice(0, MAX_DESC_LEN) : '';
      seen.add(entry.id);
      items.push({
        id: entry.id,
        title: entry.title.trim().slice(0, MAX_TITLE_LEN),
        description,
        priority,
        dueDate,
        completed: entry.completed,
        createdAt,
        updatedAt,
        completedAt,
      });
    }
    return { ok: true, value: items };
  }

  async function storageGet(key) {
    if (!api || !api.storage || typeof api.storage.get !== 'function') {
      throw new Error('Plugin storage bridge is unavailable.');
    }
    const result = await api.storage.get(key);
    return result && typeof result.value === 'string' ? result.value : null;
  }

  async function storageSetChecked(key, payload) {
    if (!api || !api.storage || typeof api.storage.set !== 'function') {
      throw new Error('Plugin storage bridge is unavailable.');
    }
    const bytes = utf8ByteLength(payload);
    if (bytes > MAX_VALUE_BYTES) {
      throw new Error(`Data for ${key} is ${(bytes / 1024).toFixed(1)} KiB, which exceeds the 64 KiB storage limit.`);
    }
    await api.storage.set(key, payload);
  }

  async function storageDelete(key) {
    if (!api || !api.storage || typeof api.storage.delete !== 'function') {
      throw new Error('Plugin storage bridge is unavailable.');
    }
    await api.storage.delete(key);
  }

  async function storageKeys() {
    if (!api || !api.storage || typeof api.storage.keys !== 'function') {
      throw new Error('Plugin storage bridge is unavailable.');
    }
    const result = await api.storage.keys();
    return result && Array.isArray(result.keys) ? result.keys : [];
  }

  async function persistMutation(writes, commit) {
    if (state.saving || state.corrupt) return false;
    for (const write of writes) {
      const bytes = utf8ByteLength(write.payload);
      if (bytes > MAX_VALUE_BYTES) {
        const message = `Cannot save: ${write.key} is ${(bytes / 1024).toFixed(1)} KiB (limit is 64 KiB).`;
        setErrorBanner(message);
        setSaveStatus('error', 'Limit exceeded');
        return false;
      }
    }
    state.saving = true;
    setSaveStatus('saving');
    try {
      for (const write of writes) {
        await storageSetChecked(write.key, write.payload);
      }
      commit();
      clearErrorBanner();
      setSaveStatus('saved');
      return true;
    } catch (error) {
      setErrorBanner(cleanErrorMessage(error));
      setSaveStatus('error', 'Save failed');
      return false;
    } finally {
      state.saving = false;
      render();
    }
  }

  function activeItems() {
    if (!state.activeListId) return [];
    return state.itemsByList[state.activeListId] || [];
  }

  function activeList() {
    return state.lists.find((list) => list.id === state.activeListId) || null;
  }

  function openCountFor(listId) {
    const items = state.itemsByList[listId] || [];
    let count = 0;
    for (const item of items) {
      if (!item.completed) count += 1;
    }
    return count;
  }

  function sortOpenItems(items) {
    return [...items].sort((a, b) => {
      const pa = PRIORITY_ORDER[a.priority] ?? 1;
      const pb = PRIORITY_ORDER[b.priority] ?? 1;
      if (pa !== pb) return pa - pb;
      if (a.dueDate && b.dueDate && a.dueDate !== b.dueDate) {
        return a.dueDate < b.dueDate ? -1 : 1;
      }
      if (a.dueDate && !b.dueDate) return -1;
      if (!a.dueDate && b.dueDate) return 1;
      if (a.createdAt !== b.createdAt) {
        return a.createdAt < b.createdAt ? -1 : 1;
      }
      return a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
    });
  }

  function sortCompletedItems(items) {
    return [...items].sort((a, b) => {
      const ta = a.completedAt || a.updatedAt || a.createdAt;
      const tb = b.completedAt || b.updatedAt || b.createdAt;
      if (ta !== tb) return ta > tb ? -1 : 1;
      return a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
    });
  }

  async function createInitialInbox() {
    const inbox = { id: createId('l'), name: 'Inbox', createdAt: nowIso() };
    const payload = serializeStatePayload(inbox.id, [inbox]);
    await storageSetChecked(STATE_KEY, payload);
    state.lists = [inbox];
    state.activeListId = inbox.id;
    state.itemsByList = Object.create(null);
    state.itemsByList[inbox.id] = [];
  }

  async function loadAll() {
    state.corrupt = null;
    ui.confirmResetCorrupt = false;
    setSaveStatus('loading');
    try {
      const rawState = await storageGet(STATE_KEY);
      if (rawState === null) {
        await createInitialInbox();
        clearErrorBanner();
        setSaveStatus('saved');
        render();
        return;
      }

      const validatedState = validateStateJson(rawState);
      if (!validatedState.ok) {
        state.corrupt = { message: validatedState.error };
        setSaveStatus('error', 'Data error');
        render();
        return;
      }

      const loadedItems = Object.create(null);
      const corruptErrors = [];
      for (const list of validatedState.value.lists) {
        const key = itemsKey(list.id);
        const rawItems = await storageGet(key);
        if (rawItems === null) {
          loadedItems[list.id] = [];
          continue;
        }
        const validatedItems = validateItemsJson(key, rawItems);
        if (!validatedItems.ok) {
          corruptErrors.push(validatedItems.error);
        } else {
          loadedItems[list.id] = validatedItems.value;
        }
      }

      if (corruptErrors.length > 0) {
        state.corrupt = { message: corruptErrors.join(' ') };
        setSaveStatus('error', 'Data error');
        render();
        return;
      }

      state.lists = validatedState.value.lists;
      state.activeListId = validatedState.value.activeListId;
      state.itemsByList = loadedItems;
      clearErrorBanner();
      setSaveStatus('saved');
      render();
    } catch (error) {
      setErrorBanner(cleanErrorMessage(error));
      setSaveStatus('error', 'Load failed');
      render();
    }
  }

  async function resetLocalData() {
    if (state.saving) return;
    state.saving = true;
    setSaveStatus('saving');
    try {
      const keys = await storageKeys();
      for (const key of keys) {
        if (key === STATE_KEY || key.startsWith(ITEMS_KEY_PREFIX)) {
          await storageDelete(key);
        }
      }
      state.corrupt = null;
      ui.confirmResetCorrupt = false;
      ui.editingTodoId = null;
      ui.confirmDeleteTodoId = null;
      ui.renamingListId = null;
      ui.confirmDeleteListId = null;
      ui.confirmClearCompleted = false;
      await createInitialInbox();
      clearErrorBanner();
      setSaveStatus('saved');
    } catch (error) {
      setErrorBanner(cleanErrorMessage(error));
      setSaveStatus('error', 'Reset failed');
    } finally {
      state.saving = false;
      render();
    }
  }

  async function selectList(listId) {
    if (listId === state.activeListId || !state.lists.some((list) => list.id === listId)) return;
    const payload = serializeStatePayload(listId, state.lists);
    await persistMutation(
      [{ key: STATE_KEY, payload }],
      () => {
        state.activeListId = listId;
        ui.editingTodoId = null;
        ui.confirmDeleteTodoId = null;
        ui.confirmClearCompleted = false;
      },
    );
  }

  async function addList() {
    const name = els.newListName.value.trim();
    if (!name) return;
    if (name.length > MAX_LIST_NAME_LEN) {
      setErrorBanner(`List name must be at most ${MAX_LIST_NAME_LEN} characters.`);
      return;
    }
    if (state.lists.length >= MAX_LISTS) {
      setErrorBanner(`You can have at most ${MAX_LISTS} lists.`);
      return;
    }
    const nextList = { id: createId('l'), name, createdAt: nowIso() };
    const nextLists = [...state.lists, nextList];
    const payload = serializeStatePayload(nextList.id, nextLists);
    const saved = await persistMutation(
      [{ key: STATE_KEY, payload }],
      () => {
        state.lists = nextLists;
        state.activeListId = nextList.id;
        state.itemsByList[nextList.id] = [];
        els.newListName.value = '';
        ui.editingTodoId = null;
        ui.confirmDeleteTodoId = null;
        ui.confirmClearCompleted = false;
      },
    );
    if (saved) els.quickTitle.focus();
  }

  async function renameList(listId, rawName) {
    const name = rawName.trim();
    if (!name) {
      setErrorBanner('List name cannot be empty.');
      return;
    }
    if (name.length > MAX_LIST_NAME_LEN) {
      setErrorBanner(`List name must be at most ${MAX_LIST_NAME_LEN} characters.`);
      return;
    }
    const existing = state.lists.find((list) => list.id === listId);
    if (!existing) return;
    if (existing.name === name) {
      ui.renamingListId = null;
      render();
      return;
    }
    const nextLists = state.lists.map((list) => (list.id === listId ? { ...list, name } : list));
    const payload = serializeStatePayload(state.activeListId, nextLists);
    await persistMutation(
      [{ key: STATE_KEY, payload }],
      () => {
        state.lists = nextLists;
        ui.renamingListId = null;
      },
    );
  }

  async function deleteList(listId) {
    if (state.lists.length <= 1) {
      setErrorBanner('The last remaining list cannot be deleted.');
      return;
    }
    const nextLists = state.lists.filter((list) => list.id !== listId);
    if (nextLists.length === state.lists.length) return;
    const nextActiveId = state.activeListId === listId ? nextLists[0].id : state.activeListId;
    const payload = serializeStatePayload(nextActiveId, nextLists);
    const saved = await persistMutation(
      [{ key: STATE_KEY, payload }],
      () => {
        state.lists = nextLists;
        state.activeListId = nextActiveId;
        delete state.itemsByList[listId];
        ui.confirmDeleteListId = null;
        ui.renamingListId = null;
        ui.editingTodoId = null;
        ui.confirmDeleteTodoId = null;
        ui.confirmClearCompleted = false;
      },
    );
    if (saved) {
      try {
        await storageDelete(itemsKey(listId));
      } catch (error) {
        setErrorBanner(`List removed, but cleaning up old items failed: ${cleanErrorMessage(error)}`);
      }
    }
  }

  async function addTodo() {
    if (!state.activeListId) return;
    const title = els.quickTitle.value.trim();
    if (!title) return;
    if (title.length > MAX_TITLE_LEN) {
      setErrorBanner(`Title must be at most ${MAX_TITLE_LEN} characters.`);
      return;
    }
    const priority = els.quickPriority.value;
    if (!(priority in PRIORITY_ORDER)) {
      setErrorBanner('Invalid priority selected.');
      return;
    }
    const dueRaw = els.quickDue.value.trim();
    if (dueRaw && !isValidYmd(dueRaw)) {
      setErrorBanner('Due date must be a valid YYYY-MM-DD date.');
      return;
    }
    const listId = state.activeListId;
    const current = state.itemsByList[listId] || [];
    if (current.length >= MAX_ITEMS_PER_LIST) {
      setErrorBanner(`Each list can hold at most ${MAX_ITEMS_PER_LIST} items.`);
      return;
    }
    const now = nowIso();
    const item = {
      id: createId('t'),
      title,
      description: '',
      priority,
      dueDate: dueRaw || null,
      completed: false,
      createdAt: now,
      updatedAt: now,
      completedAt: null,
    };
    const nextItems = [...current, item];
    const payload = serializeItemsPayload(nextItems);
    const saved = await persistMutation(
      [{ key: itemsKey(listId), payload }],
      () => {
        state.itemsByList[listId] = nextItems;
        els.quickTitle.value = '';
        els.quickDue.value = '';
        els.quickPriority.value = 'normal';
      },
    );
    if (saved) els.quickTitle.focus();
  }

  async function toggleTodo(todoId, completed) {
    const listId = state.activeListId;
    if (!listId) return;
    const current = state.itemsByList[listId] || [];
    const now = nowIso();
    const nextItems = current.map((item) => (
      item.id === todoId
        ? {
          ...item,
          completed,
          updatedAt: now,
          completedAt: completed ? now : null,
        }
        : item
    ));
    const payload = serializeItemsPayload(nextItems);
    await persistMutation(
      [{ key: itemsKey(listId), payload }],
      () => {
        state.itemsByList[listId] = nextItems;
      },
    );
  }

  async function saveTodoEdit(todoId, draft) {
    const listId = state.activeListId;
    if (!listId) return;
    const title = draft.title.trim();
    if (!title) {
      setErrorBanner('Title is required.');
      return;
    }
    if (title.length > MAX_TITLE_LEN) {
      setErrorBanner(`Title must be at most ${MAX_TITLE_LEN} characters.`);
      return;
    }
    if (draft.description.length > MAX_DESC_LEN) {
      setErrorBanner(`Description must be at most ${MAX_DESC_LEN} characters.`);
      return;
    }
    if (!(draft.priority in PRIORITY_ORDER)) {
      setErrorBanner('Invalid priority.');
      return;
    }
    const dueRaw = draft.dueDate.trim();
    if (dueRaw && !isValidYmd(dueRaw)) {
      setErrorBanner('Due date must be a valid YYYY-MM-DD date.');
      return;
    }
    const current = state.itemsByList[listId] || [];
    const now = nowIso();
    const nextItems = current.map((item) => (
      item.id === todoId
        ? {
          ...item,
          title,
          description: draft.description,
          priority: draft.priority,
          dueDate: dueRaw || null,
          updatedAt: now,
        }
        : item
    ));
    const payload = serializeItemsPayload(nextItems);
    await persistMutation(
      [{ key: itemsKey(listId), payload }],
      () => {
        state.itemsByList[listId] = nextItems;
        ui.editingTodoId = null;
      },
    );
  }

  async function deleteTodo(todoId) {
    const listId = state.activeListId;
    if (!listId) return;
    const current = state.itemsByList[listId] || [];
    const nextItems = current.filter((item) => item.id !== todoId);
    const payload = serializeItemsPayload(nextItems);
    await persistMutation(
      [{ key: itemsKey(listId), payload }],
      () => {
        state.itemsByList[listId] = nextItems;
        if (ui.editingTodoId === todoId) ui.editingTodoId = null;
        if (ui.confirmDeleteTodoId === todoId) ui.confirmDeleteTodoId = null;
      },
    );
  }

  async function clearCompleted() {
    const listId = state.activeListId;
    if (!listId) return;
    const current = state.itemsByList[listId] || [];
    const nextItems = current.filter((item) => !item.completed);
    const payload = serializeItemsPayload(nextItems);
    await persistMutation(
      [{ key: itemsKey(listId), payload }],
      () => {
        state.itemsByList[listId] = nextItems;
        ui.confirmClearCompleted = false;
        if (ui.editingTodoId && !nextItems.some((item) => item.id === ui.editingTodoId)) {
          ui.editingTodoId = null;
        }
      },
    );
  }

  function render() {
    renderSaveStatus();
    renderBanner();

    if (state.corrupt) {
      els.corruptPanel.hidden = false;
      els.layout.hidden = true;
      els.corruptMessage.textContent = state.corrupt.message;
      els.resetConfirmBar.hidden = !ui.confirmResetCorrupt;
      els.resetLocalBtn.hidden = ui.confirmResetCorrupt;
      return;
    }

    els.corruptPanel.hidden = true;
    els.layout.hidden = false;

    renderListRail();
    renderWorkspace();
  }

  function renderListRail() {
    els.listCount.textContent = `${state.lists.length} / ${MAX_LISTS}`;
    const atLimit = state.lists.length >= MAX_LISTS;
    els.newListName.disabled = state.saving || atLimit;
    els.addListBtn.disabled = state.saving || atLimit;
    els.newListName.placeholder = atLimit ? 'Max 20 lists reached' : 'New list…';

    els.listItems.replaceChildren();
    const canDeleteAny = state.lists.length > 1;

    for (const list of state.lists) {
      const li = el('li', 'list-row');
      li.dataset.listId = list.id;

      if (ui.renamingListId === list.id) {
        const form = el('form', 'list-rename-form');
        const input = document.createElement('input');
        input.type = 'text';
        input.className = 'list-rename-input';
        input.maxLength = MAX_LIST_NAME_LEN;
        input.value = list.name;
        input.setAttribute('aria-label', 'Rename list');

        const saveBtn = el('button', 'primary list-rename-save', 'Save');
        saveBtn.type = 'submit';
        const cancelBtn = el('button', 'list-rename-cancel', 'Cancel');
        cancelBtn.type = 'button';

        cancelBtn.addEventListener('click', () => {
          ui.renamingListId = null;
          render();
        });
        input.addEventListener('keydown', (event) => {
          if (event.key === 'Escape') {
            event.preventDefault();
            ui.renamingListId = null;
            render();
          }
        });
        form.addEventListener('submit', (event) => {
          event.preventDefault();
          void renameList(list.id, input.value);
        });

        form.append(input, saveBtn, cancelBtn);
        li.append(form);
        els.listItems.append(li);
        if (ui.focusRename) {
          ui.focusRename = false;
          setTimeout(() => {
            input.focus();
            input.select();
          }, 0);
        }
        continue;
      }

      const rowMain = el('div', 'list-row-main');
      const selectBtn = el('button', `list-select-btn${list.id === state.activeListId ? ' active' : ''}`);
      selectBtn.type = 'button';
      selectBtn.dataset.listId = list.id;
      selectBtn.append(
        el('span', 'list-name', list.name),
        el('span', 'list-open-count', String(openCountFor(list.id))),
      );
      selectBtn.addEventListener('click', () => void selectList(list.id));

      const actions = el('div', 'list-row-actions');
      const renameBtn = el('button', 'icon-btn list-rename-btn');
      renameBtn.type = 'button';
      renameBtn.title = `Rename ${list.name}`;
      renameBtn.setAttribute('aria-label', `Rename ${list.name}`);
      renameBtn.append(svgIcon(ICON_PENCIL, 13));
      renameBtn.disabled = state.saving;
      renameBtn.addEventListener('click', () => {
        ui.renamingListId = list.id;
        ui.focusRename = true;
        ui.confirmDeleteListId = null;
        render();
      });

      const deleteBtn = el('button', 'icon-btn danger-hover list-delete-btn');
      deleteBtn.type = 'button';
      deleteBtn.title = canDeleteAny ? `Delete ${list.name}` : 'At least one list is required';
      deleteBtn.setAttribute('aria-label', `Delete ${list.name}`);
      deleteBtn.append(svgIcon(ICON_TRASH, 13));
      deleteBtn.disabled = state.saving || !canDeleteAny;
      deleteBtn.addEventListener('click', () => {
        if (!canDeleteAny) return;
        ui.confirmDeleteListId = ui.confirmDeleteListId === list.id ? null : list.id;
        ui.renamingListId = null;
        render();
      });

      actions.append(renameBtn, deleteBtn);
      rowMain.append(selectBtn, actions);
      li.append(rowMain);

      if (ui.confirmDeleteListId === list.id) {
        const count = (state.itemsByList[list.id] || []).length;
        const confirmBox = el('div', 'inline-confirm list-delete-confirm');
        const label = count === 1 ? '1 item' : `${count} items`;
        confirmBox.append(el('span', null, `Delete "${list.name}" and ${label}?`));
        const confirmActions = el('div', 'inline-confirm-actions');
        const yesBtn = el('button', 'danger list-delete-confirm-btn', 'Delete');
        yesBtn.type = 'button';
        yesBtn.disabled = state.saving;
        yesBtn.addEventListener('click', () => void deleteList(list.id));
        const noBtn = el('button', 'list-delete-cancel-btn', 'Cancel');
        noBtn.type = 'button';
        noBtn.addEventListener('click', () => {
          ui.confirmDeleteListId = null;
          render();
        });
        confirmActions.append(yesBtn, noBtn);
        confirmBox.append(confirmActions);
        li.append(confirmBox);
      }

      els.listItems.append(li);
    }
  }

  function renderWorkspace() {
    const list = activeList();
    const items = activeItems();
    const totalOpen = items.filter((item) => !item.completed).length;
    const totalDone = items.length - totalOpen;

    els.activeListTitle.textContent = list ? list.name : 'Todo';
    els.activeListStats.textContent = items.length
      ? `${totalOpen} open · ${totalDone} done`
      : '0 items';

    els.clearCompletedBtn.hidden = totalDone === 0;
    els.clearCompletedBtn.disabled = state.saving || totalDone === 0;
    if (ui.confirmClearCompleted && totalDone > 0) {
      els.clearCompletedText.textContent = `Clear ${totalDone} completed ${totalDone === 1 ? 'item' : 'items'} in "${list ? list.name : ''}"?`;
      els.clearCompletedConfirm.hidden = false;
    } else {
      ui.confirmClearCompleted = false;
      els.clearCompletedConfirm.hidden = true;
    }

    els.quickSubmit.disabled = state.saving || !list;
    els.searchClear.hidden = !ui.search;

    for (const button of els.filterStatus.querySelectorAll('button[data-status]')) {
      button.classList.toggle('on', button.dataset.status === ui.statusFilter);
    }
    for (const button of els.filterPriority.querySelectorAll('button[data-priority]')) {
      button.classList.toggle('on', button.dataset.priority === ui.priorityFilter);
    }

    const query = ui.search.trim().toLowerCase();
    const matched = items.filter((item) => {
      if (ui.priorityFilter !== 'all' && item.priority !== ui.priorityFilter) return false;
      if (query) {
        const hayTitle = item.title.toLowerCase();
        const hayDesc = (item.description || '').toLowerCase();
        if (!hayTitle.includes(query) && !hayDesc.includes(query)) return false;
      }
      return true;
    });

    const openItems = sortOpenItems(matched.filter((item) => !item.completed));
    const completedItems = sortCompletedItems(matched.filter((item) => item.completed));

    const visibleOpen = ui.statusFilter === 'done' ? [] : openItems;
    const visibleDone = ui.statusFilter === 'open' ? [] : completedItems;

    els.todoOpenList.replaceChildren();
    els.todoCompletedList.replaceChildren();
    els.todoEmpty.replaceChildren();

    const hasSearchOrPriority = Boolean(query) || ui.priorityFilter !== 'all';

    if (items.length === 0) {
      els.todoEmpty.hidden = false;
      els.todoEmpty.append(el('div', null, 'No todos in this list yet. Add one above to get started.'));
      els.todoCompletedGroup.hidden = true;
      return;
    }

    if (visibleOpen.length === 0 && visibleDone.length === 0) {
      els.todoEmpty.hidden = false;
      if (ui.statusFilter === 'open' && !hasSearchOrPriority) {
        els.todoEmpty.append(el('div', null, 'All caught up — no open todos in this list.'));
      } else if (ui.statusFilter === 'done' && !hasSearchOrPriority) {
        els.todoEmpty.append(el('div', null, 'No completed todos in this list yet.'));
      } else {
        els.todoEmpty.append(el('div', null, 'No todos match the current search or filters.'));
        const resetBtn = el('button', 'ghost', 'Reset filters');
        resetBtn.type = 'button';
        resetBtn.id = 'reset-filters-btn';
        resetBtn.addEventListener('click', () => {
          ui.search = '';
          ui.statusFilter = 'all';
          ui.priorityFilter = 'all';
          els.searchInput.value = '';
          render();
        });
        els.todoEmpty.append(resetBtn);
      }
      els.todoCompletedGroup.hidden = true;
      return;
    }

    if (visibleOpen.length === 0 && ui.statusFilter === 'all' && visibleDone.length > 0) {
      els.todoEmpty.hidden = false;
      els.todoEmpty.append(el('div', null, hasSearchOrPriority ? 'No open todos match the current filters.' : 'All caught up — no open todos in this list.'));
    } else {
      els.todoEmpty.hidden = true;
    }

    const today = todayYmd();
    for (const todo of visibleOpen) {
      els.todoOpenList.append(renderTodoItem(todo, today));
    }

    if (visibleDone.length > 0) {
      els.todoCompletedGroup.hidden = false;
      els.todoCompletedCount.textContent = String(visibleDone.length);
      els.todoCompletedGroup.open = ui.statusFilter === 'done' ? true : ui.completedExpanded;
      for (const todo of visibleDone) {
        els.todoCompletedList.append(renderTodoItem(todo, today));
      }
    } else {
      els.todoCompletedGroup.hidden = true;
      els.todoCompletedCount.textContent = '0';
    }
  }

  function renderTodoItem(todo, today) {
    const itemEl = el('div', `todo-item${todo.completed ? ' completed' : ''}`);
    itemEl.dataset.id = todo.id;

    if (ui.editingTodoId === todo.id) {
      itemEl.append(renderTodoEditor(todo));
      return itemEl;
    }

    const row = el('div', 'todo-row');

    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox';
    checkbox.className = 'todo-check';
    checkbox.checked = todo.completed;
    checkbox.disabled = state.saving;
    checkbox.setAttribute('aria-label', todo.completed ? `Reopen ${todo.title}` : `Complete ${todo.title}`);
    checkbox.addEventListener('change', () => void toggleTodo(todo.id, checkbox.checked));

    const content = el('div', 'todo-content');
    const top = el('div', 'todo-top');
    top.append(el('span', 'todo-title', todo.title));

    const priorityLabel = PRIORITY_LABELS[todo.priority] || 'Normal';
    top.append(el('span', `badge priority-badge priority-${todo.priority}`, priorityLabel));

    if (todo.dueDate) {
      let dueClass = 'badge due-badge';
      let dueText = `Due ${todo.dueDate}`;
      if (!todo.completed && todo.dueDate < today) {
        dueClass += ' overdue';
        dueText = `Overdue · ${todo.dueDate}`;
      } else if (!todo.completed && todo.dueDate === today) {
        dueClass += ' due-today';
        dueText = `Today · ${todo.dueDate}`;
      }
      top.append(el('span', dueClass, dueText));
    }
    content.append(top);

    if (todo.description) {
      content.append(el('div', 'todo-desc', todo.description));
    }

    const actions = el('div', 'todo-actions');
    const editBtn = el('button', 'icon-btn todo-edit-btn');
    editBtn.type = 'button';
    editBtn.title = 'Edit todo';
    editBtn.setAttribute('aria-label', `Edit ${todo.title}`);
    editBtn.disabled = state.saving;
    editBtn.append(svgIcon(ICON_PENCIL, 14));
    editBtn.addEventListener('click', () => {
      ui.editingTodoId = todo.id;
      ui.focusEditor = true;
      ui.confirmDeleteTodoId = null;
      render();
    });

    const deleteBtn = el('button', 'icon-btn danger-hover todo-delete-btn');
    deleteBtn.type = 'button';
    deleteBtn.title = 'Delete todo';
    deleteBtn.setAttribute('aria-label', `Delete ${todo.title}`);
    deleteBtn.disabled = state.saving;
    deleteBtn.append(svgIcon(ICON_TRASH, 14));
    deleteBtn.addEventListener('click', () => {
      ui.confirmDeleteTodoId = ui.confirmDeleteTodoId === todo.id ? null : todo.id;
      render();
    });

    actions.append(editBtn, deleteBtn);
    row.append(checkbox, content, actions);
    itemEl.append(row);

    if (ui.confirmDeleteTodoId === todo.id) {
      const confirmBar = el('div', 'inline-confirm todo-row-confirm');
      confirmBar.append(el('span', null, 'Delete this todo?'));
      const confirmActions = el('div', 'inline-confirm-actions');
      const yesBtn = el('button', 'danger todo-delete-confirm-btn', 'Delete');
      yesBtn.type = 'button';
      yesBtn.disabled = state.saving;
      yesBtn.addEventListener('click', () => void deleteTodo(todo.id));
      const noBtn = el('button', 'todo-delete-cancel-btn', 'Cancel');
      noBtn.type = 'button';
      noBtn.addEventListener('click', () => {
        ui.confirmDeleteTodoId = null;
        render();
      });
      confirmActions.append(yesBtn, noBtn);
      confirmBar.append(confirmActions);
      itemEl.append(confirmBar);
    }

    return itemEl;
  }

  function renderTodoEditor(todo) {
    const form = el('form', 'todo-editor');

    const titleLabel = el('label', null, 'Title');
    const titleInput = document.createElement('input');
    titleInput.type = 'text';
    titleInput.className = 'edit-title';
    titleInput.maxLength = MAX_TITLE_LEN;
    titleInput.required = true;
    titleInput.value = todo.title;
    titleLabel.append(titleInput);

    const descLabel = el('label', null, 'Description');
    const descInput = document.createElement('textarea');
    descInput.className = 'edit-description';
    descInput.maxLength = MAX_DESC_LEN;
    descInput.placeholder = 'Optional notes (up to 2000 characters)…';
    descInput.value = todo.description || '';
    descLabel.append(descInput);

    const row = el('div', 'editor-row');
    const priorityLabel = el('label', null, 'Priority');
    const prioritySelect = document.createElement('select');
    prioritySelect.className = 'edit-priority';
    for (const value of ['high', 'normal', 'low']) {
      const option = document.createElement('option');
      option.value = value;
      option.textContent = PRIORITY_LABELS[value];
      option.selected = todo.priority === value;
      prioritySelect.append(option);
    }
    priorityLabel.append(prioritySelect);

    const dueLabel = el('label', null, 'Due date');
    const dueInput = document.createElement('input');
    dueInput.type = 'date';
    dueInput.className = 'edit-due';
    dueInput.value = todo.dueDate || '';
    dueLabel.append(dueInput);
    row.append(priorityLabel, dueLabel);

    const actions = el('div', 'editor-actions');
    const leftActions = el('div', 'editor-actions-left');
    const rightActions = el('div', 'editor-actions-right');

    const confirmBar = el('div', 'inline-confirm');
    confirmBar.hidden = true;
    confirmBar.append(el('span', null, 'Delete this todo permanently?'));
    const confirmActions = el('div', 'inline-confirm-actions');
    const yesBtn = el('button', 'danger edit-delete-confirm-btn', 'Confirm delete');
    yesBtn.type = 'button';
    yesBtn.disabled = state.saving;
    yesBtn.addEventListener('click', () => void deleteTodo(todo.id));
    const noBtn = el('button', 'edit-delete-cancel-btn', 'Keep');
    noBtn.type = 'button';
    noBtn.addEventListener('click', () => {
      confirmBar.hidden = true;
    });
    confirmActions.append(yesBtn, noBtn);
    confirmBar.append(confirmActions);

    const deleteBtn = el('button', 'ghost edit-delete-btn', 'Delete');
    deleteBtn.type = 'button';
    deleteBtn.disabled = state.saving;
    deleteBtn.addEventListener('click', () => {
      confirmBar.hidden = !confirmBar.hidden;
    });
    leftActions.append(deleteBtn);

    const cancelBtn = el('button', 'edit-cancel-btn', 'Cancel');
    cancelBtn.type = 'button';
    cancelBtn.addEventListener('click', () => {
      ui.editingTodoId = null;
      render();
    });

    const saveBtn = el('button', 'primary edit-save-btn', 'Save');
    saveBtn.type = 'submit';
    saveBtn.disabled = state.saving;
    rightActions.append(cancelBtn, saveBtn);
    actions.append(leftActions, rightActions);

    const submitEdit = () => {
      void saveTodoEdit(todo.id, {
        title: titleInput.value,
        description: descInput.value,
        priority: prioritySelect.value,
        dueDate: dueInput.value,
      });
    };

    form.addEventListener('submit', (event) => {
      event.preventDefault();
      submitEdit();
    });

    form.addEventListener('keydown', (event) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        ui.editingTodoId = null;
        render();
      } else if (event.key === 'Enter' && event.target === descInput && (event.ctrlKey || event.metaKey)) {
        event.preventDefault();
        submitEdit();
      }
    });

    form.append(titleLabel, descLabel, row, actions, confirmBar);

    if (ui.focusEditor) {
      ui.focusEditor = false;
      setTimeout(() => titleInput.focus(), 0);
    }
    return form;
  }

  async function boot() {
    els.saveStatus = $('save-status');
    els.errorBanner = $('error-banner');
    els.errorBannerText = $('error-banner-text');
    els.errorDismiss = $('error-dismiss');
    els.corruptPanel = $('corrupt-panel');
    els.corruptMessage = $('corrupt-message');
    els.resetLocalBtn = $('reset-local-btn');
    els.resetConfirmBar = $('reset-confirm-bar');
    els.resetConfirmBtn = $('reset-confirm-btn');
    els.resetCancelBtn = $('reset-cancel-btn');
    els.layout = $('layout');
    els.listCount = $('list-count');
    els.listItems = $('list-items');
    els.addListForm = $('add-list-form');
    els.newListName = $('new-list-name');
    els.addListBtn = $('add-list-btn');
    els.activeListTitle = $('active-list-title');
    els.activeListStats = $('active-list-stats');
    els.clearCompletedBtn = $('clear-completed-btn');
    els.clearCompletedConfirm = $('clear-completed-confirm');
    els.clearCompletedText = $('clear-completed-text');
    els.clearCompletedYes = $('clear-completed-yes');
    els.clearCompletedNo = $('clear-completed-no');
    els.quickAdd = $('quick-add');
    els.quickTitle = $('quick-title');
    els.quickPriority = $('quick-priority');
    els.quickDue = $('quick-due');
    els.quickSubmit = $('quick-submit');
    els.searchInput = $('search-input');
    els.searchClear = $('search-clear');
    els.filterStatus = $('filter-status');
    els.filterPriority = $('filter-priority');
    els.todoEmpty = $('todo-empty');
    els.todoOpenList = $('todo-open-list');
    els.todoCompletedGroup = $('todo-completed-group');
    els.todoCompletedCount = $('todo-completed-count');
    els.todoCompletedList = $('todo-completed-list');

    try {
      const context = api && typeof api.context === 'function' ? await api.context() : null;
      document.documentElement.dataset.theme = context && context.theme === 'dark' ? 'dark' : 'light';
    } catch {
      document.documentElement.dataset.theme = 'light';
    }

    els.errorDismiss.addEventListener('click', () => clearErrorBanner());

    els.resetLocalBtn.addEventListener('click', () => {
      ui.confirmResetCorrupt = true;
      render();
    });
    els.resetCancelBtn.addEventListener('click', () => {
      ui.confirmResetCorrupt = false;
      render();
    });
    els.resetConfirmBtn.addEventListener('click', () => void resetLocalData());

    els.addListForm.addEventListener('submit', (event) => {
      event.preventDefault();
      void addList();
    });

    els.clearCompletedBtn.addEventListener('click', () => {
      ui.confirmClearCompleted = !ui.confirmClearCompleted;
      render();
    });
    els.clearCompletedYes.addEventListener('click', () => void clearCompleted());
    els.clearCompletedNo.addEventListener('click', () => {
      ui.confirmClearCompleted = false;
      render();
    });

    els.quickAdd.addEventListener('submit', (event) => {
      event.preventDefault();
      void addTodo();
    });

    els.searchInput.addEventListener('input', () => {
      ui.search = els.searchInput.value;
      render();
    });

    els.searchClear.addEventListener('click', () => {
      ui.search = '';
      els.searchInput.value = '';
      els.searchInput.focus();
      render();
    });

    els.filterStatus.addEventListener('click', (event) => {
      const button = event.target.closest('button[data-status]');
      if (!button) return;
      ui.statusFilter = button.dataset.status;
      render();
    });

    els.filterPriority.addEventListener('click', (event) => {
      const button = event.target.closest('button[data-priority]');
      if (!button) return;
      ui.priorityFilter = button.dataset.priority;
      render();
    });

    els.todoCompletedGroup.addEventListener('toggle', () => {
      if (ui.statusFilter !== 'done') {
        ui.completedExpanded = els.todoCompletedGroup.open;
      }
    });

    await loadAll();
  }

  boot().catch((error) => {
    const banner = $('error-banner');
    const bannerText = $('error-banner-text');
    if (banner && bannerText) {
      banner.hidden = false;
      bannerText.textContent = `Failed to start: ${cleanErrorMessage(error)}`;
    }
  });
})();
