<script setup lang="ts">
import { ref } from 'vue';
import type { LandingCopy } from './copy.zh';

defineProps<{ copy: LandingCopy['features']['policy'] }>();

// Mirrors WorkspaceAutoPermissionStore: only file writes inside the workspace skip the prompt
const calls = ['edit_file SUMMARY.md', 'write_file ~/Desktop/report.md', 'run_bash_command git push'];
const policies = [
  { id: 'Ask', auto: [false, false, false] },
  { id: 'Workspace auto', auto: [true, false, false] },
  { id: 'Full access', auto: [true, true, true] }
];
const selected = ref(1);
</script>

<template>
  <div class="lp-policy">
    <fieldset>
      <legend class="lp-sr">{{ copy.label }}</legend>
      <label v-for="(policy, index) in policies" :key="policy.id">
        <input v-model="selected" type="radio" name="lp-policy" :value="index" /><span>{{ policy.id }}</span>
      </label>
    </fieldset>
    <ul aria-live="polite">
      <li v-for="(action, index) in copy.actions" :key="action" :class="{ 'is-auto': policies[selected].auto[index] }">
        <span>{{ action }}<code>{{ calls[index] }}</code></span>
        <b>{{ policies[selected].auto[index] ? copy.auto : copy.ask }}</b>
      </li>
    </ul>
  </div>
</template>
