<script setup lang="ts">
import type { LandingCopy } from '../copy.zh';

const props = defineProps<{ copy: LandingCopy['stage']['workflow'] }>();
const n = props.copy.nodes;
const palette = ['Agent', 'LLM', 'Code', 'HTTP', 'MCP Tool', 'API Tool', 'If / Else', 'Aggregator', 'Human Input', 'Workflow'];
// Coordinates share the 960 x 440 viewBox with the edges below
const nodes = [
  { id: 'start', type: 'Start', name: n.start, x: 12, y: 192, state: 'done' },
  { id: 'fetch', type: 'HTTP', name: n.fetch, x: 148, y: 192, state: 'done' },
  { id: 'classify', type: 'Agent', name: n.classify, x: 284, y: 192, state: 'done' },
  { id: 'check', type: 'If / Else', name: n.check, x: 420, y: 192, state: 'done' },
  { id: 'approve', type: 'Human Input', name: n.approve, x: 556, y: 84, state: 'wait' },
  { id: 'merge', type: 'Aggregator', name: n.merge, x: 692, y: 192, state: '' },
  { id: 'report', type: 'Agent', name: n.report, x: 828, y: 192, state: '' }
];
</script>

<template>
  <div class="sc-flow">
    <aside class="sc-flow-palette"><span>Nodes</span><i v-for="item in palette" :key="item">{{ item }}</i></aside>
    <div class="sc-flow-main">
      <header><strong>{{ copy.title }}</strong><i>Draft</i><span class="sc-flow-actions"><i>Publish</i><b>Test</b></span></header>
      <div class="sc-flow-canvas">
        <svg viewBox="0 0 960 440" preserveAspectRatio="xMidYMid meet">
          <g class="sc-flow-edges">
            <path class="is-done" d="M132 220H148M268 220H284M404 220H420" />
            <path class="is-done" d="M480 192V130Q480 112 498 112H556" />
            <path d="M540 220H692M676 112H734Q752 112 752 130V192M812 220H828" />
          </g>
          <g v-for="node in nodes" :key="node.id" :transform="`translate(${node.x} ${node.y})`" class="sc-node" :class="node.state && `is-${node.state}`">
            <rect width="120" height="56" rx="8" />
            <text x="14" y="23" class="sc-node-type">{{ node.type }}</text>
            <text x="14" y="42" class="sc-node-name">{{ node.name }}</text>
            <circle v-if="node.state" cx="106" cy="18" r="4" />
          </g>
          <text x="490" y="158" class="sc-flow-label">{{ copy.yes }}</text>
          <text x="608" y="240" class="sc-flow-label">{{ copy.no }}</text>
        </svg>
      </div>
    </div>
  </div>
</template>
