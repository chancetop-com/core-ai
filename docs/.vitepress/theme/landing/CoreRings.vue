<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue';
import { withBase } from 'vitepress';
import type { LandingCopy } from './copy.zh';

defineProps<{ copy: LandingCopy['core']; prefix: string }>();

// The logo's nested C, extended by one ring. Each arc opens toward the row that describes it.
const CX = 322;
const CY = 340;
const OPENING = (75 * Math.PI) / 180;
const ring = (id: string, radius: number, width: number) => {
  const x = CX + radius * Math.cos(OPENING);
  const dy = radius * Math.sin(OPENING);
  return { id, width, x, y: CY - dy, d: `M${x} ${CY - dy}A${radius} ${radius} 0 1 0 ${x} ${CY + dy}` };
};
const rings = [ring('server', 300, 34), ring('desktop', 202, 27), ring('cli', 104, 21)];
const rowTop: Record<string, number> = { framework: CY, ...Object.fromEntries(rings.map((item) => [item.id, item.y])) };

const root = ref<HTMLElement>();
const hovered = ref('');
const armed = ref(false);
const drawn = ref(false);
let observer: IntersectionObserver | undefined;

onMounted(() => {
  if (!root.value || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  armed.value = true;
  observer = new IntersectionObserver(([entry]) => {
    if (!entry.isIntersecting) return;
    drawn.value = true;
    observer?.disconnect();
  }, { threshold: 0.25 });
  observer.observe(root.value);
});
onBeforeUnmount(() => observer?.disconnect());
</script>

<template>
  <div ref="root" class="lp-core" :class="{ 'is-armed': armed, 'is-drawn': drawn }">
    <svg class="lp-core-art" viewBox="0 0 1200 660" preserveAspectRatio="xMinYMid slice" aria-hidden="true">
      <g v-for="item in rings" :key="item.id" :class="[`ring-${item.id}`, { 'is-on': hovered === item.id }]">
        <path class="lp-core-ring" :d="item.d" :stroke-width="item.width" pathLength="1" />
        <path class="lp-core-line" :d="`M${item.x + item.width / 2 + 8} ${item.y}H640`" />
      </g>
      <g class="ring-framework" :class="{ 'is-on': hovered === 'framework' }">
        <circle class="lp-core-dot" :cx="CX + 26" :cy="CY" r="17" />
        <path class="lp-core-line" :d="`M${CX + 51} ${CY}H640`" />
      </g>
    </svg>
    <ul class="lp-core-rows">
      <li v-for="layer in copy.layers" :key="layer.id" :style="{ '--top': `${(rowTop[layer.id] / 660) * 100}%` }">
        <a
          :href="withBase(prefix + layer.href)" @mouseenter="hovered = layer.id" @mouseleave="hovered = ''"
          @focus="hovered = layer.id" @blur="hovered = ''"
        >
          <span class="lp-core-name">{{ layer.name }}<i>{{ layer.scope }}</i></span>
          <span class="lp-core-text">{{ layer.text }}</span>
        </a>
      </li>
    </ul>
    <div class="lp-core-shared">
      <h3>{{ copy.sharedTitle }}</h3>
      <dl><div v-for="item in copy.shared" :key="item[0]"><dt>{{ item[0] }}</dt><dd>{{ item[1] }}</dd></div></dl>
    </div>
  </div>
</template>
