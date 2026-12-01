import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createServer } from 'node:http';
import { mkdtemp, readdir, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import registryClient from '../dist/test/registryClient.js';

const { RegistryError, downloadRegistryPlugin } = registryClient;

const PACKAGE = Buffer.from('pretend this is a plugin zip');

function serve(handler) {
  return new Promise((resolve) => {
    const server = createServer(handler);
    server.listen(0, '127.0.0.1', () => {
      resolve({
        base: `http://127.0.0.1:${server.address().port}`,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

function entryFor(base) {
  return { server_url: base, api_key: 'coreai_test', insecure: true };
}

function pluginFor(downloadUrl, extra = {}) {
  return {
    id: 'test.plugin',
    name: 'Test',
    version: '0.1.0',
    description: null,
    vendor: null,
    homepage: null,
    downloadUrl,
    sha256: createHash('sha256').update(PACKAGE).digest('hex'),
    size: PACKAGE.length,
    requiredCapabilities: [],
    optionalCapabilities: [],
    components: [],
    updatedAt: null,
    ...extra,
  };
}

async function withDownloadDir(fn) {
  const dir = await mkdtemp(path.join(tmpdir(), 'coreai-registry-'));
  try {
    return await fn(dir);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
}

test('downloads the pinned package and verifies digest and size', async () => {
  const server = await serve((request, response) => {
    assert.equal(request.headers.authorization, 'Bearer coreai_test');
    response.writeHead(200, { 'Content-Length': String(PACKAGE.length) });
    response.end(PACKAGE);
  });
  try {
    await withDownloadDir(async (dir) => {
      const file = await downloadRegistryPlugin(entryFor(server.base), pluginFor(`${server.base}/pkg.zip`), dir);
      assert.equal((await readFile(file)).toString(), PACKAGE.toString());
      assert.deepEqual(await readdir(dir), [path.basename(file)]);
    });
  } finally {
    await server.close();
  }
});

test('follows a redirect without handing the registry credential to the package host', async () => {
  const asset = await serve((request, response) => {
    assert.equal(request.headers.authorization, undefined);
    response.writeHead(200);
    response.end(PACKAGE);
  });
  const host = await serve((request, response) => {
    assert.equal(request.headers.authorization, 'Bearer coreai_test');
    response.writeHead(302, { Location: `${asset.base}/pkg.zip` });
    response.end();
  });
  try {
    await withDownloadDir(async (dir) => {
      const file = await downloadRegistryPlugin(entryFor(host.base), pluginFor(`${host.base}/redirect`), dir);
      assert.equal((await readFile(file)).toString(), PACKAGE.toString());
    });
  } finally {
    await host.close();
    await asset.close();
  }
});

test('rejects redirect loops, unsafe schemes and mismatched digests, and leaves no partial file', async () => {
  const server = await serve((request, response) => {
    if (request.url === '/loop') {
      response.writeHead(302, { Location: '/loop' });
      response.end();
      return;
    }
    if (request.url === '/file') {
      response.writeHead(302, { Location: 'file:///etc/passwd' });
      response.end();
      return;
    }
    response.writeHead(200);
    response.end(PACKAGE);
  });
  try {
    await withDownloadDir(async (dir) => {
      await assert.rejects(
        () => downloadRegistryPlugin(entryFor(server.base), pluginFor(`${server.base}/loop`), dir),
        (error) => error instanceof RegistryError && error.code === 'download_failed' && /redirected too many times/.test(error.message),
      );
      await assert.rejects(
        () => downloadRegistryPlugin(entryFor(server.base), pluginFor(`${server.base}/file`), dir),
        (error) => error instanceof RegistryError && error.code === 'download_failed' && /not allowed/.test(error.message),
      );
      await assert.rejects(
        () => downloadRegistryPlugin(entryFor(server.base), pluginFor(`${server.base}/pkg.zip`, { sha256: 'a'.repeat(64) }), dir),
        (error) => error instanceof RegistryError && error.code === 'digest_mismatch',
      );
      await assert.rejects(
        () => downloadRegistryPlugin(entryFor(server.base), pluginFor(`${server.base}/pkg.zip`, { size: PACKAGE.length + 1 }), dir),
        (error) => error instanceof RegistryError && error.code === 'size_mismatch',
      );
      assert.deepEqual(await readdir(dir), []);
    });
  } finally {
    await server.close();
  }
});
