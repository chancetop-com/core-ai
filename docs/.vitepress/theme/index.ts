import DefaultTheme from 'vitepress/theme';
import type { Theme } from 'vitepress';
import Layout from './Layout.vue';
import Landing from './landing/Landing.vue';
import './style.css';
import './landing/landing.css';
import './landing/scenes.css';

export default {
  extends: DefaultTheme,
  Layout,
  enhanceApp({ app }) {
    app.component('Landing', Landing);
  }
} satisfies Theme;
