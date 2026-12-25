<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue';
import type { LandingCopy } from './copy.zh';
import { install } from './links';
import { detectPlatform } from './platform';

defineProps<{ copy: LandingCopy['start'] }>();
const selected = ref(0);
const copied = ref(false);
let timer: ReturnType<typeof setTimeout> | undefined;

onMounted(() => {
  const index = install.findIndex((item) => item.id === detectPlatform());
  if (index >= 0) selected.value = index;
});
onBeforeUnmount(() => clearTimeout(timer));

async function copyCommands() {
  try {
    await navigator.clipboard.writeText(install[selected.value].lines.join('\n'));
  } catch {
    return;
  }
  copied.value = true;
  clearTimeout(timer);
  timer = setTimeout(() => { copied.value = false; }, 2000);
}
</script>

<template>
  <div class="lp-install">
    <div class="lp-install-bar">
      <button v-for="(item, index) in install" :key="item.id" type="button" :aria-pressed="selected === index" @click="selected = index">{{ item.label }}</button>
      <button type="button" class="lp-install-copy" @click="copyCommands"><span aria-live="polite">{{ copied ? copy.copied : copy.copy }}</span></button>
    </div>
    <pre tabindex="0"><code><span v-for="line in install[selected].lines" :key="line">{{ line }}
</span></code></pre>
  </div>
</template>
