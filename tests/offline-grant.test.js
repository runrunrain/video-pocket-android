/* Receives the exact script emitted by BrowserActionsTest --emit-offline-script. */
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync(0, 'utf8');
const origin = 'https://example.org';
const grant = {url: '/offline/file?grant=fixture', mime: 'video/mp4', bytes: 1024, title: '样片'};
const response = (status, body, mime = 'application/json; charset=utf-8') => new Response(body, {status, headers: {'Content-Type': mime}});
function boot(reply, browserOrigin = origin, frame = false) {
  let handler;
  let fetches = 0;
  const window = {
    addEventListener: (name, fn) => { assert.equal(name, 'message'); handler = fn; },
    removeEventListener: (_, fn) => { if (handler === fn) handler = null; },
  };
  window.top = frame ? {} : window;
  const initial = vm.runInNewContext(source, {
    window, location: {origin: browserOrigin}, URL, TextDecoder, AbortController,
    setTimeout: () => 0, clearTimeout: () => {},
    fetch: async (url, opts) => {
      fetches++;
      assert.equal(url, origin + '/api/offline/42');
      assert.equal(opts.method, 'POST');
      assert.equal(opts.credentials, 'same-origin');
      assert.equal(opts.redirect, 'error');
      assert.equal(opts.cache, 'no-store');
      assert.equal(opts.headers.Accept, 'application/json');
      assert.equal(opts.body, undefined);
      return reply();
    },
  });
  const call = (event) => { if (handler) handler(event); };
  return {
    initial,
    fetches: () => fetches,
    wrongTicket: () => call({data: 'wrong', ports: [{postMessage: assert.fail, close: assert.fail}]}),
    request: () => new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('missing reply')), 2000);
      call({data: 'qa-ticket', ports: [{postMessage: (raw) => {
        clearTimeout(timer); resolve(JSON.parse(raw));
      }, close: () => {}}]});
    }),
  };
}
(async () => {
  const valid = boot(() => response(200, JSON.stringify(grant)));
  assert.equal(valid.initial, true);
  valid.wrongTicket(); assert.equal(valid.fetches(), 0);
  assert.deepEqual(await valid.request(), {status: 200, grant});
  assert.equal(valid.fetches(), 1);
  for (const status of [401,403,404,429]) {
    assert.deepEqual(await boot(() => response(status, 'not JSON or a grant')).request(), {status});
  }
  assert.deepEqual(await boot(() => response(200, 'invalid JSON')).request(), {status: 0});
  assert.deepEqual(await boot(() => response(200, '{}', 'text/html')).request(), {status: 0});
  assert.deepEqual(await boot(() => response(200, 'x'.repeat(12500))).request(), {status: 0});
  assert.deepEqual(await boot(() => Promise.reject(new Error('redirect blocked'))).request(), {status: 0});
  assert.equal(boot(() => assert.fail(), 'https://elsewhere.example').initial, false);
  assert.equal(boot(() => assert.fail(), origin, true).initial, false);
  console.log('12 first-party browser authorization checks passed');
})().catch(e => { console.error(e); process.exitCode = 1; });
