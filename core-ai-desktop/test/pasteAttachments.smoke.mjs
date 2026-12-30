// End-to-end smoke for pasting pictures and files into a Cloud and a local message box. The clipboard of the
// computer is left alone: the page gets paste events that hold what Chromium reads from a real one.
// Run with: npm run build && node test/pasteAttachments.smoke.mjs
// SMOKE_SHOTS=<dir> also saves screenshots.
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { startCloudServer } from './fixtures/cloudServer.mjs';
import { launch, throwawayHome, until } from './fixtures/desktopApp.mjs';

async function openApp(cloud) {
  const home = throwawayHome();
  const workspace = path.join(home, 'project');
  mkdirSync(workspace);
  mkdirSync(path.join(home, '.core-ai'));
  writeFileSync(path.join(home, '.core-ai', 'auth.json'), JSON.stringify([{ server_url: cloud.base, api_key: 'k', name: 'Someone', active: true }]));
  const files = { 'report.pdf': '%PDF-1.4 report', 'data.xlsx': 'cells', 'last year/data.xlsx': 'older cells' };
  mkdirSync(path.join(home, 'last year'));
  for (const [name, content] of Object.entries(files)) writeFileSync(path.join(home, name), content);
  const app = await launch({
    home,
    settings: { workspaces: [workspace], lastWorkspace: workspace },
    answers: { 'session/create': { sessionId: 'local-1' } },
  });
  const { send, run } = app;

  /** Sends a paste to the message box. Answers whether the app took it instead of the text box. */
  const paste = (fill) => run(`(async () => {
    const clipboard = new DataTransfer();
    await (${fill})(clipboard);
    const box = document.querySelector('.composer textarea');
    box.focus();
    return !box.dispatchEvent(new ClipboardEvent('paste', { clipboardData: clipboard, bubbles: true, cancelable: true }));
  })()`);
  const picture = `async (clipboard) => {
    const canvas = Object.assign(document.createElement('canvas'), { width: 320, height: 200 });
    const paint = canvas.getContext('2d');
    paint.fillStyle = '#e8590c'; paint.fillRect(0, 0, 320, 200);
    paint.fillStyle = '#fff'; paint.font = '48px sans-serif'; paint.fillText('Menu', 90, 115);
    const blob = await new Promise((resolve) => canvas.toBlob(resolve));
    clipboard.items.add(new File([blob], 'image.png', { type: 'image/png' }));
  }`;
  /** Files as Finder or Explorer copies them: with their place on disk, which a page cannot make up. */
  const pasteFromDisk = async (names) => {
    const input = await send('Runtime.evaluate', { expression: "window.fromDisk = Object.assign(document.createElement('input'), { type: 'file', multiple: true })" });
    await send('DOM.setFileInputFiles', { objectId: input.result.objectId, files: names.map((name) => path.join(home, name)) });
    return paste(`(clipboard) => {
      clipboard.setData('text/plain', ${JSON.stringify(names.join('\r'))});
      for (const file of window.fromDisk.files) clipboard.items.add(file);
    }`);
  };
  const tray = () => app.text('.composer-attachments .attachment-chip .attachment-name');
  const pictures = () => run("document.querySelectorAll('.composer-attachments .attachment-image-tile:not(.uploading) img').length");
  const openCloud = async () => {
    await app.click('.sessions-tab', 'Cloud');
    const row = "[...document.querySelectorAll('.project-session-btn')].find((node) => node.innerText.includes('Look at pictures'))";
    await until(() => run(`Boolean(${row})`), 'the Cloud conversation in the sidebar');
    await run(`${row}.click()`);
    await until(() => run("Boolean(document.querySelector('.remote-composer textarea'))"), 'the Cloud message box');
    await until(() => run("document.querySelector('.remote-status')?.textContent === ''"), 'the connection');
  };
  const staging = path.join(home, '.core-ai', 'app-server', 'staging');
  const copies = () => (existsSync(staging) ? readdirSync(staging, { recursive: true, withFileTypes: true }).filter((entry) => entry.isFile()).map((entry) => entry.name) : []);
  return { ...app, home, files, paste, picture, pasteFromDisk, tray, pictures, openCloud, copies };
}

