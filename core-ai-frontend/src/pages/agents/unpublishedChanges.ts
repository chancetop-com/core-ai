const FIELD_LABELS: Record<string, string> = {
  name: 'name',
  description: 'description',
  displayName: 'display name',
  systemPrompt: 'system prompt',
  model: 'model',
  multiModalModel: 'multimodal model',
  preferCaptionPath: 'prefer caption path',
  temperature: 'temperature',
  thinkingEffort: 'thinking effort',
  maxTurns: 'max turns',
  timeoutSeconds: 'timeout',
  tools: 'tools',
  skillIds: 'skills',
  subAgentIds: 'sub-agents',
  inputTemplate: 'input template',
  variables: 'variables',
  responseSchema: 'response schema',
  enableMemory: 'memory',
  sandboxConfig: 'sandbox config',
  datasetConfig: 'dataset config',
  knowledgeConfig: 'knowledge spaces',
};

/** Readable names for the draft fields the server reports as different from the published snapshot. */
export function unpublishedFieldLabels(fields?: string[] | null): string[] {
  return (fields ?? []).map(field => FIELD_LABELS[field] ?? field);
}
