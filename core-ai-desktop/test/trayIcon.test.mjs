import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

test('macOS tray ships a 16-point template with standard and Retina representations', () => {
  for (const [file, pixels] of [['trayTemplate.png', 16], ['trayTemplate@2x.png', 32]]) {
    const png = readFileSync(new URL(`../dist/${file}`, import.meta.url));
    assert.equal(png.toString('ascii', 12, 16), 'IHDR', file);
    assert.equal(png.readUInt32BE(16), pixels, `${file} width`);
    assert.equal(png.readUInt32BE(20), pixels, `${file} height`);
    assert.equal(png[25], 6, `${file} must have an RGBA channel layout`);
  }
});
