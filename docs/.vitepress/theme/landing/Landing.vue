<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { withBase } from 'vitepress';
import { zh } from './copy.zh';
import { en } from './copy.en';
import { links } from './links';
import { detectPlatform, type Platform } from './platform';
import CoreMark from './CoreMark.vue';
import CoreRings from './CoreRings.vue';
import FilmPlayer from './FilmPlayer.vue';
import InstallPanel from './InstallPanel.vue';
import LpIcon from './LpIcon.vue';
import PolicyDemo from './PolicyDemo.vue';
import ProductStage from './ProductStage.vue';

const props = defineProps<{ lang: 'zh' | 'en' }>();
const t = props.lang === 'en' ? en : zh;
const providers = ['DeepSeek', 'OpenAI', 'Azure OpenAI', 'Azure AI Inference', 'OpenRouter', 'LiteLLM', 'Core AI Gateway'];

const platform = ref<Platform>('other');
onMounted(() => { platform.value = detectPlatform(); });
const downloadLabel = computed(() => ({ mac: t.hero.downloadMac, windows: t.hero.downloadWindows } as Record<string, string>)[platform.value] ?? t.hero.download);

const doc = (path: string) => withBase(path === '/skills/' ? path : t.prefix + path);
const footerHref = (target: string) => (target in links ? links[target as keyof typeof links] : doc(target));
</script>

