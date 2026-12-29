<script setup lang="ts">
defineProps<{ name: 'download' | 'github' | 'play' }>();
</script>

<template>
  <svg v-if="name === 'download'" class="lp-icon" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path d="M10 3v9M6.2 8.6 10 12.4l3.8-3.8M3.5 13.5v1.8c0 .9.7 1.7 1.7 1.7h9.6c1 0 1.7-.8 1.7-1.7v-1.8" />
  </svg>
  <svg v-else-if="name === 'play'" class="lp-icon" viewBox="0 0 20 20" fill="currentColor" aria-hidden="true">
    <path d="M6 3.4v13.2c0 .6.7 1 1.2.7l10-6.6a.8.8 0 0 0 0-1.4l-10-6.6A.8.8 0 0 0 6 3.4Z" />
  </svg>
  <svg v-else class="lp-icon" viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
    <path d="M8 0a8 8 0 0 0-2.53 15.59c.4.07.55-.17.55-.38l-.01-1.49c-2.23.48-2.7-.95-2.7-.95-.36-.93-.89-1.17-.89-1.17-.73-.5.05-.49.05-.49.8.06 1.23.83 1.23.83.71 1.23 1.87.87 2.33.67.07-.52.28-.87.5-1.07-1.77-.2-3.64-.89-3.64-3.95 0-.88.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82a7.6 7.6 0 0 1 4 0c1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48l-.01 2.2c0 .21.15.46.55.38A8 8 0 0 0 8 0Z" />
  </svg>
</template>
