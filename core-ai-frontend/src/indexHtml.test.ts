import { readFileSync } from 'node:fs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const inlineScript = /<script>([\s\S]*?)<\/script>/.exec(readFileSync('index.html', 'utf8'))![1];

function loadPage() {
  const reload = vi.fn();
  const listeners: Record<string, (event: { target: unknown }) => void> = {};
  const addEventListener = (type: string, listener: (event: { target: unknown }) => void) => { listeners[type] = listener; };
  new Function('addEventListener', 'location', inlineScript)(addEventListener, { reload });
  return {
    reload,
    failToLoad: (target: unknown) => {
      listeners.error({ target });
      vi.runAllTimers();
    },
  };
}

function script(src: string, type = 'module') {
  return Object.assign(document.createElement('script'), { src, type });
}

describe('index.html', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    sessionStorage.clear();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('loads the page again when its scripts are missing', () => {
    const page = loadPage();

    page.failToLoad(script('/assets/js/index-abc123.js'));

    expect(page.reload).toHaveBeenCalledOnce();
  });

  it('gives up when the scripts stay missing', () => {
    const pages = Array.from({ length: 12 }, () => {
      const page = loadPage();
      page.failToLoad(script('https://cdn.example.com/web-assets/assets/js/index-abc123.js'));
      return page;
    });

    expect(pages.filter(page => page.reload.mock.calls.length > 0)).toHaveLength(10);
  });

  it('ignores every other error', () => {
    const page = loadPage();

    page.failToLoad(window);
    page.failToLoad(script('/src/main.tsx'));
    page.failToLoad(Object.assign(document.createElement('img'), { src: '/assets/wall-abc123.webp' }));
    page.failToLoad(Object.assign(document.createElement('img'), { src: 'https://example.com/assets/js/spinner.gif' }));
    page.failToLoad(script('chrome-extension://abc/assets/js/content.js', ''));

    expect(page.reload).not.toHaveBeenCalled();
  });

  it('does not reload when the browser stores nothing, because it could not stop', () => {
    vi.stubGlobal('sessionStorage', { getItem: () => { throw new Error('denied'); } });
    const page = loadPage();

    page.failToLoad(script('/assets/js/index-abc123.js'));

    expect(page.reload).not.toHaveBeenCalled();
  });
});
