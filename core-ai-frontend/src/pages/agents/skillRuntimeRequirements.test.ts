import { describe, expect, it } from 'vitest';
import { skillRuntimeGaps, skillSuggestedRefs } from './skillRuntimeRequirements';
import type { SkillDefinition, ToolRef } from '../../api/client';

function skill(overrides: Partial<SkillDefinition>): SkillDefinition {
  return {
    id: 's1',
    namespace: 'Admin',
    name: 'probe',
    qualified_name: 'Admin/probe',
    description: '',
    source_type: 'UPLOAD',
    allowed_tools: [],
    metadata: {},
    version: '1.0.0',
    user_id: 'u1',
    created_at: '',
    updated_at: '',
    ...overrides,
  };
}

describe('skillRuntimeRequirements', () => {
  it('reports a missing runtime tool until one of its satisfied_by groups is bound', () => {
    const probe = skill({
      runtime_requirements: [{ tool: 'run_bash_command', satisfied_by: ['builtin:builtin-bash', 'builtin:builtin-code-execution', 'builtin:builtin-all'] }],
      runtime_suggested_refs: ['builtin:builtin-bash'],
    });

    expect(skillRuntimeGaps([probe], [])).toEqual([
      { skillId: 's1', skillName: 'probe', missingTools: ['run_bash_command'] },
    ]);
    expect(skillRuntimeGaps([probe], [{ id: 'builtin:builtin-code-execution', type: 'BUILTIN' }])).toEqual([]);
  });

  it('treats an individual builtin tool ref as satisfying its tool', () => {
    const probe = skill({
      runtime_requirements: [{ tool: 'read_file', satisfied_by: ['builtin:builtin-files', 'builtin:builtin-file-read-only'] }],
    });

    expect(skillRuntimeGaps([probe], [{ id: 'builtin:builtin-bash:run_bash_command', type: 'BUILTIN' }])).toHaveLength(1);
    expect(skillRuntimeGaps([probe], [{ id: 'builtin:builtin-files:read_file', type: 'BUILTIN' }])).toEqual([]);
  });

  it('collects suggested refs only for skills with gaps and skips refs already bound', () => {
    const bash = skill({
      id: 's1',
      name: 'bash-probe',
      runtime_requirements: [{ tool: 'run_python_script', satisfied_by: ['builtin:builtin-code-execution', 'builtin:builtin-all'] }],
      runtime_suggested_refs: ['builtin:builtin-code-execution'],
    });
    const web = skill({ id: 's2', name: 'web-probe', runtime_requirements: [], runtime_suggested_refs: [] });

    expect(skillSuggestedRefs([bash, web], [])).toEqual(['builtin:builtin-code-execution']);
    expect(skillSuggestedRefs([bash, web], [{ id: 'builtin:builtin-bash', type: 'BUILTIN' }])).toEqual(['builtin:builtin-code-execution']);
    expect(skillSuggestedRefs([bash, web], [{ id: 'builtin:builtin-code-execution', type: 'BUILTIN' }])).toEqual([]);
  });

  it('does not suggest anything for skills whose requirements are all satisfied', () => {
    const probe = skill({
      runtime_requirements: [{ tool: 'read_file', satisfied_by: ['builtin:builtin-files'] }],
      runtime_suggested_refs: ['builtin:builtin-files'],
    });

    expect(skillRuntimeGaps([probe], [{ id: 'builtin:builtin-files', type: 'BUILTIN' } as ToolRef])).toEqual([]);
    expect(skillSuggestedRefs([probe], [{ id: 'builtin:builtin-files', type: 'BUILTIN' } as ToolRef])).toEqual([]);
  });
});
