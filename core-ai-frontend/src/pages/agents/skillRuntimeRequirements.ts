import type { SkillDefinition, SkillRuntimeRequirement, ToolRef } from '../../api/client';

export interface SkillRuntimeGap {
  skillId: string;
  skillName: string;
  missingTools: string[];
}

function toolSatisfiesRequirement(toolId: string, requirement: SkillRuntimeRequirement): boolean {
  return requirement.satisfied_by.includes(toolId)
    || (toolId.startsWith('builtin:') && toolId.endsWith(`:${requirement.tool}`));
}

export function skillRuntimeGaps(skills: SkillDefinition[], tools: ToolRef[] | undefined): SkillRuntimeGap[] {
  const toolIds = (tools || []).map(tool => tool.id);
  const gaps: SkillRuntimeGap[] = [];
  for (const skill of skills) {
    const requirements = skill.runtime_requirements || [];
    const missingTools = requirements
      .filter(requirement => !toolIds.some(id => toolSatisfiesRequirement(id, requirement)))
      .map(requirement => requirement.tool);
    if (missingTools.length > 0) {
      gaps.push({ skillId: skill.id, skillName: skill.name, missingTools });
    }
  }
  return gaps;
}

export function skillSuggestedRefs(skills: SkillDefinition[], tools: ToolRef[] | undefined): string[] {
  const boundIds = new Set((tools || []).map(tool => tool.id));
  const refs: string[] = [];
  for (const skill of skills) {
    if (skillRuntimeGaps([skill], tools).length === 0) continue;
    for (const ref of skill.runtime_suggested_refs || []) {
      if (!boundIds.has(ref) && !refs.includes(ref)) refs.push(ref);
    }
  }
  return refs;
}
