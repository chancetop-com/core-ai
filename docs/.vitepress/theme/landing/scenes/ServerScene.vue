<script setup lang="ts">
import type { LandingCopy } from '../copy.zh';

const props = defineProps<{ copy: LandingCopy['stage']['server'] }>();
const nav = ['For You', 'Chat', 'Projects', 'Observation', 'Registry', 'Experiment', 'Gateway'];
const [plan, query, compute, write] = props.copy.steps;
// left and width are percentages of the whole run
const spans = [
  { depth: 0, kind: 'run', name: 'agent.run', note: props.copy.title, left: 0, width: 100, time: '14.2s' },
  { depth: 1, kind: 'llm', name: 'llm.call', note: plan, left: 0, width: 17, time: '2.4s' },
  { depth: 1, kind: 'tool', name: 'query_bills', note: query, left: 17, width: 8, time: '1.1s' },
  { depth: 1, kind: 'llm', name: 'llm.call', note: '', left: 25, width: 15, time: '2.1s' },
  { depth: 1, kind: 'tool', name: 'run_python_script', note: compute, left: 40, width: 22, time: '3.2s' },
  { depth: 1, kind: 'llm', name: 'llm.call', note: write, left: 62, width: 38, time: '5.4s' }
];
</script>

<template>
  <div class="sc-server">
    <aside class="sc-side">
      <template v-for="item in nav" :key="item">
        <span class="sc-side-item">{{ item }}</span>
        <template v-if="item === 'Observation'">
          <span class="sc-side-item is-nested is-active">Traces</span>
          <span class="sc-side-item is-nested">Generations</span>
        </template>
      </template>
    </aside>
    <section class="sc-trace">
      <header><strong>{{ copy.title }}</strong><i class="is-ok">COMPLETED</i></header>
      <dl>
        <div><dt>Duration</dt><dd>14.2s</dd></div>
        <div><dt>Input</dt><dd>38,214</dd></div>
        <div><dt>Cached</dt><dd>35,840</dd></div>
        <div><dt>Output</dt><dd>1,126</dd></div>
      </dl>
      <div class="sc-spans">
        <div v-for="(span, index) in spans" :key="index" class="sc-span" :class="`is-${span.kind}`">
          <span class="sc-span-name" :style="{ paddingLeft: `${span.depth * 18}px` }">{{ span.name }}<i>{{ span.note }}</i></span>
          <span class="sc-span-track"><b :style="{ left: `${span.left}%`, width: `${span.width}%` }"></b></span>
          <span class="sc-span-time">{{ span.time }}</span>
        </div>
      </div>
    </section>
  </div>
</template>
