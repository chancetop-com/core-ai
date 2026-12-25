<script setup lang="ts">
import { computed } from 'vue';
import { useData } from 'vitepress';
import DefaultTheme from 'vitepress/theme';
import LanguageSwitch from './LanguageSwitch.vue';
import DocContext from './DocContext.vue';
import ImagePreview from './ImagePreview.vue';
import LpIcon from './landing/LpIcon.vue';
import { links } from './landing/links';

const { frontmatter, page } = useData();
const isLanding = computed(() => frontmatter.value.pageClass === 'landing-page');
const downloadLabel = computed(() => (page.value.relativePath.startsWith('en/') ? 'Download' : '下载'));
</script>
<template>
  <DefaultTheme.Layout>
    <template #nav-bar-content-before><LanguageSwitch /></template>
    <template #nav-bar-content-after>
      <a v-if="isLanding" class="lp-nav-download" :href="links.desktop"><LpIcon name="download" />{{ downloadLabel }}</a>
    </template>
    <template #doc-before><DocContext /></template>
    <template #layout-bottom><ImagePreview /></template>
  </DefaultTheme.Layout>
</template>
