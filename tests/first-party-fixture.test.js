/* Hermetic, localhost-only reference backend test. Run: node tests/first-party-fixture.test.js */
'use strict';
const assert = require('node:assert/strict');
const { randomBytes } = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');

const media = fs.readFileSync(path.resolve(__dirname, '../app/src/main/assets/sample-360p.mp4'));
const issuePath = '/api/videos/demo/offline';
const filePath = '/offline/videos/demo';
const ttlMs = 60_000;
let clock = 10_000;
let origin;
const sessions = new Map([['fixture-viewer', 'viewer'], ['fixture-denied', 'denied']]);
const entitled = new Set(['viewer']);
const grants = new Map();

function respond(res, status, body = '', headers = {}) {
  res.writeHead(status, { 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer', ...headers });
  res.end(body);
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, origin);
  if (req.method === 'POST' && url.pathname === issuePath && !url.search) {
    if (req.headers.origin !== origin ||
        (req.headers['sec-fetch-site'] && req.headers['sec-fetch-site'] !== 'same-origin')) {
      return respond(res, 403);
    }
    const cookie = /(?:^|;\s*)sid=([^;]+)/.exec(req.headers.cookie || '');
    const user = cookie && sessions.get(cookie[1]);
    if (!user) return respond(res, 401);
    if (!entitled.has(user)) return respond(res, 403);
    const token = randomBytes(32).toString('hex');
    grants.set(token, { user, path: filePath, expiresAt: clock + ttlMs });
    return respond(res, 200, JSON.stringify({
      url: filePath + '?grant=' + token,
      mime: 'video/mp4', bytes: media.length, title: 'Authorized sample',
    }), { 'Content-Type': 'application/json' });
  }
  if (req.method === 'GET' && url.pathname.startsWith('/offline/videos/')) {
    const token = url.searchParams.get('grant');
    const grant = grants.get(token);
    if (!grant || grant.path !== url.pathname) return respond(res, 404);
    if (grant.expiresAt <= clock || !entitled.has(grant.user)) {
      grants.delete(token);
      return respond(res, 403);
    }
    // Fixture consumes once before delivering bytes. Production must make this atomic.
    grants.delete(token);
    return respond(res, 200, media, {
      'Content-Type': 'video/mp4', 'Content-Length': media.length,
      'X-Content-Type-Options': 'nosniff',
    });
  }
  return respond(res, 404);
});

async function run() {
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  origin = 'http://127.0.0.1:' + server.address().port;
  const post = (session, pageOrigin = origin, site = 'same-origin') => fetch(origin + issuePath, {
    method: 'POST', redirect: 'error',
    headers: {
      'Accept': 'application/json', 'Origin': pageOrigin, 'Sec-Fetch-Site': site,
      ...(session ? { 'Cookie': 'sid=' + session } : {}),
    },
  });
  const get = (relative) => fetch(new URL(relative, origin), { redirect: 'error' });
  async function issued() {
    const response = await post('fixture-viewer');
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('cache-control'), 'no-store');
    assert.equal(response.headers.get('content-type'), 'application/json');
    const ticket = await response.json();
    assert.equal(new URL(ticket.url, origin).origin, origin);
    assert.equal(ticket.mime, 'video/mp4');
    assert.equal(ticket.bytes, media.length);
    return ticket.url;
  }
  try {
    assert.equal((await post()).status, 401);
    assert.equal((await post('nonexistent-session')).status, 401);
    assert.equal((await post('fixture-denied')).status, 403);
    assert.equal((await post('fixture-viewer', 'https://wrong-origin.invalid')).status, 403);
    assert.equal((await post('fixture-viewer', origin, 'cross-site')).status, 403);
    assert.equal((await get(filePath)).status, 404);
    assert.equal((await get(issuePath)).status, 404);

    const first = await issued();
    assert.equal((await get(first.replace('/offline/videos/demo', '/offline/videos/other'))).status, 404);
    const downloaded = await get(first); // No Cookie headers on the native download path.
    assert.equal(downloaded.status, 200);
    assert.equal(downloaded.headers.get('content-type'), 'video/mp4');
    assert.equal(downloaded.headers.get('content-length'), String(media.length));
    assert.deepEqual(Buffer.from(await downloaded.arrayBuffer()), media);
    assert.equal((await get(first)).status, 404);

    const expiring = await issued();
    clock += ttlMs;
    assert.equal((await get(expiring)).status, 403);

    const revoked = await issued();
    entitled.delete('viewer');
    assert.equal((await get(revoked)).status, 403);
    console.log('First-party offline HTTP fixture passed: login, entitlement, CSRF, same-origin ticket, '
      + 'byte-exact MP4 without cookies, path binding, replay, expiration, and revocation');
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
}

run().catch((error) => { console.error(error); process.exitCode = 1; });
