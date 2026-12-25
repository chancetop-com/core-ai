// Per-model token usage of the coding tools installed next to this app, read from their own local
// records. Separate from the app's own ledger: their unit is one model response, not one agent turn.
import type { PlanId } from './planQuota';

export interface ToolModelUsage {
  tool: PlanId;
  model: string;
  /** Model responses. */
  requests: number;
  /** All input, cached input included. */
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
}

export interface ToolUsageReport {
  rows: ToolModelUsage[];
  /** Records are still being read, so the rows are incomplete. */
  scanning: boolean;
  /** Tools whose records exist but are in a format this version does not understand. */
  unreadable: PlanId[];
}
