// ~/.core-ai/llm-providers.json is the direct-provider credential store shared with the CLI engine.
// It is deliberately separate from auth.json (server sign-in / environment switching) and from
// agent.properties (non-auth tuning): switching environments must never rewrite direct providers.
import { chmodSync, closeSync, existsSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { ANTIGRAVITY_PROTOCOL } from '../../shared/antigravity';
import { CHATGPT_PLAN_PROTOCOL } from '../../shared/chatGptPlan';

export const STORE_VERSION = 2;
export const V1_BACKUP_NAME = 'llm-providers.v1.bak';
export const PROTOCOL_OPENAI_COMPATIBLE = 'openai-compatible';
export const PROVIDER_TYPES = ['deepseek', 'openai', 'openrouter'] as const;
export type ProviderType = (typeof PROVIDER_TYPES)[number];
export const PRESET_KEYS = ['deepseek', 'minimax', 'openrouter', 'openai', 'custom'] as const;
export type PresetKey = (typeof PRESET_KEYS)[number];

const SLUG_PATTERN = /^[a-z0-9][a-z0-9_-]*$/;
const MAX_ID_LENGTH = 64;
const RESERVED_IDS = new Set(['server', 'litellm', 'llm', 'llmprovider', 'core-ai']);
const DEFAULT_CHAT_MODEL = 'gpt-4o';

const PRESET_DOMAINS: Record<string, string[]> = {
  deepseek: ['deepseek.com'],
  minimax: ['minimax.cn', 'minimaxi.com', 'minimax.io'],
  openrouter: ['openrouter.ai'],
  openai: ['openai.com'],
};

const REASONING_EFFORT_ALIASES: Record<string, 'none' | 'low' | 'high' | 'max'> = {
  none: 'none', off: 'none', disabled: 'none', disable: 'none', no: 'none', false: 'none',
  low: 'low', lowest: 'low', minimal: 'low', minimum: 'low', light: 'low', fast: 'low',
  medium: 'high', moderate: 'high', balanced: 'high', standard: 'high', default: 'high', normal: 'high', high: 'high', strong: 'high', hard: 'high',
  max: 'max', maximum: 'max', maximal: 'max', highest: 'max', xhigh: 'max', extrahigh: 'max', 'extra-high': 'max', ultra: 'max', extreme: 'max', aggressive: 'max', full: 'max',
};

export interface ReasoningEffortMap {
  [internalLevel: string]: string;
}

export interface LlmProviderProfile {
  id: string;
  protocol: string;
  preset?: string | null;
  type?: string | null;
  label: string;
  baseUrl: string;
  apiKey?: string;
  models: string[];
  defaultModel?: string | null;
  reasoningLevels: string[];
  /** Only for models that differ from `reasoningLevels`. */
  modelReasoningLevels?: Record<string, string[]>;
  reasoningEffortMap: ReasoningEffortMap;
  reasoningEffort?: string | null;
  legacyAliases: string[];
}

/** The level picked for each model, by connection; `off` leaves it to the model. The engine writes them. */
export type ThinkingLevels = Record<string, Record<string, string>>;

export interface ProviderStoreFile {
  version: number;
  /** "server" or a profile id; null/absent means the authoritative default resolution applies. */
  default?: string | null;
  serverModel?: string | null;
  thinkingLevels?: ThinkingLevels;
  profiles: LlmProviderProfile[];
}

export type EffectiveDefaultReason = 'explicit' | 'legacy' | 'first_direct' | 'signed_in_server' | 'none';

export interface EffectiveDefaultConnection {
  connectionId: string | null;
  kind: 'server' | 'direct' | null;
  label: string | null;
  endpointHost: string | null;
  defaultModel: string | null;
  reason: EffectiveDefaultReason;
}

export interface ProviderProfileView extends Omit<LlmProviderProfile, 'apiKey'> {
  hasApiKey: boolean;
  apiKeyHint: string | null;
  endpointHost: string | null;
  presetMismatch: boolean;
}

export interface ProviderStoreView {
  storePath: string;
  signedIn?: boolean;
  defaultConnection: string | null;
  /** What everything but the chats of this window starts with: chats from a phone, the CLI. Always a model. */
  effectiveDefaultConnection: EffectiveDefaultConnection;
  /** What a new chat in this window starts with; an agent of its own, such as Antigravity, can only be this. */
  newChat: EffectiveDefaultConnection;
  thinkingLevels: ThinkingLevels;
  defaultReason: EffectiveDefaultReason;
  activeServerHost: string | null;
  pendingReloadWorkspaces: string[];
  serverModel: string | null;
  profiles: ProviderProfileView[];
  error?: string;
}

export interface ProviderDraft {
  id?: string;
  originalId?: string;
  protocol?: string;
  preset?: string | null;
  type?: string | null;
  label?: string;
  baseUrl: string;
  models?: string[];
  defaultModel?: string | null;
  reasoningLevels?: string[];
  modelReasoningLevels?: Record<string, string[]>;
  reasoningEffortMap?: ReasoningEffortMap;
  reasoningEffort?: string | null;
  legacyAliases?: string[];
}

export interface RenameProfileOptions {
  addLegacyAlias?: boolean;
  clearReasoningEffortMap?: boolean;
  newPreset?: string | null;
  newLabel?: string;
}

export function providersFile(): string {
  return path.join(os.homedir(), '.core-ai', 'llm-providers.json');
}

export function blankStore(): ProviderStoreFile {
  return { version: STORE_VERSION, default: null, serverModel: null, profiles: [] };
}

export function isReservedId(id: string | null | undefined): boolean {
  if (typeof id !== 'string') return false;
  return RESERVED_IDS.has(id.trim().toLowerCase());
}

export function isValidSlug(id: string | null | undefined): boolean {
  if (typeof id !== 'string') return false;
  return id.length >= 1 && id.length <= MAX_ID_LENGTH && SLUG_PATTERN.test(id);
}

export function extractHost(url: string | null | undefined): string | null {
  if (typeof url !== 'string' || !url.trim()) return null;
  const trimmed = url.trim();
  try {
    const parsed = new URL(trimmed);
    return parsed.host || trimmed;
  } catch {
    return trimmed;
  }
}

export function slugifyLabel(label: string | null | undefined, existingIds: Iterable<string> = []): string {
  const taken = new Set<string>();
  for (const existing of existingIds) {
    if (existing) taken.add(existing.toLowerCase());
  }
  let base = String(label ?? '')
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^[^a-z0-9]+/, '')
    .replace(/[-_]+$/, '');
  if (!base || isReservedId(base)) base = 'provider';
  if (base.length > MAX_ID_LENGTH) base = base.slice(0, MAX_ID_LENGTH).replace(/[-_]+$/, '') || 'provider';
  if (!taken.has(base) && !isReservedId(base) && isValidSlug(base)) return base;
  for (let suffix = 2; suffix < 10_000; suffix++) {
    const tail = `-${suffix}`;
    const stem = base.slice(0, MAX_ID_LENGTH - tail.length).replace(/[-_]+$/, '') || 'provider';
    const candidate = `${stem}${tail}`;
    if (!taken.has(candidate) && !isReservedId(candidate) && isValidSlug(candidate)) return candidate;
  }
  return `provider-${Date.now()}`;
}

