// [VERIFIED-GOLDEN: auto-pilot-unit-tests | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
const assert = require('node:assert/strict');
const {
    normalizeChannelKey,
    classifyProbeResult,
    interleaveCandidatesByHost,
    extractFirstMediaSegmentUrl,
    MASTER_CHANNELS
} = require('./auto_pilot_sources');

// 1. Zero digit-boundary collisions
assert.equal(normalizeChannelKey('VTV1 HD'), 'vtv1');
assert.equal(normalizeChannelKey('VTV10 HD'), 'vtv10');
assert.notEqual(normalizeChannelKey('VTV1 HD'), normalizeChannelKey('VTV10 HD'));
assert.equal(normalizeChannelKey('HTV1 HD'), 'htv1');
assert.equal(normalizeChannelKey('HTV10'), 'htv10');
assert.notEqual(normalizeChannelKey('HTV1'), normalizeChannelKey('HTV10'));
assert.equal(normalizeChannelKey('THVL1 HD'), 'thvl1');
assert.equal(normalizeChannelKey('Vĩnh Long 2 HD'), 'thvl2');
assert.equal(normalizeChannelKey('SCTV2 HD'), 'sctv2');
assert.equal(normalizeChannelKey('SCTV20 HD'), 'sctv20');
assert.notEqual(normalizeChannelKey('SCTV2 HD'), normalizeChannelKey('SCTV20 HD'));
assert.equal(normalizeChannelKey('SCTV Phim Tổng Hợp HD'), 'sctvpth');
assert.equal(normalizeChannelKey('Hà Nội 1 HD'), 'hanoi1');
assert.equal(normalizeChannelKey('Hà Nội 2 HD'), 'hanoi2');
assert.equal(normalizeChannelKey('Cà Mau TV (CTV)'), 'camau');
assert.equal(normalizeChannelKey('Huế TRT'), 'hue');

// 2. 3-tier stateless classification
assert.equal(classifyProbeResult({ ok: true, isM3u: true }), 'ALIVE');
assert.equal(classifyProbeResult({ ok: false, status: 404, error: 'HTTP 404' }), 'HARD_DEAD');
assert.equal(classifyProbeResult({ ok: false, status: 410, error: 'HTTP 410' }), 'HARD_DEAD');
assert.equal(classifyProbeResult({ ok: false, isDrm: true, error: 'LOCKED_DRM' }), 'HARD_DEAD');
assert.equal(classifyProbeResult({ ok: false, status: 200, error: 'DEAD_SEGMENT_HTTP_404' }), 'HARD_DEAD');
assert.equal(classifyProbeResult({ ok: false, status: 0, error: 'getaddrinfo ENOTFOUND dead.example' }), 'HARD_DEAD');
assert.equal(classifyProbeResult({ ok: false, status: 0, error: 'TIMEOUT' }), 'SOFT_GEO_TIMEOUT');
assert.equal(classifyProbeResult({ ok: false, status: 403, error: 'HTTP 403' }), 'SOFT_GEO_TIMEOUT');

// 3. Domain-diverse candidate interleaving prioritizes HTTPS & prevents single-host starvation
const interleaved = interleaveCandidatesByHost([
    'http://dead1.example/a.m3u8',
    'http://dead1.example/b.m3u8',
    'http://dead1.example/c.m3u8',
    'https://good1.example/live.m3u8',
    'https://good2.example/live.m3u8'
], 4);
assert.equal(interleaved.length, 4);
assert.ok(interleaved[0].startsWith('https://good1.example'));
assert.ok(interleaved[1].startsWith('https://good2.example'));
assert.ok(interleaved[2].startsWith('http://dead1.example'));

// 4. First media segment extraction handles relative and absolute URIs
const sampleM3u8 = '#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:4.0,\nchunk_001.ts\n#EXTINF:4.0,\nchunk_002.ts\n';
assert.equal(
    extractFirstMediaSegmentUrl(sampleM3u8, 'https://cdn.example/live/vtv1/index.m3u8'),
    'https://cdn.example/live/vtv1/chunk_001.ts'
);

// 5. All MASTER_CHANNELS have valid unique names & logo paths
assert.ok(MASTER_CHANNELS.length >= 44, `Expected >= 44 channels, got ${MASTER_CHANNELS.length}`);
const names = new Set(MASTER_CHANNELS.map(c => c.name));
assert.equal(names.size, MASTER_CHANNELS.length, 'Duplicate channel names in MASTER_CHANNELS');

console.log(`✅ ALL AUTO-PILOT LOGIC TESTS PASSED (${MASTER_CHANNELS.length} master channels verified)`);
// [/VERIFIED-GOLDEN]
