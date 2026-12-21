/* Run (both modes, hit testing and page-wide):
 *   java -cp <production-and-tests-classpath> com.dot.videopocket.BrowserActionsTest --emit-script | node tests/page-player-fixture.test.js
 *   java -cp <production-and-tests-classpath> com.dot.videopocket.BrowserActionsTest --emit-page-script | node tests/page-player-fixture.test.js */
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync(0, 'utf8');

// Synthetic page shaped like a large tube-site mobile player: the <video> carries no src attribute in
// the HTML (the player script sets it at runtime), overlays cover it, and the page publishes its
// playback sources as var flashvars_<id> = {mediaDefinitions: [...]}. No real URLs or tokens.
const master = q => `https://media.example.com/hls/7011/${q}P_4000K_7011.mp4/master.m3u8?validfrom=1&validto=2&ipa=3&hdl=4&hash=${q}`;
const player = {height: 720, src: master(720)};
function element({height = 0, src = '', keys = null, rect = null, sources = []} = {}) {
  return {
    currentSrc: src,
    videoHeight: height,
    readyState: src ? 4 : 0,
    mediaKeys: keys,
    getAttribute: () => null,
    querySelectorAll: () => sources,
    getBoundingClientRect: () => rect || {width: 0, height: 0, top: 0, bottom: 0},
  };
}
const visible = {width: 360, height: 202, top: 120, bottom: 322};
const definitions = [
  {format: 'hls', quality: '1080', height: 1080, width: 1920, defaultQuality: false, videoUrl: master(1080), segmentFormats: {audio: 'ts_aac', video: 'mpeg2_ts'}},
  {format: 'hls', quality: '240', height: 240, width: 426, defaultQuality: false, videoUrl: master(240), segmentFormats: {audio: 'ts_aac', video: 'mpeg2_ts'}},
  {format: 'hls', quality: '480', height: 480, width: 852, defaultQuality: false, videoUrl: master(480), segmentFormats: {audio: 'ts_aac', video: 'mpeg2_ts'}},
  {format: 'hls', quality: '720', height: 720, width: 1280, defaultQuality: true, videoUrl: master(720), segmentFormats: {audio: 'ts_aac', video: 'mpeg2_ts'}},
  {format: 'mp4', quality: [], height: 1080, width: 1920, defaultQuality: false, remote: true, videoUrl: 'https://www.example.com/video/get_media?s=1&v=2&e=3&t=4'},
  {format: 'mp4', quality: '720', height: 720, width: 1280, defaultQuality: false, videoUrl: 'https://cdn.example.com/720p.mp4?validfrom=1&hash=y'},
  {format: 'mp4', quality: '360', height: 360, videoUrl: 'https://cdn.example.com/delivery'},
  {format: 'webm', quality: '720', height: 720, videoUrl: 'https://cdn.example.com/720.webm'},
  {format: 'hls', quality: 'hls', videoUrl: 'http://cdn.example.com/x.m3u8'},
  {format: 'hls', quality: 'hls', videoUrl: 'blob:https://www.example.com/1'},
  null,
];
function run({target, videos = [], flashvars = definitions, title = 'Example Video Title - Tube', meta = null, key = 'flashvars_804383550458605106'} = {}) {
  const window = {innerWidth: 360, innerHeight: 640};
  if (flashvars !== null) window[key] = {mediaDefinitions: flashvars, video_title: 'ignored'};
  const pageWide = !source.includes('elementFromPoint');
  const document = {
    title,
    elementFromPoint: () => { if (pageWide) throw new Error('page-wide script must not hit test'); return target; },
    querySelectorAll: () => videos,
    querySelector: sel => sel === 'meta[property="og:title"]' ? meta : null,
  };
  return JSON.parse(JSON.stringify(vm.runInNewContext(source, {URL, window, document})));
}
const overlay = {closest: () => null};
// A lazy player can expose an offline endpoint before it starts playback.
// It must win over the page's independent HLS and MP4 definitions in both modes.
const lazy = element({rect: visible});
lazy.getAttribute = key => key === 'data-offline-endpoint' ? '/api/offline/42' : null;
assert.deepEqual(run({target: overlay, videos: [lazy]}), {video: true, offline: '/api/offline/42'});
if (!pageWideRun()) {
  const small = element({rect:{left:0,right:200,width:200,height:100,top:140,bottom:240}});
  small.getAttribute=lazy.getAttribute;
  const other = element({src:master(720),rect:{left:0,right:360,width:360,height:200,top:300,bottom:500}});
  assert.deepEqual(run({target:overlay,videos:[other,small]}),{video:true,offline:'/api/offline/42'});
}
const file = {src:'https://cdn.example.com/video.webm',type:'video/webm',getAttribute:()=>null};
const childOnly = element({rect:visible,sources:[file]});
assert.equal(run({target:overlay,videos:[childOnly],flashvars:null}).sources[0].url,file.src);
const hls = 'application/vnd.apple.mpegurl';
const expected = [
  {url: master(720), mime: '', label: '720p', current: true},
  {url: master(1080), mime: hls, label: '1080p', current: false},
  {url: 'https://cdn.example.com/720p.mp4?validfrom=1&hash=y', mime: 'video/mp4', label: '720p', current: false},
  {url: master(480), mime: hls, label: '480p', current: false},
  {url: master(240), mime: hls, label: '240p', current: false},
];

