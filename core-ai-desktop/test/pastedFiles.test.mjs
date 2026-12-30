// What a paste into a message box attaches, by what each app and system puts on the clipboard.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import pasted from '../dist/test/pastedFiles.js';

const onDisk = new Map();
const pathOf = (file) => onDisk.get(file) ?? '';

/** `files` are [name, type, path]; a clipboard bitmap has no path and is always called image.png. */
function clipboard({ text = '', formats = [], files = [] }) {
  const items = files.map(([name, type, path]) => {
    const file = new File(['x'], name, { type });
    if (path) onDisk.set(file, path);
    return { kind: 'file', type, getAsFile: () => file };
  });
  const strings = [...(text ? ['text/plain'] : []), ...formats];
  return {
    types: [...strings, ...(files.length ? ['Files'] : [])],
    items: [...strings.map((type) => ({ kind: 'string', type, getAsFile: () => null })), ...items],
    getData: (type) => (type === 'text/plain' ? text : ''),
  };
}

const paste = (content) => pasted.pastedFiles(clipboard(content), pathOf);
const BITMAP = ['image.png', 'image/png'];

test('a screenshot is attached under a name of its own', () => {
  const { paths, images } = paste({ files: [BITMAP] });
  assert.deepEqual(paths, []);
  assert.match(images[0].name, /^screenshot-\d{8}-\d{6}\.png$/);
});

test('files copied in Finder or Explorer are attached whatever their type', () => {
  const copied = [
    ['report.pdf', 'application/pdf', '/work/report.pdf'],
    ['data.xlsx', '', '/work/data.xlsx'],
    ['image.png', 'image/png', '/work/image.png'],
  ];
  // Finder also puts the names there as text.
  assert.deepEqual(paste({ text: 'report.pdf\rdata.xlsx\rimage.png', files: copied }),
    { paths: ['/work/report.pdf', '/work/data.xlsx', '/work/image.png'], images: [] });
});

test('a picture that Windows holds both as a file and as a bitmap is attached once', () => {
  assert.deepEqual(paste({ files: [BITMAP, ['photo.jpg', 'image/jpeg', 'C:\\Temp\\photo.jpg']] }),
    { paths: ['C:\\Temp\\photo.jpg'], images: [] });
});

test('cells from Excel and words from Word stay text although a picture of them comes along', () => {
  assert.equal(paste({ text: 'Region\tSales\r\nNorth\t12', formats: ['text/html', 'text/rtf'], files: [BITMAP] }), null);
});

test('a picture copied out of a document or a web page is attached', () => {
  assert.equal(paste({ formats: ['text/html', 'text/rtf'], files: [BITMAP] }).images.length, 1);
  assert.equal(paste({ formats: ['text/html'], files: [BITMAP] }).images.length, 1);
});

test('text alone is left to the text box', () => {
  assert.equal(paste({ text: 'hello', formats: ['text/html'] }), null);
  assert.equal(pasted.pastedFiles(null, pathOf), null);
});
