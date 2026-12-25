<script setup lang="ts">
import type { LandingCopy } from '../copy.zh';

defineProps<{ copy: LandingCopy['stage']['cli'] }>();
const logo = ['⣠⣶⣶⣄ ⣠⣶⣶⣄ ⣶⣶⣶⣄ ⣶⣶⣶⡀  ⣠⣶⣶⣄ ⣶⡆', '⣿⡟⠀⠀ ⣿⡟⢻⣿ ⣿⡟⠻⣷ ⣿⡟⠛⠁  ⣿⣶⣶⣿ ⣿⡇', '⠻⣶⣶⠃ ⠻⣶⣶⠃ ⠿⠃ ⠻⠇⠿⠿⠿⠃  ⠿⠃ ⠿ ⠿⠇'];
</script>

<template>
  <div class="sc-term">
    <p><span class="t-muted">~/core-ai-demo $</span> core-ai-cli --continue</p>
    <pre class="sc-term-logo t-green">{{ logo.join('\n') }}</pre>
    <p class="t-muted">deepseek-v4-flash · ~/core-ai-demo</p>
    <p class="sc-term-gap"><span class="t-green">❯</span> {{ copy.ask }}</p>
    <p class="sc-term-gap"><span class="t-blue">●</span> read_file(data/expenses.csv)</p>
    <p><span class="t-blue">●</span> edit_file(SUMMARY.md)</p>
    <div class="sc-term-diff">
      <p v-for="row in copy.rows" :key="row[0]"><span>+</span> | {{ row[0] }} | {{ row[1] }} | {{ row[2] }} |</p>
    </div>
    <p class="sc-term-gap"><span class="t-blue">●</span> {{ copy.answer }}</p>
    <p class="sc-term-gap"><span class="t-green">❯</span> <i class="sc-caret"></i></p>
  </div>
</template>