// Long press on player chrome: the visible <video> is found by the fallback, sources are merged.
const playing = element({height: 720, src: master(720), rect: visible});
let result = run({target: overlay, videos: [playing]});
assert.equal(result.video, true);
assert.equal(result.title, 'Example Video Title - Tube');
assert.deepEqual(result.sources, expected);

// Press directly on the <video> element gives the same list.
const hit = {closest: sel => sel === 'video' ? playing : null};
assert.deepEqual(run({target: hit, videos: [playing]}).sources, expected);

// The definition list alone is enough when the player is not visible, e.g. before playback starts.
// Then the default quality is not de-duplicated against the playing source.
const declaredOnly = [expected[1], {url: master(720), mime: hls, label: '720p', current: true}, expected[2], expected[3], expected[4]];
result = run({target: overlay, videos: []});
assert.deepEqual(result.sources, declaredOnly);

// Nothing playable and nothing declared: no menu.
assert.equal(run({target: overlay, videos: [], flashvars: null}), null);
assert.equal(run({target: overlay, videos: [element()], flashvars: null}), null);

// Several visible videos: the largest one is the main player.
const small = element({height: 240, src: master(240), rect: {width: 160, height: 90, top: 0, bottom: 90}});
result = run({target: overlay, videos: [small, playing]});
assert.deepEqual(result.sources, expected);

// Protected playback never yields sources, even when the page declares them (press on the element or on chrome).
const locked = element({height: 720, src: master(720), keys: {}, rect: visible});
assert.deepEqual(run({target: {closest: sel => sel === 'video' ? locked : null}, videos: [locked]}), {video: true, protectedMedia: true, sources: []});
assert.deepEqual(run({target: overlay, videos: [locked]}), {video: true, protectedMedia: true, sources: []});

// The title prefers the Open Graph title; unusual global names and malformed entries are ignored.
assert.equal(run({target: overlay, meta: {content: 'OG Title'}}).title, 'OG Title');
assert.equal(run({target: overlay, title: '', meta: null}).title, '');
assert.deepEqual(run({target: overlay, flashvars: definitions, key: 'FLASHVARS_12'}).sources, declaredOnly);
assert.equal(run({target: overlay, flashvars: definitions, key: 'flashvars'}), null);
assert.equal(run({target: overlay, flashvars: definitions, key: 'flashvars_12x'}), null);
assert.equal(run({target: overlay, flashvars: {mediaDefinitions: definitions}}), null);
assert.deepEqual(run({target: overlay, flashvars: [{format: 'mp4', quality: '1080', height: 1080, videoUrl: 'https://cdn.example.com/a.mp4?x=1'}]}).sources,
  [{url: 'https://cdn.example.com/a.mp4?x=1', mime: 'video/mp4', label: '1080p', current: false}]);
// Page-wide mode (toolbar button) ignores the finger: every case above resolves to the same
// player fallback or definition list, so a press on the element equals a press anywhere.
if (pageWideRun()) {
  assert.deepEqual(run({target: hit, videos: [playing]}).sources, expected);
  assert.deepEqual(run({target: hit, videos: [locked]}), {video: true, protectedMedia: true, sources: []});
  console.log('page player definition fixture checks passed (page-wide mode)');
} else {
  console.log('13 page player definition fixture checks passed');
}
function pageWideRun() { return !source.includes('elementFromPoint'); }
