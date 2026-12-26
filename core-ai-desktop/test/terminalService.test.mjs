// Shell bookkeeping of the Terminal panel, with a scripted pty in place of a real shell.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import os from 'node:os';
import path from 'node:path';
import terminalService from '../dist/test/terminalService.js';

const { TerminalService, terminalEnv, userShell } = terminalService;

function setup() {
  const events = [];
  const ptys = [];
  const service = new TerminalService({ data: (event) => events.push(event), exit: (event) => events.push(event) }, (file, args, options) => {
    const pty = {
      file, args, options, calls: [],
      onData: (listener) => { pty.print = listener; },
      onExit: (listener) => { pty.end = listener; },
      write: (data) => pty.calls.push(['write', data]),
      resize: (cols, rows) => pty.calls.push(['resize', cols, rows]),
      pause: () => pty.calls.push(['pause']),
      resume: () => pty.calls.push(['resume']),
      kill: () => pty.calls.push(['kill']),
    };
    ptys.push(pty);
    return pty;
  });
  const start = (id) => service.start({ id, workspace: os.tmpdir(), cols: 80, rows: 24 });
  return { service, events, ptys, start };
}

test('each terminal gets its own shell in the opened folder', () => {
  const { service, events, ptys, start } = setup();
  assert.equal(start('a').ok, true);
  assert.equal(start('b').ok, true);
  assert.equal(start('a').ok, false);
  assert.equal(ptys[0].options.cwd, os.tmpdir());
  service.write('b', 'ls\r');
  ptys[1].print('out');
  assert.deepEqual([ptys[0].calls, ptys[1].calls], [[], [['write', 'ls\r']]]);
  assert.deepEqual(events, [{ id: 'b', data: 'out' }]);
});

test('a flood is held back until the panel has drawn it', () => {
  const { service, ptys, start } = setup();
  start('a');
  const chunk = 'x'.repeat(200 * 1024);
  for (let count = 0; count < 4; count += 1) ptys[0].print(chunk);
  assert.deepEqual(ptys[0].calls, [['pause']]);
  service.acknowledge('a', 3 * chunk.length);
  assert.deepEqual(ptys[0].calls, [['pause']]);
  service.acknowledge('a', chunk.length);
  assert.deepEqual(ptys[0].calls, [['pause'], ['resume']]);
});

test('a closed terminal goes quiet, and an ended one can be started again', () => {
  const { service, events, ptys, start } = setup();
  start('a');
  service.kill('a');
  ptys[0].print('late');
  ptys[0].end({ exitCode: 1 });
  assert.deepEqual([ptys[0].calls, events], [[['kill']], []]);
  start('a');
  ptys[1].end({ exitCode: 3 });
  assert.deepEqual(events, [{ id: 'a', exitCode: 3 }]);
  assert.equal(start('a').ok, true);
  start('b');
  service.killAll();
  assert.deepEqual([ptys[2].calls, ptys[3].calls], [[['kill']], [['kill']]]);
});

test('sizes are made valid before they reach the pty', () => {
  const { service, ptys, start } = setup();
  start('a');
  service.resize('a', 0, Number.NaN);
  service.resize('a', 120.7, 40);
  service.resize('gone', 80, 24);
  assert.deepEqual(ptys[0].calls, [['resize', 2, 1], ['resize', 120, 40]]);
});

test('a folder that is gone and a shell that cannot start are explained', () => {
  const { service } = setup();
  assert.match(service.start({ id: 'a', workspace: path.join(os.tmpdir(), 'no-such-folder-1'), cols: 80, rows: 24 }).error, /no longer exists/);
  const failing = new TerminalService({ data() {}, exit() {} }, () => { throw new Error('posix_spawnp failed.'); });
  assert.match(failing.start({ id: 'a', workspace: os.tmpdir(), cols: 80, rows: 24 }).error, /posix_spawnp failed/);
});

test('the shell gets the user environment, a locale and none of the app switches', () => {
  const env = terminalEnv({ PATH: '/bin', ELECTRON_RUN_AS_NODE: '1', CORE_AI_ENGINE_PATH: '/x', EMPTY: undefined }, 'darwin');
  assert.deepEqual(env, { PATH: '/bin', TERM_PROGRAM: 'core-ai-desktop', COLORTERM: 'truecolor', LANG: 'en_US.UTF-8' });
  assert.equal(terminalEnv({ LC_CTYPE: 'zh_CN.UTF-8' }, 'darwin').LANG, undefined);
  assert.equal(terminalEnv({}, 'win32').LANG, undefined);
});

test('the user shell is a login shell, and a bad SHELL falls back', { skip: process.platform === 'win32' }, () => {
  assert.deepEqual(userShell('/', 'darwin', { SHELL: '/bin/sh' }), { file: '/bin/sh', args: ['-l'] });
  assert.notEqual(userShell('/', 'darwin', { SHELL: '/no/such/shell' }).file, '/no/such/shell');
  assert.notEqual(userShell('/', 'darwin', { SHELL: 'zsh' }).file, 'zsh');
});
