// "Plans" on the Usage page: what is left of the coding subscriptions signed in on this computer.
// It sits above the filters because neither the period nor the project applies to it.
import { percentLeft, resetText, showsPlan, type PlanId, type PlanInfo, type PlanQuota, type PlanWindow } from '../../shared/planQuota';

export interface PlanBridge {
  plansList(): Promise<PlanInfo[]>;
  plansRead(id: PlanId, force: boolean): Promise<PlanQuota | null>;
}

const LOW_PERCENT_LEFT = 20;
const COUNTDOWN_MS = 60_000;
/** The tools that had an allowance last time, so their cards can hold their place while it is read again. */
const KNOWN_PLANS_KEY = 'coreai.usage.plans';

/** Fills itself in: the CLIs take seconds, and the rest of the page must not wait for them. */
export function planSection(bridge: PlanBridge): HTMLElement {
  const root = el('section', 'usage-plans');
  root.hidden = true;
  void bridge.plansList().then((plans) => {
    if (plans.length > 0) mount(root, plans, bridge);
  }).catch(() => undefined);
  return root;
}

function mount(root: HTMLElement, plans: PlanInfo[], bridge: PlanBridge): void {
  const quotas = new Map<PlanId, PlanQuota | null>();
  const loading = new Set<PlanId>();
  const known = knownPlans();
  const cards = new Map(plans.map((plan) => [plan.id, el('div', 'usage-card usage-plan')]));
  const refresh = el('button', 'btn small', 'Refresh');
  refresh.type = 'button';

  const draw = (plan: PlanInfo): void => {
    const card = cards.get(plan.id) as HTMLElement;
    const quota = quotas.get(plan.id) ?? null;
    card.hidden = !showsPlan(quota?.reading ?? null, known.has(plan.id));
    card.replaceChildren(...planCard(plan, quota, loading.has(plan.id)));
    card.classList.toggle('loading', loading.has(plan.id) && quotas.has(plan.id));
    root.hidden = [...cards.values()].every((entry) => entry.hidden);
    refresh.disabled = loading.size > 0;
    refresh.textContent = loading.size > 0 ? 'Refreshing…' : 'Refresh';
  };
  const load = (force: boolean): void => {
    for (const plan of plans) {
      loading.add(plan.id);
      draw(plan);
      void bridge.plansRead(plan.id, force).catch(() => null).then((quota) => {
        loading.delete(plan.id);
        quotas.set(plan.id, quota);
        remember(known, plan.id, quota);
        draw(plan);
      });
    }
  };
  refresh.onclick = () => load(true);

  const head = el('div', 'usage-card-head');
  const title = el('div');
  title.append(
    el('h3', undefined, 'Plans'),
    el('div', 'usage-card-note', 'What is left of the subscriptions signed in to these tools. Chats in this app don\'t use them.'),
  );
  head.append(title, refresh);
  const grid = el('div', 'usage-plan-grid');
  grid.append(...cards.values());
  root.replaceChildren(head, grid);
  load(false);

  // Only the countdown moves by itself; new numbers are fetched when someone asks for them.
  const countdown = window.setInterval(() => {
    if (!root.isConnected) window.clearInterval(countdown);
    else for (const plan of plans) draw(plan);
  }, COUNTDOWN_MS);
}

function knownPlans(): Set<string> {
  try {
    const stored: unknown = JSON.parse(localStorage.getItem(KNOWN_PLANS_KEY) ?? '[]');
    return new Set(Array.isArray(stored) ? stored : []);
  } catch {
    return new Set();
  }
}

/** A failed reading proves nothing either way, so it changes nothing. */
function remember(known: Set<string>, id: PlanId, quota: PlanQuota | null): void {
  if (!quota || quota.reading.state === 'error') return;
  if (quota.reading.state === 'ok') known.add(id);
  else known.delete(id);
  localStorage.setItem(KNOWN_PLANS_KEY, JSON.stringify([...known]));
}

function planCard(plan: PlanInfo, quota: PlanQuota | null, loading: boolean): HTMLElement[] {
  const head = el('div', 'usage-plan-head');
  head.append(el('h4', undefined, plan.name));
  const reading = quota?.reading;
  if (reading?.state === 'ok') {
    if (reading.tier) head.append(el('span', 'usage-plan-tier', reading.tier));
    if (reading.blocked) head.append(el('span', 'usage-plan-blocked', 'Limit reached'));
  }
  if (!reading) return [head, note(loading ? 'Checking…' : 'Could not check this plan.')];
  if (reading.state === 'error') return [head, note(reading.message)];
  if (reading.state !== 'ok') return [head];
  const content: HTMLElement[] = [head];
  const now = Date.now();
  for (const group of reading.groups) {
    if (group.label) {
      const title = el('div', 'usage-plan-group', group.label);
      if (group.models.length) title.append(el('small', undefined, group.models.join(', ')));
      content.push(title);
    }
    content.push(...group.windows.map((window) => windowRow(window, now)));
  }
  if (quota.refreshError) {
    const time = new Date(quota.fetchedAt).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
    const stale = note(`Could not refresh. Showing ${time}.`);
    stale.title = quota.refreshError;
    content.push(stale);
  }
  return content;
}

function windowRow(window: PlanWindow, now: number): HTMLElement {
  const left = Math.max(0, Math.min(100, 100 - window.usedPercent));
  const row = el('div', `usage-window${left <= 0 ? ' empty' : left <= LOW_PERCENT_LEFT ? ' low' : ''}`);
  const line = el('div', 'usage-window-line');
  const label = el('span', 'usage-window-label', window.label);
  label.title = window.label;
  const reset = el('span', 'usage-window-reset', resetText(window.resetsAt, now));
  if (window.resetsAt !== null) reset.title = new Date(window.resetsAt).toLocaleString();
  line.append(label, reset, el('b', undefined, `${percentLeft(window.usedPercent)} left`));
  const track = el('div', 'usage-window-track');
  const fill = el('i');
  fill.style.width = `${left}%`;
  track.append(fill);
  row.append(line, track);
  return row;
}

function note(text: string): HTMLElement {
  return el('div', 'usage-plan-note', text);
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}
