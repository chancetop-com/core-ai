import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthContext, type AuthUser } from '../../api/auth';
import { api, type AgentDefinition, type SkillDefinition, type ToolRegistryView } from '../../api/client';
import AgentEditor from './AgentEditor';

const USER: AuthUser = { apiKey: 'k', userId: 'u1', name: 'User', role: 'user', permissions: [] };

const BUILTIN_TOOLS: ToolRegistryView[] = [
  {
    id: 'builtin:builtin-bash',
    name: 'builtin-bash',
    description: 'Built-in tool set: builtin-bash',
    type: 'BUILTIN',
    category: 'builtin',
    config: {},
    enabled: true,
  },
  {
    id: 'builtin:builtin-code-execution',
    name: 'builtin-code-execution',
    description: 'Built-in tool set: builtin-code-execution',
    type: 'BUILTIN',
    category: 'builtin',
    config: {},
    enabled: true,
  },
];

const SKILL = {
  id: 'skill-1',
  namespace: 'Admin',
  name: 'bash-probe',
  qualified_name: 'Admin/bash-probe',
  description: '',
  source_type: 'UPLOAD',
  allowed_tools: ['bash'],
  metadata: {},
  version: '1.0.0',
  user_id: 'u1',
  created_at: '',
  updated_at: '',
  runtime_requirements: [
    {
      tool: 'run_bash_command',
      satisfied_by: ['builtin:builtin-bash', 'builtin:builtin-code-execution', 'builtin:builtin-all'],
    },
  ],
  runtime_suggested_refs: ['builtin:builtin-code-execution'],
} as SkillDefinition;

function sampleAgent(overrides: Partial<AgentDefinition> = {}): AgentDefinition {
  return {
    id: 'agent-1',
    name: 'probe-agent',
    description: '',
    display_name: '',
    system_prompt: '',
    system_prompt_id: '',
    model: 'deepseek-flash',
    multi_modal_model: '',
    prefer_caption_path: false,
    temperature: 0.7,
    thinking_effort: null,
    max_turns: 10,
    timeout_seconds: 600,
    tools: [],
    input_template: '',
    variables: {},
    system_default: false,
    type: 'AGENT',
    response_schema: null,
    created_by: 'u1',
    status: 'DRAFT',
    published_at: '',
    created_at: '',
    updated_at: '',
    updated_by: '',
    subagent_ids: [],
    skill_ids: ['skill-1'],
    dataset_config: [],
    knowledge_config: [],
    enable_memory: false,
    ...overrides,
  } as unknown as AgentDefinition;
}

function mockMount(skills: SkillDefinition[], currentAgent: AgentDefinition) {
  vi.spyOn(api.systemPrompts, 'list').mockResolvedValue([]);
  vi.spyOn(api.tools, 'list').mockResolvedValue({ tools: BUILTIN_TOOLS, total: BUILTIN_TOOLS.length });
  vi.spyOn(api.tools, 'listBuiltinGroupTools').mockResolvedValue({
    group_id: 'builtin:self-harness',
    group_name: 'self-harness',
    tools: [],
  });
  vi.spyOn(api.agents, 'listPickers').mockResolvedValue({ agents: [], total: 0 });
  vi.spyOn(api.skills, 'list').mockResolvedValue({ skills, total: skills.length });
  vi.spyOn(api.gateway, 'listAvailableModels').mockResolvedValue({ models: [] });
  vi.spyOn(api.agents, 'get').mockResolvedValue(currentAgent);
  vi.spyOn(api.agents, 'runs').mockResolvedValue({ runs: [], total: 0 });
}

function renderEditor() {
  render(
    <AuthContext.Provider value={{ user: USER, login: vi.fn(), logout: vi.fn() }}>
      <MemoryRouter initialEntries={['/agents/agent-1']}>
        <Routes>
          <Route path="/agents/:id" element={<AgentEditor />} />
        </Routes>
      </MemoryRouter>
    </AuthContext.Provider>,
  );
}

describe('AgentEditor skill runtime requirements', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('shows missing runtime tools for a selected skill and binds the suggested builtin in one click', async () => {
    mockMount([SKILL], sampleAgent());
    renderEditor();

    expect(await screen.findByText('Skill scripts need model tools that are not bound on this agent.')).toBeTruthy();
    expect(screen.getByText('bash-probe: run_bash_command')).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: /add missing builtin tools/i }));

    await waitFor(() => {
      expect(screen.queryByText('Skill scripts need model tools that are not bound on this agent.')).toBeNull();
    });
    expect(screen.getByText('1 selected')).toBeTruthy();
    expect(screen.getAllByText('builtin-code-execution').length).toBeGreaterThan(0);
  });

  it('does not show the hint when the agent already binds a covering builtin group', async () => {
    mockMount([SKILL], sampleAgent({ tools: [{ id: 'builtin:builtin-bash', type: 'BUILTIN' }] }));
    renderEditor();

    expect(await screen.findByText('Builtin')).toBeTruthy();
    await waitFor(() => {
      expect(api.skills.list).toHaveBeenCalled();
      expect(api.agents.get).toHaveBeenCalled();
    });
    expect(screen.queryByText('Skill scripts need model tools that are not bound on this agent.')).toBeNull();
  });
});