/**
 * The CLI engine keeps llm-providers.json and agent.properties together under ~/.core-ai, so a store
 * loaded from the default location also finds the legacy tuning file next to it.
 */
function agentPropertiesFileFor(file: string): string {
  return path.join(path.dirname(path.resolve(file)), 'agent.properties');
}

function readAgentPropertiesText(file: string): string | null {
  try {
    return readFileSync(file, 'utf8');
  } catch {
    return null;
  }
}

export function loadProviderStore(
  file: string = providersFile(),
  agentPropertiesFile: string = agentPropertiesFileFor(file),
): { store: ProviderStoreFile; error?: string } {
  if (!existsSync(file)) return { store: blankStore() };
  try {
    const parsed = JSON.parse(readFileSync(file, 'utf8')) as Partial<ProviderStoreFile>;
    const parsedVersion = typeof parsed.version === 'number' && Number.isInteger(parsed.version) ? parsed.version : null;
    const isV1 = parsedVersion === null || parsedVersion < STORE_VERSION;
    return { store: normalizeStore(parsed, isV1 ? readAgentPropertiesText(agentPropertiesFile) : null) };
  } catch (error) {
    return {
      store: blankStore(),
      error: `Provider store is unreadable: ${error instanceof Error ? error.message : String(error)}`,
    };
  }
}

function blankToNull(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  return trimmed ? trimmed : null;
}

function deduplicateStrings(values: unknown, lowercase: boolean): string[] {
  if (!Array.isArray(values)) return [];
  const seen = new Set<string>();
  const out: string[] = [];
  for (const entry of values) {
    if (typeof entry !== 'string') continue;
    const trimmed = entry.trim();
    if (!trimmed) continue;
    const item = lowercase ? trimmed.toLowerCase() : trimmed;
    if (seen.has(item)) continue;
    seen.add(item);
    out.push(item);
  }
  return out;
}

function normalizeEffortMap(raw: unknown): ReasoningEffortMap {
  const out: ReasoningEffortMap = {};
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return out;
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    const k = key.trim().toLowerCase();
    const v = typeof value === 'string' ? value.trim() : '';
    if (k && v) out[k] = v;
  }
  return out;
}

function normalizeModelLevels(raw: unknown): Record<string, string[]> {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {};
  return Object.fromEntries(Object.entries(raw as Record<string, unknown>)
    .map(([model, levels]) => [model, deduplicateStrings(levels, true)] as const)
    .filter(([, levels]) => levels.length > 0));
}

function normalizeThinkingLevels(raw: unknown): ThinkingLevels {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {};
  return Object.fromEntries(Object.entries(raw as Record<string, unknown>)
    .filter((entry): entry is [string, Record<string, unknown>] => Boolean(entry[1]) && typeof entry[1] === 'object')
    .map(([connection, levels]) => [connection.toLowerCase(), Object.fromEntries(Object.entries(levels)
      .filter((entry): entry is [string, string] => typeof entry[1] === 'string' && entry[1].length > 0))]));
}

export function normalizeEffortValue(effort: string | null | undefined): string | null {
  if (typeof effort !== 'string') return null;
  const trimmed = effort.trim().toLowerCase();
  if (!trimmed || trimmed === 'off') return null;
  return trimmed;
}

export function validateEffortValue(
  profile: Pick<LlmProviderProfile, 'reasoningLevels'>,
  effort: string | null | undefined,
): string | null {
  const normalized = normalizeEffortValue(effort);
  if (normalized === null) return null;
  const levels = profile.reasoningLevels ?? [];
  if (levels.length > 0) {
    const matched = levels.find((level) => level.toLowerCase() === normalized);
    if (!matched) {
      throw new Error(`reasoningEffort ${normalized} is not in reasoningLevels [${levels.join(', ')}]`);
    }
    return matched.trim().toLowerCase();
  }
  const parsed = REASONING_EFFORT_ALIASES[normalized];
  if (!parsed) throw new Error(`invalid reasoningEffort: ${normalized}`);
  return parsed;
}

