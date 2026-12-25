<script setup lang="ts">
import type { LandingCopy } from '../copy.zh';
import CoreMark from '../CoreMark.vue';

defineProps<{ copy: LandingCopy['stage']['desktop'] }>();
const rows = [['food', '6', '150.65'], ['books', '3', '54.49'], ['transport', '3', '9.00']];
const nav = ['New chat', 'Skills', 'Memory', 'Hub', 'Plugins', 'More'];
</script>

<template>
  <div class="sc-desktop">
    <aside class="sc-side">
      <div class="sc-side-brand"><CoreMark /><span class="sc-seg"><b>Local</b><i>Cloud</i></span></div>
      <span v-for="item in nav" :key="item" class="sc-side-item">{{ item }}</span>
      <span class="sc-side-title">Projects</span>
      <span class="sc-side-item">{{ copy.project }}</span>
      <span v-for="(item, index) in copy.sessions" :key="item" class="sc-side-item is-nested" :class="{ 'is-active': index === 0 }">{{ item }}</span>
    </aside>
    <section class="sc-chat">
      <header class="sc-chat-head">{{ copy.title }}</header>
      <div class="sc-chat-body">
        <p class="sc-bubble">{{ copy.ask }}</p>
        <div class="sc-chips"><span>Thought · 9s</span><span>Tool use (3) · 2s</span></div>
        <p>{{ copy.answer[0] }}<code>data/expenses.csv</code>{{ copy.answer[1] }}<code>SUMMARY.md</code>{{ copy.stop }}</p>
        <table class="sc-table">
          <thead><tr><th v-for="column in copy.columns" :key="column">{{ column }}</th></tr></thead>
          <tbody>
            <tr v-for="row in rows" :key="row[0]"><td v-for="cell in row" :key="cell">{{ cell }}</td></tr>
            <tr class="is-total"><td>{{ copy.total }}</td><td>12</td><td>214.14</td></tr>
          </tbody>
        </table>
        <p>{{ copy.share }}</p>
      </div>
      <footer class="sc-composer">
        <span class="sc-composer-input">{{ copy.input }}</span>
        <span class="sc-composer-bar"><i>deepseek-v4-flash</i><i>workspace-auto</i><b><svg viewBox="0 0 16 16"><path d="M8 12.5V4M4.5 7.2 8 3.7l3.5 3.5" /></svg></b></span>
      </footer>
    </section>
    <aside class="sc-dock">
      <header class="sc-dock-tabs"><i>Browser</i><b>Artifacts</b></header>
      <div class="sc-doc">
        <span class="sc-doc-name">SUMMARY.md</span>
        <strong>{{ copy.heading }}</strong>
        <div v-for="row in rows" :key="row[0]" class="sc-bar">
          <span>{{ row[0] }}</span><span>{{ row[2] }}</span>
          <i :style="{ width: `${(Number(row[2]) / 214.14) * 100}%` }"></i>
        </div>
      </div>
    </aside>
  </div>
</template>