<template>
  <div class="lp">
    <section class="lp-hero lp-wrap">
      <h1>{{ t.hero.title }}</h1>
      <p class="lp-lead">{{ t.hero.lead }}</p>
      <div class="lp-actions">
        <a class="lp-btn is-primary" :href="links.desktop"><LpIcon name="download" />{{ downloadLabel }}</a>
        <a class="lp-btn" href="#film"><LpIcon name="play" />{{ t.hero.film }}</a>
        <a class="lp-btn" :href="links.repo"><LpIcon name="github" />{{ t.hero.source }}</a>
      </div>
      <p class="lp-hero-note">{{ t.hero.note }} <a href="#install">{{ t.hero.noteLink }}</a></p>
      <ProductStage :copy="t.stage" :prefix="t.prefix" />
    </section>

    <section id="film" class="lp-section lp-wrap">
      <header class="lp-head is-center"><h2>{{ t.film.title }}</h2><p>{{ t.film.lead }}</p></header>
      <FilmPlayer :copy="t.film" />
      <p class="lp-film-note">{{ t.film.note }}</p>
    </section>

    <section class="lp-section lp-wrap">
      <header class="lp-head"><h2>{{ t.core.title }}</h2><p>{{ t.core.lead }}</p></header>
      <CoreRings :copy="t.core" :prefix="t.prefix" />
    </section>

    <section class="lp-section lp-wrap">
      <div class="lp-team">
        <div class="lp-team-copy">
          <h2>{{ t.team.title }}</h2>
          <p class="lp-team-lead">{{ t.team.lead }}</p>
          <dl><div v-for="point in t.team.points" :key="point[0]"><dt>{{ point[0] }}</dt><dd>{{ point[1] }}</dd></div></dl>
          <a class="lp-link" :href="doc('/server')">{{ t.team.link }}</a>
        </div>
        <div class="lp-agent">
          <header><CoreMark /><strong>{{ t.team.agent }}</strong><i>{{ t.team.published }}</i></header>
          <h3>{{ t.team.entriesTitle }}</h3>
          <ul><li v-for="entry in t.team.entries" :key="entry[0]"><b>{{ entry[0] }}</b><span>{{ entry[1] }}</span></li></ul>
        </div>
      </div>
    </section>

    <section class="lp-section lp-wrap">
      <header class="lp-head"><h2>{{ t.features.title }}</h2></header>
      <div class="lp-grid">
        <article class="lp-cell is-wide">
          <div class="lp-cell-art"><PolicyDemo :copy="t.features.policy" /></div>
          <h3>{{ t.features.policy.title }}</h3><p>{{ t.features.policy.text }}</p>
        </article>
        <article class="lp-cell is-half">
          <div class="lp-cell-art" aria-hidden="true">
            <div class="lp-page">
              <span class="lp-page-bar"><i></i>localhost:3000/orders/1042</span>
              <strong>{{ t.features.browser.page }}</strong>
              <span class="lp-page-field"><em>{{ t.features.browser.field }}</em>{{ t.features.browser.value }}</span>
              <span class="lp-page-button">{{ t.features.browser.button }}</span>
              <svg class="lp-cursor" viewBox="0 0 20 20"><path d="M3 2l5.2 14 2-5.8L16 8.2z" /></svg>
            </div>
          </div>
          <h3>{{ t.features.browser.title }}</h3><p>{{ t.features.browser.text }}</p>
        </article>
        <article class="lp-cell">
          <div class="lp-cell-art" aria-hidden="true">
            <div class="lp-diff"><span>{{ t.features.changes.file }}</span><code v-for="row in t.features.changes.rows" :key="row[1]" :class="{ 'is-new': row[0] === '+' }"><i>{{ row[0] }}</i>{{ row[1] }}</code></div>
          </div>
          <h3>{{ t.features.changes.title }}</h3><p>{{ t.features.changes.text }}</p>
        </article>
        <article class="lp-cell">
          <div class="lp-cell-art" aria-hidden="true">
            <ul class="lp-track"><li v-for="row in t.features.trajectory.rows" :key="row[0]"><code>{{ row[0] }}</code><span>{{ row[1] }}</span><i :style="{ width: `${row[2]}%` }"></i></li></ul>
          </div>
          <h3>{{ t.features.trajectory.title }}</h3><p>{{ t.features.trajectory.text }}</p>
        </article>
        <article class="lp-cell">
          <div class="lp-cell-art" aria-hidden="true">
            <div class="lp-chat"><p class="is-user">{{ t.features.resume.before }}</p><span class="lp-chat-mark">{{ t.features.resume.mark }}</span><p>{{ t.features.resume.after }}</p></div>
          </div>
          <h3>{{ t.features.resume.title }}</h3><p>{{ t.features.resume.text }}</p>
        </article>
        <article class="lp-cell">
          <div class="lp-cell-art" aria-hidden="true">
            <ul class="lp-jobs"><li v-for="row in t.features.schedule.rows" :key="row[0]"><i></i>{{ row[0] }}<span>{{ row[1] }}</span></li></ul>
          </div>
          <h3>{{ t.features.schedule.title }}</h3><p>{{ t.features.schedule.text }}</p>
        </article>
        <article class="lp-cell">
          <div class="lp-cell-art" aria-hidden="true">
            <div class="lp-screen"><span class="lp-screen-app"><i></i><i></i><i></i></span><span class="lp-screen-steps"><b v-for="step in t.features.computer.steps" :key="step">{{ step }}</b></span></div>
          </div>
          <h3>{{ t.features.computer.title }}</h3><p>{{ t.features.computer.text }}</p>
        </article>
        <article class="lp-cell">
          <div class="lp-cell-art" aria-hidden="true">
            <div class="lp-chat"><p class="is-user">{{ t.features.chat.ask }}</p><p>{{ t.features.chat.answer }}</p></div>
          </div>
          <h3>{{ t.features.chat.title }}</h3><p>{{ t.features.chat.text }}</p>
        </article>
      </div>
    </section>

    <section class="lp-section lp-wrap lp-models">
      <header class="lp-head is-center"><h2>{{ t.models.title }}</h2><p>{{ t.models.lead }}</p></header>
      <ul><li v-for="provider in providers" :key="provider">{{ provider }}</li><li class="is-any">{{ t.models.any }}</li></ul>
      <p class="lp-models-plans">{{ t.models.plans }} <a class="lp-link" :href="doc('/desktop#chatgpt-plan')">{{ t.stage.tabs[0].link }}</a></p>
    </section>

    <section id="install" class="lp-section lp-wrap">
      <header class="lp-head"><h2>{{ t.start.title }}</h2><p>{{ t.start.lead }}</p></header>
      <InstallPanel :copy="t.start" />
      <h3 class="lp-next-title">{{ t.start.nextTitle }}</h3>
      <ul class="lp-next">
        <li v-for="step in t.start.next" :key="step[0]"><a :href="doc(step[2])"><strong>{{ step[0] }}</strong><span>{{ step[1] }}</span></a></li>
      </ul>
    </section>

    <section class="lp-section lp-wrap lp-faq">
      <h2>{{ t.faq.title }}</h2>
      <div><details v-for="item in t.faq.items" :key="item[0]"><summary>{{ item[0] }}</summary><p>{{ item[1] }}</p></details></div>
    </section>

    <section class="lp-end lp-wrap">
      <h2>{{ t.end.title }}</h2>
      <div class="lp-actions">
        <a class="lp-btn is-primary" :href="links.desktop"><LpIcon name="download" />{{ downloadLabel }}</a>
        <a class="lp-btn" :href="doc('/quickstart')">{{ t.end.docs }}</a>
      </div>
    </section>

    <footer class="lp-footer">
      <div class="lp-wrap">
        <CoreMark />
        <nav v-for="group in t.footer" :key="group.title" :aria-label="group.title">
          <h3>{{ group.title }}</h3>
          <a v-for="item in group.items" :key="item[0]" :href="footerHref(item[1])">{{ item[0] }}</a>
        </nav>
      </div>
    </footer>
  </div>
</template>