function hasOddTrailingBackslashes(line: string): boolean {
  let count = 0;
  for (let index = line.length - 1; index >= 0 && line[index] === '\\'; index--) count++;
  return count % 2 === 1;
}

function unescapeProperty(value: string): string {
  return value.replace(/\\(u[0-9a-fA-F]{4}|.)/g, (_match, escape: string) => {
    if (escape.length === 5 && escape[0] === 'u') return String.fromCharCode(parseInt(escape.slice(1), 16));
    switch (escape) {
      case 't': return '\t';
      case 'n': return '\n';
      case 'r': return '\r';
      case 'f': return '\f';
      default: return escape;
    }
  });
}

function splitPropertyLine(line: string): { key: string; value: string } {
  let index = 0;
  while (index < line.length && /\s/.test(line[index])) index++;
  const keyStart = index;
  while (index < line.length) {
    const char = line[index];
    if (char === '\\') {
      index += 2;
      continue;
    }
    if (char === '=' || char === ':' || /\s/.test(char)) break;
    index++;
  }
  const key = unescapeProperty(line.slice(keyStart, index));
  while (index < line.length && /\s/.test(line[index])) index++;
  if (line[index] === '=' || line[index] === ':') index++;
  while (index < line.length && /\s/.test(line[index])) index++;
  return { key, value: line.slice(index) };
}

