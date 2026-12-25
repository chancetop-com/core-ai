<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue';
import { withBase } from 'vitepress';
import type { LandingCopy } from './copy.zh';
import DesktopScene from './scenes/DesktopScene.vue';
import CliScene from './scenes/CliScene.vue';
import WorkflowScene from './scenes/WorkflowScene.vue';
import ServerScene from './scenes/ServerScene.vue';
import JavaScene from './scenes/JavaScene.vue';

const props = defineProps<{ copy: LandingCopy['stage']; prefix: string }>();
const scenes = { desktop: DesktopScene, cli: CliScene, workflow: WorkflowScene, server: ServerScene, java: JavaScene };
type SceneId = keyof typeof scenes;

const active = ref(0);
const touring = ref(true);
const visible = ref(false);
const root = ref<HTMLElement>();
const tabList = ref<HTMLElement>();
let observer: IntersectionObserver | undefined;

const sceneOf = (id: string) => scenes[id as SceneId];
const sceneCopy = (id: string) => props.copy[id as SceneId] as never;

function show(index: number) {
  active.value = (index + props.copy.tabs.length) % props.copy.tabs.length;
  const tab = tabList.value?.children[active.value] as HTMLElement | undefined;
  if (tab && tabList.value) tabList.value.scrollTo({ left: tab.offsetLeft - 24, behavior: 'smooth' });
}

function select(index: number) {
  touring.value = false;
  show(index);
}

function move(event: KeyboardEvent) {
  const last = props.copy.tabs.length - 1;
  const target = { ArrowRight: active.value + 1, ArrowLeft: active.value - 1, Home: 0, End: last }[event.key];
  if (target === undefined) return;
  event.preventDefault();
  select(target);
  (tabList.value?.children[active.value] as HTMLElement | undefined)?.focus();
}

onMounted(() => {
  observer = new IntersectionObserver(([entry]) => { visible.value = entry.isIntersecting; }, { threshold: 0.4 });
  if (root.value) observer.observe(root.value);
});
onBeforeUnmount(() => observer?.disconnect());
</script>

<template>
  <div ref="root" class="lp-stage" :class="{ 'is-touring': touring, 'is-visible': visible }">
    <div ref="tabList" class="lp-stage-tabs" role="tablist" :aria-label="copy.label" @keydown="move">
      <button
        v-for="(tab, index) in copy.tabs" :id="`stage-tab-${tab.id}`" :key="tab.id" type="button" role="tab"
        :aria-selected="active === index" :aria-controls="`stage-panel-${tab.id}`" :tabindex="active === index ? 0 : -1"
        @click="select(index)"
      >
        {{ tab.label }}
        <!-- The progress animation itself drives the tour, so pausing it pauses everything -->
        <i v-if="touring && active === index" class="lp-stage-progress" @animationend="show(index + 1)"></i>
      </button>
    </div>
    <div class="lp-stage-panels">
      <div
        v-for="(tab, index) in copy.tabs" :id="`stage-panel-${tab.id}`" :key="tab.id" class="lp-stage-panel" role="tabpanel"
        :aria-labelledby="`stage-tab-${tab.id}`" :class="{ 'is-active': active === index }"
      >
        <div class="lp-window" aria-hidden="true">
          <div class="lp-window-bar"><i></i><i></i><i></i></div>
          <component :is="sceneOf(tab.id)" :copy="sceneCopy(tab.id)" />
        </div>
        <p class="lp-stage-caption">{{ tab.caption }} <a :href="withBase(prefix + tab.href)">{{ tab.link }}</a></p>
      </div>
    </div>
  </div>
</template>
