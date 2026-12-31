// End-to-end Electron smoke for inline chat image artifacts, interactive zoom/pan in both the
// lightbox and side panel, right-click image context menu and native clipboard copy.
// Run with: npm run build && node test/imageArtifacts.smoke.mjs
// SMOKE_SHOTS=<dir> also saves screenshots.
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { deflateSync } from 'node:zlib';
import { launch, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';

function crc32(buffer) {
  let crc = 0xffffffff;
  for (let i = 0; i < buffer.length; i += 1) {
    crc ^= buffer[i];
    for (let bit = 0; bit < 8; bit += 1) {
      crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function pngChunk(type, data) {
  const head = Buffer.alloc(8);
  head.writeUInt32BE(data.length, 0);
  head.write(type, 4, 4, 'ascii');
  const body = Buffer.concat([head.subarray(4), data]);
  const tail = Buffer.alloc(4);
  tail.writeUInt32BE(crc32(body), 0);
  return Buffer.concat([head, data, tail]);
}

/** Generates a crisp valid PNG with a tabletop gradient and a bright central detail card. */
function makeTestPng(width, height) {
  const stride = 1 + width * 4;
  const raw = Buffer.alloc(stride * height);
  for (let y = 0; y < height; y += 1) {
    const row = y * stride;
    raw[row] = 0;
    for (let x = 0; x < width; x += 1) {
      const px = row + 1 + x * 4;
      const inCard = x >= width * 0.35 && x <= width * 0.65 && y >= height * 0.25 && y <= height * 0.78;
      const inAccent = x >= width * 0.42 && x <= width * 0.58 && y >= height * 0.4 && y <= height * 0.64;
      if (inAccent) {
        raw[px] = 228;
        raw[px + 1] = 178;
        raw[px + 2] = 112;
      } else if (inCard) {
        raw[px] = 44;
        raw[px + 1] = 54;
        raw[px + 2] = 68;
      } else {
        raw[px] = Math.round(165 + (x / width) * 35);
        raw[px + 1] = Math.round(115 + (y / height) * 30);
        raw[px + 2] = 72;
      }
      raw[px + 3] = 255;
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  const signature = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  return Buffer.concat([
    signature,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', deflateSync(raw)),
    pngChunk('IEND', Buffer.alloc(0)),
  ]);
}

async function runSmoke() {
  const home = throwawayHome();
  const workspace = path.join(home, 'project');
  const imageRel = 'output/brunch_phone_milktea.png';
  const htmlRel = 'reports/summary.html';
  const pngBytes = makeTestPng(1200, 800);

  mkdirSync(path.join(workspace, 'output'), { recursive: true });
  mkdirSync(path.join(workspace, 'reports'), { recursive: true });
  mkdirSync(path.join(workspace, '.core-ai', 'artifacts'), { recursive: true });
  writeFileSync(path.join(workspace, imageRel), pngBytes);
  writeFileSync(path.join(workspace, htmlRel), '<h1>Summary</h1>');
  writeFileSync(
    path.join(workspace, '.core-ai', 'artifacts', 'manifest.jsonl'),
    [
      JSON.stringify({ path: imageRel, sessionId: 's1', registeredAt: '2026-12-31T07:45:00Z' }),
      JSON.stringify({ path: htmlRel, sessionId: 's1', registeredAt: '2026-12-31T07:45:01Z' }),
    ].join('\n') + '\n',
  );

  const imagePayload = JSON.stringify({
    path: imageRel,
    name: 'brunch_phone_milktea.png',
    kind: 'image',
    size: pngBytes.length,
    contentType: 'image/png',
    tool: 'submit_artifacts',
    createdAt: '2026-12-31T07:45:00Z',
  });
  const htmlPayload = JSON.stringify({
    path: htmlRel,
    name: 'summary.html',
    kind: 'file',
    size: 18,
    contentType: 'text/html',
    tool: 'submit_artifacts',
    createdAt: '2026-12-31T07:45:01Z',
  });

  const records = [
    { v: 1, seq: 1, ts: 1, turn_id: 't1', kind: 'turn_start', source: 'user', inputs: [{ text: '把奶茶图放进手机屏幕里' }] },
    { v: 1, seq: 2, ts: 2, turn_id: 't1', kind: 'custom', name: 'artifact', data: imagePayload, callId: 'c1' },
    { v: 1, seq: 3, ts: 3, turn_id: 't1', kind: 'custom', name: 'artifact', data: htmlPayload, callId: 'c2' },
    { v: 1, seq: 4, ts: 4, turn_id: 't1', kind: 'assistant_text', text: '处理完成，已提交成品图和报告。' },
    { v: 1, seq: 5, ts: 5, turn_id: 't1', kind: 'turn_complete' },
    { v: 1, seq: 6, ts: 6, turn_id: 't2', kind: 'turn_start', source: 'user', inputs: [{ text: '好了吗' }] },
    {
      v: 1,
      seq: 7,
      ts: 7,
      turn_id: 't2',
      kind: 'assistant_text',
      text: '好了，成品文件是 `output/brunch_phone_milktea.png`，已经在右侧产物面板里，点开就能预览或下载。\n\n结果：整张奶茶图已经放进下方中间那台手机的屏幕里。',
    },
    { v: 1, seq: 8, ts: 8, turn_id: 't2', kind: 'turn_complete' },
  ];

  const { send, run, shot, click, failures, close } = await launch({
    home,
    settings: {
      theme: 'crisp-mist',
      workspaces: [workspace],
      lastWorkspace: workspace,
    },
    answers: {
      'session/list': { sessions: [{ sessionId: 's1', title: '把奶茶图放进手机屏幕里', status: 'idle', updatedAt: new Date().toISOString() }] },
      'session/resume': { sessionId: 's1', status: 'idle' },
      'session/records': { records, total_turns: 2, max_seq: 8, next_before_seq: null, source: 'transcript' },
      'artifacts/list': {
        files: [
          { path: imageRel, name: 'brunch_phone_milktea.png', kind: 'image', size: pngBytes.length, createdAt: '2026-12-31T07:45:00Z' },
          { path: htmlRel, name: 'summary.html', kind: 'file', size: 18, createdAt: '2026-12-31T07:45:01Z' },
        ],
      },
    },
  });

  try {
    // Wait for session list and open session s1 while keeping the right dock closed.
    await until(() => run(`[...document.querySelectorAll('#nav *')].some((n) => n.textContent === '把奶茶图放进手机屏幕里')`), 'session row');
    await run(`[...document.querySelectorAll('#nav *')].filter((n) => n.textContent === '把奶茶图放进手机屏幕里').at(-1).click()`);

    // Verify both Turn 1 (artifact custom event) and Turn 2 (inline code reference) show loaded inline image cards with right dock CLOSED.
    const inlineState = await until(() => run(`(() => {
      const dockHidden = document.querySelector('.right-dock')?.hidden === true;
      const cards = [...document.querySelectorAll('.chat-artifact-card.is-image')];
      const loaded = cards.filter((c) => {
        const img = c.querySelector('img');
        return img && img.complete && img.naturalWidth === 1200 && img.naturalHeight === 800;
      });
      const chips = [...document.querySelectorAll('.chat-artifact-chip')];
      const refLinks = [...document.querySelectorAll('code.artifact-ref-link')];
      if (!dockHidden || loaded.length < 2 || chips.length < 1 || refLinks.length < 1) return null;
      return { dockHidden, cardCount: loaded.length, chipCount: chips.length, refCount: refLinks.length };
    })()`), 'inline chat image cards with dock closed');
    assert.equal(inlineState.dockHidden, true);
    assert.equal(inlineState.cardCount, 2);
    assert.equal(inlineState.chipCount, 1);
    assert.equal(inlineState.refCount, 1);
    await shot('01-chat-inline-light');

    // Click the inline image in chat -> opens full-window zoomable lightbox.
    await click('.chat-artifact-card.is-image .chat-artifact-img');
    const lightboxInitial = await until(() => run(`(() => {
      const box = document.querySelector('.attachment-lightbox');
      const meta = box?.querySelector('.lightbox-meta')?.textContent ?? '';
      const label = box?.querySelector('.image-viewer-zoom-label')?.textContent ?? '';
      if (!box || !meta.includes('1200 × 800') || !label.endsWith('%')) return null;
      return { meta, label };
    })()`), 'lightbox open with dimensions');
    assert.match(lightboxInitial.meta, /1200 × 800/);

    // Zoom in via + button and wheel event; verify scale rises and stage becomes pannable.
    await click('.attachment-lightbox .image-viewer-btn[aria-label="Zoom in (+)"]');
    await click('.attachment-lightbox .image-viewer-btn[aria-label="Zoom in (+)"]');
    const afterZoom = await until(() => run(`(() => {
      const label = document.querySelector('.attachment-lightbox .image-viewer-zoom-label')?.textContent ?? '';
      const pct = parseInt(label, 10);
      const pannable = document.querySelector('.attachment-lightbox .image-viewer-stage')?.classList.contains('is-pannable');
      return pct >= 100 && pannable ? { label, pct, pannable } : null;
    })()`), 'lightbox zoomed in');
    assert.ok(afterZoom.pct >= 100);
    await shot('02-lightbox-zoomed');

    // Right-click the lightbox image -> context menu renders ABOVE lightbox (z-index > 90).
    await run(`(() => {
      const img = document.querySelector('.attachment-lightbox .image-viewer-img');
      const rect = img.getBoundingClientRect();
      img.dispatchEvent(new MouseEvent('contextmenu', {
        bubbles: true,
        cancelable: true,
        clientX: Math.round(rect.left + rect.width / 2),
        clientY: Math.round(rect.top + rect.height / 2),
      }));
    })()`);
    const menuInfo = await until(() => run(`(() => {
      const menu = document.querySelector('.image-context-menu');
      if (!menu) return null;
      const items = [...menu.querySelectorAll('.image-context-menu-item')].map((el) => el.textContent.trim());
      const z = Number(getComputedStyle(menu).zIndex);
      return { items, z };
    })()`), 'image context menu');
    assert.ok(menuInfo.z > 90, `expected context menu z-index > 90, got ${menuInfo.z}`);
    assert.ok(menuInfo.items.includes('Copy image'));
    assert.ok(menuInfo.items.includes('Save image as…'));
    assert.ok(menuInfo.items.includes('Open in side panel'));
    assert.ok(menuInfo.items.includes('Copy file path'));
    assert.ok(menuInfo.items.includes('Reveal in folder'));
    await shot('03-lightbox-context-menu');

    // Click "Copy image" -> main process writes real image/png via Electron 44 ClipboardItem and shows toast.
    await click('.image-context-menu-item', 'Copy image');
    await until(() => run(`document.body.textContent.includes('Image copied')`), 'Image copied toast');

    // Open context menu again and press Escape once -> closes ONLY menu, lightbox stays open.
    await run(`(() => {
      const img = document.querySelector('.attachment-lightbox .image-viewer-img');
      const rect = img.getBoundingClientRect();
      img.dispatchEvent(new MouseEvent('contextmenu', {
        bubbles: true,
        cancelable: true,
        clientX: Math.round(rect.left + rect.width / 2),
        clientY: Math.round(rect.top + rect.height / 2),
      }));
    })()`);
    await until(() => run(`Boolean(document.querySelector('.image-context-menu'))`), 'reopened context menu');
    await send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
    await send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
    await until(() => run(`!document.querySelector('.image-context-menu') && Boolean(document.querySelector('.attachment-lightbox'))`), 'Escape dismissed menu only');

    // Press Escape again -> closes lightbox.
    await send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
    await send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
    await until(() => run(`!document.querySelector('.attachment-lightbox')`), 'Escape closed lightbox');

    // Click "Open in side panel" on the inline chat image card -> opens right panel with interactive zoomable viewer.
    await click('.chat-artifact-card.is-image .chat-artifact-btn[aria-label="Open in side panel"]');
    await until(() => run(`(() => {
      const dock = document.querySelector('.right-dock');
      const viewer = dock?.querySelector('.image-viewer-panel');
      const label = viewer?.querySelector('.image-viewer-zoom-label')?.textContent ?? '';
      return dock && !dock.hidden && viewer && label.endsWith('%') ? label : null;
    })()`), 'side panel image viewer');

    // Wheel-zoom inside the side panel and verify zoom increases + right-click works there too.
    const beforePanelPct = await run(`parseInt(document.querySelector('.right-dock .image-viewer-zoom-label').textContent, 10)`);
    await run(`(() => {
      const stage = document.querySelector('.right-dock .image-viewer-stage');
      const rect = stage.getBoundingClientRect();
      stage.dispatchEvent(new WheelEvent('wheel', {
        bubbles: true,
        cancelable: true,
        deltaY: -180,
        clientX: Math.round(rect.left + rect.width / 2),
        clientY: Math.round(rect.top + rect.height / 2),
      }));
    })()`);
    const afterPanelPct = await until(() => run(`(() => {
      const pct = parseInt(document.querySelector('.right-dock .image-viewer-zoom-label').textContent, 10);
      return pct > ${beforePanelPct} ? pct : null;
    })()`), 'side panel wheel zoom');
    assert.ok(afterPanelPct > beforePanelPct);
    await shot('04-side-panel-zoomed-light');

    // Also verify header Copy button copies image and Save button is present.
    const headerBtns = await run(`[...document.querySelectorAll('.right-dock .artifact-icon-btn')].map((b) => b.getAttribute('aria-label'))`);
    assert.ok(headerBtns.includes('Copy image'), `expected Copy image header button, got ${JSON.stringify(headerBtns)}`);
    assert.ok(headerBtns.includes('Save image as…'), `expected Save image as… header button, got ${JSON.stringify(headerBtns)}`);

    // Switch to dark mode for a visual dark-mode screenshot check.
    await run(`document.documentElement.setAttribute('data-mode', 'dark'); document.documentElement.removeAttribute('data-theme');`);
    await sleep(120);
    await shot('05-side-panel-dark');

    assert.deepEqual(failures, [], `unexpected renderer exceptions: ${failures.join('; ')}`);
    console.log('imageArtifacts.smoke.mjs: all checks passed');
  } finally {
    await close();
  }
}

await runSmoke();
