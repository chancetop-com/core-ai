// Simple OpenClaw-style bindings for IM conversations: match channel/account/peer
// and choose the desktop workspace. The most specific binding wins; ties keep
// config order. Workspace existence is checked by the caller.
import type { OcgInboundMessage } from './OcgCli';

export interface ChannelBinding {
  match: {
    channel?: string;
    accountId?: string;
    peer?: { kind?: string; id?: string };
  };
  workspace: string;
  /** Session role for new sessions of this binding; omitted/blank means the channel default. */
  agent?: string;
}

export interface ResolvedBinding {
  workspace: string;
  agent: string | null;
}

export function resolveBinding(
  bindings: ChannelBinding[] | undefined,
  message: Pick<OcgInboundMessage, 'channel' | 'accountId' | 'chatType' | 'target'>,
): ResolvedBinding | null {
  if (!bindings?.length) return null;
  let bestScore = -1;
  let best: ResolvedBinding | null = null;

  for (const binding of bindings) {
    const match = binding?.match;
    if (!match?.channel || match.channel !== message.channel) continue;
    if (!binding.workspace?.trim()) continue;

    let score = 10;
    if (match.accountId === '*') {
      score += 5;
    } else if (match.accountId && match.accountId !== message.accountId) {
      continue;
    } else if (match.accountId) {
      score += 20;
    }

    if (match.peer) {
      if (match.peer.kind && match.peer.kind !== '*' && match.peer.kind !== message.chatType) continue;
      const peerId = message.target ?? "";
      if (match.peer.id && match.peer.id !== "*") {
        if (match.peer.id !== peerId) continue;
        score += 40;
      } else {
        score += 30;
      }
    }

    if (score > bestScore) {
      bestScore = score;
      const agent = typeof binding.agent === 'string' && binding.agent.trim() ? binding.agent.trim() : null;
      best = { workspace: binding.workspace, agent };
    }
  }

  return best;
}

export function resolveBindingWorkspace(
  bindings: ChannelBinding[] | undefined,
  message: Pick<OcgInboundMessage, 'channel' | 'accountId' | 'chatType' | 'target'>,
): string | null {
  return resolveBinding(bindings, message)?.workspace ?? null;
}
