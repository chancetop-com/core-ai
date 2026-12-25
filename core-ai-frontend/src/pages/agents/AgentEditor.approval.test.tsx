import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthContext, type AuthUser } from '../../api/auth';
import { api, type AgentDefinition, type ToolRef } from '../../api/client';
import AgentEditor from './AgentEditor';

const USER: AuthUser = { apiKey: 'k', userId: 'u1', name: 'User', role: 'user', permissions: ['*'] };

function sampleAgent(tools: ToolRef[]): AgentDefinition {
  return {
    id: 'agent-1',
    name: 'Billing Agent',
    description: '',
    display_name: '',
    system_prompt: 'You handle refunds.',
    system_prompt_id: '',
    model: 'gpt-5',
    multi_modal_model: '',
    prefer_caption_path: false,
    temperature: 0.7,
    thinking_effort: null,
    max_turns: 10,
    timeout_seconds: 600,
    tools,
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
    skill_ids: [],
    dataset_config: [],
    knowledge_config: [],
    enable_memory: false,
  } as unknown as AgentDefinition;
}

function mockMount(currentAgent: AgentDefinition) {
  vi.spyOn(api.systemPrompts, 'list').mockResolvedValue([]);
  vi.spyOn(api.tools, 'list').mockResolvedValue({ tools: [], total: 0 });
  vi.spyOn(api.tools, 'listBuiltinGroupTools').mockResolvedValue({
    group_id: 'builtin:self-harness',
    group_name: 'self-harness',
    tools: [],
  });
  vi.spyOn(api.agents, 'listPickers').mockResolvedValue({ agents: [], total: 0 });
  vi.spyOn(api.skills, 'list').mockResolvedValue({ skills: [], total: 0 });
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

describe('AgentEditor tool approval configuration', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('toggles approval on a group API tool, sets optional fields, and serializes them on save', async () => {
    const initialTool: ToolRef = { id: 'api-service:billing:RefundService', type: 'API', source: 'billing' };
    const agent = sampleAgent([initialTool]);
    mockMount(agent);
    const updateSpy = vi.spyOn(api.agents, 'update').mockImplementation(async (_id, payload) => ({
      ...agent,
      ...(payload as Partial<AgentDefinition>),
    }));

    renderEditor();

    const toggleBtn = await screen.findByRole('button', { name: /Requires approval for api-service:billing:RefundService/i });
    expect(toggleBtn.getAttribute('aria-pressed')).toBe('false');
    fireEvent.click(toggleBtn);
    expect(toggleBtn.getAttribute('aria-pressed')).toBe('true');

    fireEvent.click(screen.getByRole('button', { name: /Configure approval for api-service:billing:RefundService/i }));
    fireEvent.change(screen.getByLabelText('Wait timeout seconds'), { target: { value: '3600' } });
    fireEvent.change(screen.getByLabelText('Capability link TTL seconds'), { target: { value: '7200' } });
    fireEvent.change(screen.getByLabelText('On wait timeout'), { target: { value: 'REJECT_AND_CONTINUE' } });
    fireEvent.change(screen.getByLabelText('Business guide URL'), { target: { value: 'https://docs.example.com/refund-approval' } });
    fireEvent.change(screen.getByLabelText('Require approval tool names'), { target: { value: 'issueRefund, voidInvoice' } });

    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

    await waitFor(() => expect(updateSpy).toHaveBeenCalledTimes(1));
    const savedTools = (updateSpy.mock.calls[0][1] as Partial<AgentDefinition>).tools;
    expect(savedTools).toEqual([
      {
        id: 'api-service:billing:RefundService',
        type: 'API',
        source: 'billing',
        approval_mode: 'REQUIRE_APPROVAL',
        approval_wait_timeout_seconds: 3600,
        approval_token_ttl_seconds: 7200,
        on_wait_timeout: 'REJECT_AND_CONTINUE',
        approval_guide_url: 'https://docs.example.com/refund-approval',
        require_approval_tool_names: ['issueRefund', 'voidInvoice'],
      },
    ]);
  });

  it('preserves existing approval fields when loading and re-saving an agent', async () => {
    const existingTool: ToolRef = {
      id: 'mcp-tool:payments:wire_transfer',
      type: 'MCP',
      source: 'payments',
      approval_mode: 'REQUIRE_APPROVAL',
      approval_wait_timeout_seconds: 1800,
      approval_token_ttl_seconds: 86400,
      on_wait_timeout: 'TERMINATE_TIMEOUT',
      approval_guide_url: 'https://bank.example.com/guide',
    };
    const agent = sampleAgent([existingTool]);
    mockMount(agent);
    const updateSpy = vi.spyOn(api.agents, 'update').mockResolvedValue(agent);

    renderEditor();

    const toggleBtn = await screen.findByRole('button', { name: /Requires approval for mcp-tool:payments:wire_transfer/i });
    expect(toggleBtn.getAttribute('aria-pressed')).toBe('true');

    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
    await waitFor(() => expect(updateSpy).toHaveBeenCalledTimes(1));
    expect((updateSpy.mock.calls[0][1] as Partial<AgentDefinition>).tools).toEqual([existingTool]);
  });

  it('shows approval recommended badge on need_auth API operations without auto-enabling approval', async () => {
    const agent = sampleAgent([]);
    mockMount(agent);
    vi.spyOn(api.tools, 'listApiApps').mockResolvedValue({
      apps: [{ name: 'billing', version: '1.0', service_count: 1, operation_count: 1 } as never],
    });
    vi.spyOn(api.tools, 'listApiAppServices').mockResolvedValue({
      services: [
        {
          name: 'RefundService',
          description: '',
          operation_count: 1,
          operations: [
            {
              name: 'issueRefund',
              method: 'POST',
              path: '/refunds',
              need_auth: true,
              description: '',
            },
          ],
        },
      ],
    });

    renderEditor();
    await screen.findByText('Tools');

    fireEvent.click(screen.getByRole('button', { name: /Service API/i }));
    fireEvent.click(await screen.findByRole('button', { name: /billing/i }));
    fireEvent.click(await screen.findByRole('button', { name: /RefundService/i }));

    expect(await screen.findByText('Approval recommended')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /^Add$/i }));

    const toggleBtn = await screen.findByRole('button', {
      name: /Requires approval for api-operation:billing:RefundService:issueRefund/i,
    });
    expect(toggleBtn.getAttribute('aria-pressed')).toBe('false');
  });
});
