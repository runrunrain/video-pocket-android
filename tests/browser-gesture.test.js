/* Run: java -cp <production-and-tests-classpath> com.dot.videopocket.BrowserActionsTest --emit-script | node tests/browser-gesture.test.js */
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync(0, 'utf8');
const none = {closest: () => null};
const makeSource = (src, type, attrs = {}) => ({src, type, getAttribute: key => attrs[key] || null});
const primary = makeSource('https://cdn.example.org/asset?id=abc', 'video/mp4');
const alternative = makeSource('https://cdn.example.org/720.webp', 'video/webm', {'data-height': '720'});
const video = {
  getAttribute: () => null,
  currentSrc: primary.src,
  videoHeight: 1080,
  readyState: 2,
  mediaKeys: null,
  querySelectorAll: () => [alternative, primary],
};
function run(target, v = {width: 300, offsetLeft: 12, offsetTop: 17}, page = {}) {
  const context = {
    URL,
    window: {innerWidth: 300, innerHeight: 640, visualViewport: v, ...page.globals},
    document: {
      title: page.title || '',
      elementFromPoint: (x,y) => {
        assert.equal(x, v ? 87 : 75);
        assert.equal(y, v ? 167 : 150);
        return target;
      },
      querySelectorAll: () => page.videos || [],
      querySelector: () => null,
    },
  };
  return JSON.parse(JSON.stringify(vm.runInNewContext(source, context)));
}
const hitVideo = {closest: k => k === 'video' ? video : null};
assert.deepEqual(run(hitVideo), {video: true, title: '', sources: [
  {url: primary.src, mime: 'video/mp4', label: '1080p', current: true},
  {url: alternative.src, mime: 'video/webm', label: '720p', current: false},
]});
assert.equal(run(none), null);
assert.equal(run({closest: k => k.includes('input') ? {} : video}), null);
const link = {href: 'https://example.org/a.mp4', getAttribute: () => null, querySelectorAll: () => []};
assert.deepEqual(run({closest: k => k === 'a[href]' ? link : null}, null), {
  video: true, title: '', sources: [{url: link.href, mime: '', label: '', current: true}],
});
assert.deepEqual(run({closest: k => k.includes('data-video-id') ? {} : null}), {video: true, title: '', sources: []});
video.mediaKeys = {};
assert.deepEqual(run(hitVideo), {video: true, protectedMedia: true, sources: []});
const playlistLink = {
  href: 'https://example.org/public/stream',
  getAttribute: key => key === 'type' ? 'application/vnd.apple.mpegurl' : null,
  querySelectorAll: () => [],
};
assert.deepEqual(run({closest: k => k === 'a[href]' ? playlistLink : null}), {
  video: true, title: '', sources: [{url: playlistLink.href, mime: 'application/vnd.apple.mpegurl', label: '', current: true}],
});
const playlistSrc = makeSource('https://example.org/public/master.m3u8', 'application/x-mpegurl');
video.mediaKeys = null;
video.currentSrc = 'blob:https://example.org/playback';
video.querySelectorAll = () => [playlistSrc];
assert.deepEqual(run(hitVideo).sources.map(s => s.url), [video.currentSrc, playlistSrc.src]);
video.getAttribute = k => k === 'data-offline-endpoint' ? '/api/offline/42' : null;
assert.deepEqual(run(hitVideo), {video: true, offline: '/api/offline/42'});
video.getAttribute = k => k === 'data-offline-endpoint' ? '' : null;
assert.deepEqual(run(hitVideo), {video: true, offline: ''});
video.mediaKeys = {};
assert.deepEqual(run(hitVideo), {video: true, protectedMedia: true, sources: []});
console.log('11 actual browser long-press DOM fixture checks passed');