async function cloudChat() {
  const cloud = await startCloudServer();
  const app = await openApp(cloud);
  try {
    await app.openCloud();
    await app.shot('cloud-1-open');

    // --- a screenshot
    assert.equal(await app.paste(app.picture), true);
    await until(async () => (await app.pictures()) === 1, 'the pasted picture');
    await app.shot('cloud-2-picture');
    const [[blob, upload]] = [...cloud.uploads];
    assert.match(blob, /^ai\/conv\/cloud-session-1\//);
    assert.equal(upload.type, 'image/png');
    assert.deepEqual([...upload.bytes.subarray(0, 4)], [0x89, 0x50, 0x4e, 0x47], 'the whole picture was uploaded');

    // --- files copied from a folder, together with the picture
    assert.equal(await app.pasteFromDisk(['report.pdf', 'data.xlsx']), true);
    await until(async () => (await app.text('.composer-attachments')).join(' ').includes('data.xlsx') && cloud.uploads.size === 3, 'the pasted files');
    assert.deepEqual(await app.tray(), ['report.pdf', 'data.xlsx']);
    await app.shot('cloud-3-files');

    // --- cells from Excel come with a picture of themselves; the text box takes the text
    assert.equal(await app.paste(`async (clipboard) => {
      clipboard.setData('text/plain', 'Region\\tSales'); clipboard.setData('text/rtf', '{}');
      await (${app.picture})(clipboard);
    }`), false);
    assert.equal(cloud.uploads.size, 3);

    // --- all of it is sent
    await until(() => app.run("!document.querySelector('.remote-send').disabled"), 'the uploads to finish');
    await app.type('What is on this menu?');
    await until(async () => (await app.text('.msg.assistant, .bubble.md')).join(' ').includes('Got 3 attachments.'), 'the answer');
    assert.equal(cloud.sent[0].message, 'What is on this menu?');
    assert.deepEqual(cloud.sent[0].attachments.map((item) => [item.type, item.category]), [['IMAGE', 'multimodal'], ['PDF', 'multimodal'], ['FILE', 'sandbox']]);
    assert.match(cloud.sent[0].attachments[0].file_name, /^screenshot-\d{8}-\d{6}\.png$/);
    assert.equal(cloud.uploads.get(cloud.sent[0].attachments[2].blob_name).bytes.toString(), app.files['data.xlsx']);
    await app.shot('cloud-4-sent');

    // --- a picture without words is still a picture once the answer is there
    await app.paste(app.picture);
    await until(async () => (await app.pictures()) === 1, 'the second picture');
    await app.type('');
    await until(async () => (await app.text('.bubble.md')).join(' ').includes('Got 1 attachments.') && !await app.run("Boolean(document.querySelector('.remote-send.is-stop'))"), 'the second answer');
    const settled = () => app.run("[...document.querySelectorAll('.msg.user .bubble')].map((node) => [node.innerText.replace(/\\s+/g, ' ').trim(), node.querySelectorAll('img').length])");
    await until(async () => (await settled()).length === 2, 'both messages');
    await app.shot('cloud-5-picture-only');
    assert.deepEqual(await settled(), [['What is on this menu? report.pdf 15 B data.xlsx 5 B', 1], ['', 1]]);
    await until(() => app.copies().length === 0, 'no copy of a pasted picture to be left on this computer');

    // --- two files of one name stay two files; a failed send gives them back next to what was pasted meanwhile
    const ready = () => app.run("!document.querySelector('.remote-send').disabled");
    await app.pasteFromDisk(['data.xlsx']);
    await until(ready, 'the first file');
    cloud.refuseNext(502, 700);
    await app.type('compare these');
    await until(async () => (await app.tray()).length === 0, 'the message to be sent');
    await app.pasteFromDisk(['last year/data.xlsx']);
    await app.paste(app.picture);
    await until(async () => (await app.tray()).length === 2 && (await app.pictures()) === 1 && await ready(), 'the file of the message that failed');
    await app.shot('cloud-6-given-back');
    await app.type('');
    await until(() => cloud.sent.length === 3, 'the second try');
    assert.equal(cloud.sent[2].message, 'compare these');
    const cells = cloud.sent[2].attachments.filter((item) => item.category === 'sandbox').map((item) => [item.file_name, cloud.uploads.get(item.blob_name).bytes.toString()]);
    assert.deepEqual(cells, [['data.xlsx', 'cells'], ['data-2.xlsx', 'older cells']]);
    assert.deepEqual(app.failures, []);
  } finally {
    await app.close();
    cloud.close();
  }
}

async function cloudWithoutUploads() {
  const cloud = await startCloudServer({ attachmentUpload: false });
  const app = await openApp(cloud);
  try {
    await app.openCloud();
    assert.equal(await app.paste(app.picture), true);
    await until(async () => (await app.text('.toast')).join(' ').includes('does not accept attachments'), 'the reason');
    assert.equal(cloud.uploads.size, 0);
  } finally {
    await app.close();
    cloud.close();
  }
}

async function localChat() {
  const cloud = await startCloudServer();
  const app = await openApp(cloud);
  try {
    assert.equal(await app.paste(app.picture), true);
    await until(async () => (await app.pictures()) === 1, 'the pasted picture');
    assert.equal(await app.pasteFromDisk(['report.pdf', 'data.xlsx']), true);
    await until(async () => (await app.tray()).length === 2, 'the pasted files');
    assert.deepEqual(await app.tray(), ['report.pdf', 'data.xlsx']);
    await app.shot('local-1-files');

    // --- a folder is named in the message instead, and there is an end to what one paste can bring
    await app.pasteFromDisk(['last year']);
    await until(async () => (await app.run("document.querySelector('.composer textarea').value")).endsWith('/last year'), 'the place of the folder');
    const many = Array.from({ length: 25 }, (_, index) => `note-${index}.txt`);
    for (const name of many) writeFileSync(path.join(app.home, name), name);
    await app.pasteFromDisk(many);
    await until(async () => (await app.text('.toast')).join(' ').includes('At most 20 attachments'), 'the limit');
    await until(async () => (await app.tray()).length === 19, 'the files up to it, next to the picture');
    assert.deepEqual(app.failures, []);
  } finally {
    await app.close();
    cloud.close();
  }
}

const results = await Promise.allSettled([cloudChat(), cloudWithoutUploads(), localChat()]);
for (const { reason } of results) if (reason) console.error(reason);
if (results.some(({ status }) => status === 'rejected')) process.exit(1);
console.log('paste attachments smoke passed');
