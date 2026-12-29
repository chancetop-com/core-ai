<script setup lang="ts">
import { nextTick, ref } from 'vue';
import { withBase } from 'vitepress';
import type { LandingCopy } from './copy.zh';

defineProps<{ copy: LandingCopy['film'] }>();
const video = ref<HTMLVideoElement>();
const started = ref(false);

async function play() {
  // Start inside the click, or Safari refuses to play with sound
  video.value?.play().catch(() => {});
  started.value = true;
  await nextTick();
  video.value?.focus();
}
</script>

<template>
  <div class="lp-film">
    <video
      ref="video" :src="withBase(`/film/core-ai-desktop-${copy.cut}.mp4`)" :poster="withBase(`/film/poster-${copy.cut}.jpg`)"
      :controls="started" :aria-label="copy.title" width="1920" height="1080" preload="none" playsinline
    ></video>
    <button v-if="!started" type="button" class="lp-film-play" @click="play">
      <span><svg viewBox="0 0 20 20" aria-hidden="true"><path d="M6 3.4v13.2c0 .6.7 1 1.2.7l10-6.6a.8.8 0 0 0 0-1.4l-10-6.6A.8.8 0 0 0 6 3.4Z" /></svg></span>
      <b>{{ copy.play }}</b>
    </button>
  </div>
</template>