/** Reads one key from a Java properties file, following `\` continuations and escapes. */
function readAgentProperty(text: string, key: string): string | null {
  const lines = text.split(/\r?\n/);
  for (let index = 0; index < lines.length; index++) {
    if (/^\s*[#!]/.test(lines[index])) continue;
    let logical = lines[index];
    while (hasOddTrailingBackslashes(logical) && index + 1 < lines.length) {
      logical = logical.slice(0, -1) + lines[++index].replace(/^\s+/, '');
    }
    const entry = splitPropertyLine(logical);
    if (entry.key === key) return unescapeProperty(entry.value);
  }
  return null;
}

/**
 * Pre-v2 direct providers inherited the gateway-wide llm.request.extra_body unless their own
 * <type>.request.extra_body overrode it, so read the same legacy key the CLI engine used.
 */
function legacyWireEffort(profile: LlmProviderProfile, agentPropertiesText: string | null): string | null {
  const prefix = profile.type?.trim().toLowerCase();
  if (!prefix || !agentPropertiesText) return null;
  let json = readAgentProperty(agentPropertiesText, `${prefix}.request.extra_body`);
  if (!json?.trim() && prefix !== 'llm') json = readAgentProperty(agentPropertiesText, 'llm.request.extra_body');
  const trimmed = json?.trim();
  if (!trimmed || trimmed === '{}') return null;
  try {
    const parsed = JSON.parse(trimmed) as { reasoning_effort?: unknown };
    const effort = parsed?.reasoning_effort;
    return typeof effort === 'string' && effort.trim() ? effort.trim() : null;
  } catch {
    return null;
  }
}

function internalEffortLevel(wire: string, effortMap: ReasoningEffortMap): string | null {
  const normalized = wire.trim().toLowerCase();
  if (!normalized) return null;
  for (const [internal, mapped] of Object.entries(effortMap)) {
    if (typeof mapped === 'string' && mapped.trim().toLowerCase() === normalized) return internal.trim().toLowerCase();
  }
  return normalized;
}

/** Mirrors LlmProviderStore.migrateLegacyReasoningEffort: reverse-map the wire value onto the profile level. */
function migrateLegacyReasoningEffort(profile: LlmProviderProfile, agentPropertiesText: string | null): string | null {
  const wire = legacyWireEffort(profile, agentPropertiesText);
  if (wire === null) return null;
  const internal = internalEffortLevel(wire, profile.reasoningEffortMap);
  if (internal === null || internal === 'off') return null;
  if (profile.reasoningLevels.length > 0) {
    const direct = profile.reasoningLevels.find((level) => level.toLowerCase() === internal);
    if (direct) return direct.trim().toLowerCase();
    const parsed = REASONING_EFFORT_ALIASES[wire.trim().toLowerCase()];
    const matched = parsed ? profile.reasoningLevels.find((level) => level.toLowerCase() === parsed) : undefined;
    return matched ? matched.trim().toLowerCase() : null;
  }
  return REASONING_EFFORT_ALIASES[internal] ?? null;
}

export function normalizeStore(
  raw: Partial<ProviderStoreFile> | null | undefined,
  agentPropertiesText: string | null = null,
): ProviderStoreFile {
  const store = blankStore();
  if (!raw || typeof raw !== 'object') return store;
  const parsedVersion = typeof raw.version === 'number' && Number.isInteger(raw.version) ? raw.version : null;
  const isV1 = parsedVersion === null || parsedVersion < STORE_VERSION;
  store.version = parsedVersion ?? 1;
  store.default = blankToNull(raw.default);
  store.serverModel = blankToNull(raw.serverModel);
  store.thinkingLevels = normalizeThinkingLevels(raw.thinkingLevels);
  const profiles = Array.isArray(raw.profiles) ? raw.profiles : [];
  const seen = new Set<string>();
  for (const entry of profiles as Array<Partial<LlmProviderProfile>>) {
    if (!entry || typeof entry !== 'object') continue;
    const rawId = blankToNull(entry.id) ?? blankToNull(entry.type);
    if (!rawId) continue;
    const id = rawId.toLowerCase();
    if (seen.has(id)) continue;
    const baseUrl = typeof entry.baseUrl === 'string' ? entry.baseUrl.trim() : '';
    if (!baseUrl) continue;
    seen.add(id);
    const type = blankToNull(entry.type);
    const profile: LlmProviderProfile = {
      id,
      protocol: blankToNull(entry.protocol) ?? PROTOCOL_OPENAI_COMPATIBLE,
      preset: isV1 ? null : blankToNull(entry.preset),
      ...(type ? { type } : {}),
      label: blankToNull(entry.label) ?? id,
      baseUrl,
      apiKey: typeof entry.apiKey === 'string' && entry.apiKey.length > 0 ? entry.apiKey : undefined,
      models: deduplicateStrings(entry.models, false),
      defaultModel: blankToNull(entry.defaultModel),
      reasoningLevels: deduplicateStrings(entry.reasoningLevels, true),
      modelReasoningLevels: normalizeModelLevels(entry.modelReasoningLevels),
      reasoningEffortMap: normalizeEffortMap(entry.reasoningEffortMap),
      reasoningEffort: normalizeEffortValue(entry.reasoningEffort),
      legacyAliases: deduplicateStrings(entry.legacyAliases, false),
    };
    // The migration is gated by the file version, never by a missing value: once the file is v2 an
    // absent reasoningEffort means "off", so a stale agent.properties entry cannot resurrect it.
    if (isV1 && profile.reasoningEffort === null) {
      profile.reasoningEffort = migrateLegacyReasoningEffort(profile, agentPropertiesText);
    }
    store.profiles.push(profile);
  }
  return store;
}

function writeAtomic(target: string, content: Buffer | string): void {
  mkdirSync(path.dirname(target), { recursive: true });
  const tmp = `${target}.${process.pid}.${Date.now()}.tmp`;
  const handle = openSync(tmp, 'w');
  try {
    writeFileSync(handle, content);
    fsyncSync(handle);
  } finally {
    closeSync(handle);
  }
  renameSync(tmp, target);
  try {
    chmodSync(target, 0o600);
  } catch {
    // Windows / non-POSIX file systems: the user profile ACL applies.
  }
}

function backupV1IfNeeded(target: string): void {
  if (!existsSync(target)) return;
  const backup = path.join(path.dirname(target), V1_BACKUP_NAME);
  if (existsSync(backup)) return;
  try {
    const rawBytes = readFileSync(target);
    let existingVersion: number | null = null;
    try {
      const parsed = JSON.parse(rawBytes.toString('utf8')) as { version?: unknown };
      if (typeof parsed?.version === 'number' && Number.isInteger(parsed.version)) {
        existingVersion = parsed.version;
      }
    } catch {
      existingVersion = null;
    }
    if (existingVersion !== null && existingVersion >= STORE_VERSION) return;
    writeAtomic(backup, rawBytes);
  } catch {
    // Best-effort backup; let the main save still surface any real write error.
  }
}

export function saveProviderStore(store: ProviderStoreFile, file: string = providersFile()): void {
  const target = path.resolve(file);
  backupV1IfNeeded(target);
  const next: ProviderStoreFile = {
    version: Math.max(STORE_VERSION, Number.isInteger(store.version) ? store.version : STORE_VERSION),
    default: store.default ?? null,
    serverModel: store.serverModel ?? null,
    thinkingLevels: store.thinkingLevels ?? {},
    profiles: store.profiles,
  };
  writeAtomic(target, `${JSON.stringify(next, null, 2)}\n`);
}

function cloneProfile(profile: LlmProviderProfile): LlmProviderProfile {
  return {
    ...profile,
    models: [...profile.models],
    reasoningLevels: [...profile.reasoningLevels],
    reasoningEffortMap: { ...profile.reasoningEffortMap },
    legacyAliases: [...profile.legacyAliases],
  };
}

export function presets(): Record<PresetKey, LlmProviderProfile> {
  return {
    deepseek: {
      id: 'deepseek',
      protocol: PROTOCOL_OPENAI_COMPATIBLE,
      preset: 'deepseek',
      type: 'deepseek',
      label: 'DeepSeek',
      baseUrl: 'https://api.deepseek.com/v1',
      models: ['deepseek-chat', 'deepseek-reasoner'],
      defaultModel: 'deepseek-chat',
      reasoningLevels: ['low', 'high', 'max'],
      reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
      reasoningEffort: null,
      legacyAliases: [],
    },
    minimax: {
      id: 'minimax',
      protocol: PROTOCOL_OPENAI_COMPATIBLE,
      preset: 'minimax',
      type: null,
      label: 'MiniMax',
      baseUrl: 'https://api.minimax.cn/v1',
      models: [],
      defaultModel: null,
      reasoningLevels: [],
      reasoningEffortMap: {},
      reasoningEffort: null,
      legacyAliases: [],
    },
    openrouter: {
      id: 'openrouter',
      protocol: PROTOCOL_OPENAI_COMPATIBLE,
      preset: 'openrouter',
      type: 'openrouter',
      label: 'OpenRouter',
      baseUrl: 'https://openrouter.ai/api/v1',
      models: [],
      defaultModel: 'minimax/minimax-m2.7',
      reasoningLevels: [],
      reasoningEffortMap: {},
      reasoningEffort: null,
      legacyAliases: [],
    },
    openai: {
      id: 'openai',
      protocol: PROTOCOL_OPENAI_COMPATIBLE,
      preset: 'openai',
      type: 'openai',
      label: 'OpenAI-compatible',
      baseUrl: 'https://api.openai.com/v1',
      models: [],
      defaultModel: 'gpt-4o',
      reasoningLevels: [],
      reasoningEffortMap: {},
      reasoningEffort: null,
      legacyAliases: [],
    },
    custom: {
      id: 'custom',
      protocol: PROTOCOL_OPENAI_COMPATIBLE,
      preset: 'custom',
      type: null,
      label: 'Custom OpenAI-compatible',
      baseUrl: '',
      models: [],
      defaultModel: null,
      reasoningLevels: [],
      reasoningEffortMap: {},
      reasoningEffort: null,
      legacyAliases: [],
    },
  };
}

export function preset(key: PresetKey): LlmProviderProfile {
  return cloneProfile(presets()[key]);
}

function hostMatchesDomains(hostname: string, domains: string[]): boolean {
  const lower = hostname.toLowerCase();
  return domains.some((domain) => lower === domain || lower.endsWith(`.${domain}`));
}

export function suggestedPresetForHost(baseUrl: string | null | undefined): PresetKey | null {
  if (typeof baseUrl !== 'string' || !baseUrl.trim()) return null;
  let hostname: string;
  try {
    hostname = new URL(baseUrl.trim()).hostname.toLowerCase();
  } catch {
    return null;
  }
  for (const [key, domains] of Object.entries(PRESET_DOMAINS)) {
    if (hostMatchesDomains(hostname, domains)) return key as PresetKey;
  }
  return null;
}

export function presetMismatch(profile: Pick<LlmProviderProfile, 'id' | 'preset' | 'type' | 'baseUrl'>): boolean {
  if (!profile?.baseUrl?.trim()) return false;
  let hostname: string;
  try {
    hostname = new URL(profile.baseUrl.trim()).hostname.toLowerCase();
  } catch {
    return false;
  }
  if (!hostname) return false;
  const candidate = (profile.preset ?? profile.type ?? profile.id ?? '').trim().toLowerCase();
  const expected = PRESET_DOMAINS[candidate];
  if (!expected) return false;
  return !hostMatchesDomains(hostname, expected);
}

export function maskKey(apiKey: string | null | undefined): string | null {
  if (!apiKey) return null;
  return apiKey.length >= 8 ? `••••${apiKey.slice(-4)}` : '••••';
}

export function toProfileView(profile: LlmProviderProfile): ProviderProfileView {
  const { apiKey, ...rest } = profile;
  return {
    ...rest,
    hasApiKey: Boolean(apiKey),
    apiKeyHint: maskKey(apiKey),
    endpointHost: extractHost(profile.baseUrl),
    presetMismatch: presetMismatch(profile),
  };
}

export function resolveProfile(store: ProviderStoreFile, idOrAlias: string | null | undefined): LlmProviderProfile | null {
  if (!idOrAlias || !idOrAlias.trim()) return null;
  const target = idOrAlias.trim().toLowerCase();
  const exact = store.profiles.find((profile) => profile.id.toLowerCase() === target);
  if (exact) return exact;
  return store.profiles.find((profile) =>
    (profile.legacyAliases ?? []).some((alias) => alias.toLowerCase() === target)) ?? null;
}

export function effectiveDefaultModel(profile: Pick<LlmProviderProfile, 'defaultModel' | 'models' | 'type'>): string {
  if (profile.defaultModel && profile.defaultModel.trim()) return profile.defaultModel.trim();
  const firstModel = (profile.models ?? []).find((model) => typeof model === 'string' && model.trim().length > 0);
  if (firstModel) return firstModel.trim();
  const fallback: Record<string, string> = { deepseek: 'deepseek-chat', openai: 'gpt-4o', openrouter: 'minimax/minimax-m2.7' };
  const typeKey = (profile.type ?? '').toLowerCase();
  return fallback[typeKey] ?? DEFAULT_CHAT_MODEL;
}

function directDefaultResult(profile: LlmProviderProfile, reason: EffectiveDefaultReason): EffectiveDefaultConnection {
  return {
    connectionId: profile.id,
    kind: 'direct',
    label: profile.label || profile.id,
    endpointHost: extractHost(profile.baseUrl),
    defaultModel: effectiveDefaultModel(profile),
    reason,
  };
}

function serverDefaultResult(
  store: ProviderStoreFile,
  serverHost: string | null,
  reason: EffectiveDefaultReason,
): EffectiveDefaultConnection {
  return {
    connectionId: 'server',
    kind: 'server',
    label: 'core-ai server',
    endpointHost: serverHost,
    defaultModel: store.serverModel ?? null,
    reason,
  };
}

/**
 * Authoritative default connection resolution matching Java ProviderWiring.resolveDefaultConnection:
 * store.default -> legacy active.provider -> first direct profile -> signed-in server -> none.
 */
export function effectiveDefaultConnection(
  store: ProviderStoreFile,
  signedIn: boolean,
  options: { serverHost?: string | null; legacyActiveProvider?: string | null } = {},
): EffectiveDefaultConnection {
  const serverHost = options.serverHost ?? null;
  const configured = blankToNull(store.default);
  if (configured) {
    if (configured.toLowerCase() === 'server') {
      if (signedIn) return serverDefaultResult(store, serverHost, 'explicit');
    } else {
      const matched = resolveProfile(store, configured);
      if (matched && matched.baseUrl.trim() && !runsOwnAgent(matched)) return directDefaultResult(matched, 'explicit');
    }
  }

  const legacy = blankToNull(options.legacyActiveProvider);
  if (legacy) {
    const lower = legacy.toLowerCase();
    if (lower === 'server' || lower === 'litellm') {
      if (signedIn) return serverDefaultResult(store, serverHost, 'legacy');
    } else {
      const matched = resolveProfile(store, legacy)
        ?? store.profiles.find((profile) => (profile.type ?? '').toLowerCase() === lower);
      if (matched && matched.baseUrl.trim()) return directDefaultResult(matched, 'legacy');
    }
  }

  const direct = store.profiles.filter((profile) => Boolean(profile.id?.trim() && profile.baseUrl?.trim()));
  // Memory, subagents and the like need a model, so an agent of its own is the default only without one.
  const firstModel = direct.find((profile) => !runsOwnAgent(profile));
  if (firstModel) return directDefaultResult(firstModel, 'first_direct');

  if (signedIn) return serverDefaultResult(store, serverHost, 'signed_in_server');
  if (direct.length > 0) return directDefaultResult(direct[0], 'first_direct');

  return {
    connectionId: null,
    kind: null,
    label: null,
    endpointHost: null,
    defaultModel: null,
    reason: 'none',
  };
}

/**
 * Antigravity can run a chat but answer nothing else, so it cannot be the default everything uses. A
 * window that starts its chats with it says so beside the store (`newChatAgent`), which the CLI shares.
 */
export function newChatConnection(store: ProviderStoreFile, effective: EffectiveDefaultConnection, agentId: string | null | undefined): EffectiveDefaultConnection {
  const agent = agentId ? store.profiles.find((profile) => profile.id === agentId && runsOwnAgent(profile)) : undefined;
  return agent ? directDefaultResult(agent, 'explicit') : effective;
}

/**
 * The agent new chats in this window start with. One that was the only connection stays so when a model
 * joins it: connecting something must not move new chats. Undefined once the agent is gone.
 */
export function newChatAgentAfter(store: ProviderStoreFile, signedIn: boolean, current: string | undefined): string | undefined {
  const agents = store.profiles.filter(runsOwnAgent);
  const effective = effectiveDefaultConnection(store, signedIn).connectionId;
  return (agents.find((profile) => profile.id === current) ?? agents.find((profile) => profile.id === effective))?.id;
}

/** Writes down the default that has only been the first in line, before another connection joins. */
export function settleDefault(store: ProviderStoreFile, signedIn: boolean): void {
  if (store.default) return;
  const id = effectiveDefaultConnection(store, signedIn).connectionId;
  if (!store.profiles.some((profile) => profile.id === id && runsOwnAgent(profile))) store.default = id;
}

export function runsOwnAgent(profile: Pick<LlmProviderProfile, 'protocol'>): boolean {
  return profile.protocol === ANTIGRAVITY_PROTOCOL;
}

/** Remembers the model a connection starts with. */
export function setConnectionModel(store: ProviderStoreFile, connection: string, model: string): void {
  if (connection.toLowerCase() === 'server') {
    store.serverModel = model;
    return;
  }
  const profile = store.profiles.find((item) => item.id.toLowerCase() === connection.toLowerCase());
  if (!profile) throw new Error(`provider is not configured: ${connection}`);
  if (profile.models.length > 0 && !profile.models.includes(model)) throw new Error(`${profile.label} has no model ${model}`);
  profile.defaultModel = model;
}

export function storeView(
  store: ProviderStoreFile,
  file: string = providersFile(),
  error?: string,
  options: { signedIn?: boolean; activeServerHost?: string | null; pendingReloadWorkspaces?: string[]; newChatAgent?: string | null } = {},
): ProviderStoreView {
  const signedIn = options.signedIn === true;
  const activeServerHost = options.activeServerHost ?? null;
  const effective = effectiveDefaultConnection(store, signedIn, { serverHost: activeServerHost });
  return {
    storePath: file,
    signedIn,
    defaultConnection: store.default ?? null,
    effectiveDefaultConnection: effective,
    newChat: newChatConnection(store, effective, options.newChatAgent),
    thinkingLevels: store.thinkingLevels ?? {},
    defaultReason: effective.reason,
    activeServerHost,
    pendingReloadWorkspaces: [...(options.pendingReloadWorkspaces ?? [])],
    serverModel: store.serverModel ?? null,
    profiles: store.profiles.map(toProfileView),
    error,
  };
}

function validateId(raw: string | null | undefined, existingProfiles: LlmProviderProfile[], rejectDuplicate: boolean): string {
  if (typeof raw !== 'string' || !raw.trim()) throw new Error('profile id is required');
  const id = raw.trim();
  if (isReservedId(id)) throw new Error(`profile id is reserved: ${id}`);
  if (!isValidSlug(id)) throw new Error(`invalid profile id slug: ${id}`);
  if (rejectDuplicate && existingProfiles.some((item) => item.id.toLowerCase() === id.toLowerCase())) {
    throw new Error(`duplicate profile id: ${id}`);
  }
  return id;
}

function validateProtocol(raw: string | null | undefined): string {
  const protocol = blankToNull(raw);
  if (!protocol) return PROTOCOL_OPENAI_COMPATIBLE;
  if (![PROTOCOL_OPENAI_COMPATIBLE, CHATGPT_PLAN_PROTOCOL, ANTIGRAVITY_PROTOCOL].includes(protocol)) throw new Error(`unsupported protocol: ${protocol}`);
  return protocol;
}

function validateBaseUrl(raw: string | null | undefined): string {
  const trimmed = String(raw ?? '').trim().replace(/\/+$/, '');
  if (!trimmed) throw new Error('baseUrl is required');
  if (!/^https?:\/\//i.test(trimmed)) throw new Error('base URL must start with http:// or https://');
  if (trimmed.toLowerCase().includes('/chat/completions')) {
    throw new Error('base URL must be the API root, not the completions path');
  }
  return trimmed;
}

function validateLegacyAliases(
  aliases: string[] | null | undefined,
  profileId: string,
  existingProfiles: LlmProviderProfile[],
): string[] {
  const result: string[] = [];
  const seen = new Set<string>();
  for (const entry of aliases ?? []) {
    if (typeof entry !== 'string' || !entry.trim()) continue;
    const alias = entry.trim();
    if (isReservedId(alias)) throw new Error(`legacyAlias is reserved: ${alias}`);
    if (!isValidSlug(alias)) throw new Error(`invalid legacyAlias slug: ${alias}`);
    if (alias.toLowerCase() === profileId.toLowerCase()) {
      throw new Error(`legacyAlias cannot match profile id: ${alias}`);
    }
    const conflicts = existingProfiles.some((existing) =>
      existing.id.toLowerCase() !== profileId.toLowerCase() && existing.id.toLowerCase() === alias.toLowerCase());
    if (conflicts) throw new Error(`legacyAlias conflicts with existing profile id: ${alias}`);
    if (!seen.has(alias.toLowerCase())) {
      seen.add(alias.toLowerCase());
      result.push(alias);
    }
  }
  return result;
}

export function validateProfile(
  profile: LlmProviderProfile,
  existingProfiles: LlmProviderProfile[],
  rejectDuplicate: boolean,
): LlmProviderProfile {
  const id = validateId(profile.id, existingProfiles, rejectDuplicate);
  const protocol = validateProtocol(profile.protocol);
  const baseUrl = validateBaseUrl(profile.baseUrl);
  const reasoningLevels = deduplicateStrings(profile.reasoningLevels, true);
  const modelReasoningLevels = normalizeModelLevels(profile.modelReasoningLevels);
  const reasoningEffortMap = normalizeEffortMap(profile.reasoningEffortMap);
  const reasoningEffort = validateEffortValue({ reasoningLevels }, profile.reasoningEffort);
  const legacyAliases = validateLegacyAliases(profile.legacyAliases, id, existingProfiles);
  return {
    ...profile,
    id,
    protocol,
    preset: blankToNull(profile.preset),
    ...(blankToNull(profile.type) ? { type: blankToNull(profile.type) } : {}),
    label: blankToNull(profile.label) ?? id,
    baseUrl,
    models: deduplicateStrings(profile.models, false),
    defaultModel: blankToNull(profile.defaultModel),
    reasoningLevels,
    modelReasoningLevels,
    reasoningEffortMap,
    reasoningEffort,
    legacyAliases,
  };
}

function stripConflictingAliasOnOtherProfiles(profiles: LlmProviderProfile[], newId: string): void {
  const target = newId.toLowerCase();
  for (const other of profiles) {
    if (other.id.toLowerCase() === target || !Array.isArray(other.legacyAliases)) continue;
    other.legacyAliases = other.legacyAliases.filter((alias) => alias.toLowerCase() !== target);
  }
}

export function upsertProfile(
  store: ProviderStoreFile,
  draft: ProviderDraft,
  apiKey?: string | null,
  clearApiKey = false,
): LlmProviderProfile {
  if (!draft || typeof draft !== 'object') throw new Error('provider profile is required');
  const rawType = blankToNull(draft.type);
  const hasExplicitId = Boolean(blankToNull(draft.id));
  if (!hasExplicitId && rawType && !PROVIDER_TYPES.includes(rawType.toLowerCase() as ProviderType)) {
    throw new Error(`unsupported provider type: ${draft.type}`);
  }

  const presetKeyCandidate = (blankToNull(draft.preset) ?? (rawType ? rawType.toLowerCase() : null)) as PresetKey | null;
  const knownPreset = presetKeyCandidate && PRESET_KEYS.includes(presetKeyCandidate)
    ? preset(presetKeyCandidate)
    : null;

  const existingLookupId = blankToNull(draft.originalId) ?? blankToNull(draft.id) ?? (rawType ? rawType.toLowerCase() : null);
  const existingIndex = existingLookupId
    ? store.profiles.findIndex((item) => item.id.toLowerCase() === existingLookupId.toLowerCase())
    : -1;
  const existing = existingIndex >= 0 ? store.profiles[existingIndex] : undefined;

  const id = hasExplicitId
    ? String(draft.id).trim()
    : existing?.id ?? (rawType ? rawType.toLowerCase() : slugifyLabel(draft.label ?? draft.preset ?? 'provider', store.profiles.map((p) => p.id)));

  const otherProfiles = existingIndex >= 0
    ? store.profiles.filter((_, idx) => idx !== existingIndex)
    : store.profiles;
  const isRenameViaUpsert = Boolean(existing && existing.id.toLowerCase() !== id.toLowerCase());

  const models = Array.isArray(draft.models)
    ? deduplicateStrings(draft.models, false)
    : existing?.models ?? knownPreset?.models ?? [];
  const defaultModel = draft.defaultModel !== undefined
    ? blankToNull(draft.defaultModel)
    : existing?.defaultModel ?? knownPreset?.defaultModel ?? null;
  const reasoningLevels = draft.reasoningLevels !== undefined
    ? deduplicateStrings(draft.reasoningLevels, true)
    : existing?.reasoningLevels ?? knownPreset?.reasoningLevels ?? [];
  const modelReasoningLevels = draft.modelReasoningLevels ?? existing?.modelReasoningLevels ?? {};
  const reasoningEffortMap = draft.reasoningEffortMap !== undefined
    ? normalizeEffortMap(draft.reasoningEffortMap)
    : existing?.reasoningEffortMap ?? knownPreset?.reasoningEffortMap ?? {};
  const reasoningEffort = draft.reasoningEffort !== undefined
    ? draft.reasoningEffort
    : existing?.reasoningEffort ?? null;
  const legacyAliases = draft.legacyAliases !== undefined
    ? draft.legacyAliases
    : existing?.legacyAliases ?? [];

  const nextPreset = draft.preset !== undefined
    ? blankToNull(draft.preset)
    : existing?.preset ?? knownPreset?.preset ?? null;
  const nextType = draft.type !== undefined
    ? blankToNull(draft.type)?.toLowerCase() ?? null
    : existing?.type ?? knownPreset?.type ?? null;

  const candidate: LlmProviderProfile = {
    id,
    protocol: draft.protocol ?? existing?.protocol ?? PROTOCOL_OPENAI_COMPATIBLE,
    preset: nextPreset,
    ...(nextType ? { type: nextType } : {}),
    label: blankToNull(draft.label) ?? existing?.label ?? knownPreset?.label ?? id,
    baseUrl: draft.baseUrl,
    apiKey: existing?.apiKey,
    models,
    defaultModel,
    reasoningLevels,
    modelReasoningLevels,
    reasoningEffortMap,
    reasoningEffort,
    legacyAliases,
  };
  if (clearApiKey) candidate.apiKey = undefined;
  else if (typeof apiKey === 'string' && apiKey.trim()) candidate.apiKey = apiKey.trim();

  const validated = validateProfile(candidate, otherProfiles, !existing || isRenameViaUpsert);
  stripConflictingAliasOnOtherProfiles(store.profiles, validated.id);
  if (existingIndex >= 0) {
    const oldId = store.profiles[existingIndex].id;
    store.profiles[existingIndex] = validated;
    followRename(store, oldId, validated.id);
  } else {
    store.profiles.push(validated);
  }
  return validated;
}

export function renameProfile(
  store: ProviderStoreFile,
  id: string,
  newId: string,
  options: RenameProfileOptions = {},
): LlmProviderProfile {
  const index = store.profiles.findIndex((item) => item.id.toLowerCase() === String(id ?? '').trim().toLowerCase());
  if (index < 0) throw new Error(`provider is not configured: ${id}`);
  const current = store.profiles[index];
  const oldId = current.id;
  const otherProfiles = store.profiles.filter((_, idx) => idx !== index);
  const targetId = validateId(newId, otherProfiles, true);

  const aliases = [...(current.legacyAliases ?? [])].filter((alias) => alias.toLowerCase() !== targetId.toLowerCase());
  const shouldAddAlias = options.addLegacyAlias !== false && oldId.toLowerCase() !== targetId.toLowerCase();
  if (shouldAddAlias
    && isValidSlug(oldId)
    && !isReservedId(oldId)
    && !otherProfiles.some((other) => other.id.toLowerCase() === oldId.toLowerCase())
    && !aliases.some((alias) => alias.toLowerCase() === oldId.toLowerCase())) {
    aliases.push(oldId);
  }

  const nextPreset = options.newPreset !== undefined
    ? blankToNull(options.newPreset)
    : suggestedPresetForHost(current.baseUrl) ?? (presetMismatch(current) ? 'custom' : current.preset ?? null);
  const nextType = nextPreset && PROVIDER_TYPES.includes(nextPreset as ProviderType) ? nextPreset : null;

  const candidate: LlmProviderProfile = {
    ...cloneProfile(current),
    id: targetId,
    preset: nextPreset,
    label: blankToNull(options.newLabel) ?? current.label,
    reasoningEffortMap: options.clearReasoningEffortMap ? {} : { ...current.reasoningEffortMap },
    legacyAliases: aliases,
  };
  if (nextType) candidate.type = nextType;
  else delete candidate.type;

  const validated = validateProfile(candidate, otherProfiles, true);
  stripConflictingAliasOnOtherProfiles(store.profiles, validated.id);
  store.profiles[index] = validated;
  followRename(store, oldId, validated.id);
  return validated;
}

function followRename(store: ProviderStoreFile, oldId: string, newId: string): void {
  if (store.default && store.default.toLowerCase() === oldId.toLowerCase()) store.default = newId;
  const levels = store.thinkingLevels?.[oldId.toLowerCase()];
  if (!store.thinkingLevels || !levels || oldId.toLowerCase() === newId.toLowerCase()) return;
  delete store.thinkingLevels[oldId.toLowerCase()];
  store.thinkingLevels[newId.toLowerCase()] = levels;
}

export function deleteProfile(store: ProviderStoreFile, id: string): boolean {
  const target = String(id ?? '').trim().toLowerCase();
  const removed = store.profiles.some((profile) => profile.id.toLowerCase() === target);
  store.profiles = store.profiles.filter((profile) => profile.id.toLowerCase() !== target);
  if (store.default && store.default.toLowerCase() === target) store.default = null;
  return removed;
}

export function setDefaultConnection(store: ProviderStoreFile, connection: string): void {
  const target = String(connection ?? '').trim();
  if (target.toLowerCase() === 'server') {
    store.default = 'server';
    return;
  }
  const matched = store.profiles.find((profile) => profile.id.toLowerCase() === target.toLowerCase());
  if (!matched) {
    throw new Error(`provider is not configured: ${connection}`);
  }
  if (runsOwnAgent(matched)) throw new Error('Antigravity can only be picked for a chat');
  store.default = matched.id;
}

/** Fallback used when the selected default profile disappears. */
export function fallbackConnection(store: ProviderStoreFile, signedIn: boolean): string | null {
  const model = store.profiles.find((profile) => !runsOwnAgent(profile));
  if (model) return model.id;
  return signedIn ? 'server' : null;
}
