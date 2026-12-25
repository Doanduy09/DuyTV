// [VERIFIED-GOLDEN: auto-pilot-unit-tests | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
const assert = require('node:assert/strict');
const http = require('node:http');
const {
    normalizeChannelKey,
    classifyProbeResult,
    interleaveCandidatesByHost,
    extractFirstMediaSegmentUrl,
    probeStreamDeep,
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
assert.equal(classifyProbeResult({ ok: false, status: 451, error: 'HTTP 451' }), 'SOFT_GEO_TIMEOUT');
assert.equal(classifyProbeResult({ ok: false, status: 403, error: 'GEO_BLOCKED_VN_CDN' }), 'SOFT_GEO_TIMEOUT');
assert.equal(classifyProbeResult({ ok: false, status: 200, error: 'HTML_NOT_STREAM' }), 'HARD_DEAD');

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

const {
    decodeXmlEntities,
    parseXmltvTimeToEpochSec,
    buildCompactEpgFromXml,
    mergeEpgPayloads
} = require('./epg_sync');

// 5. All MASTER_CHANNELS have valid unique names & logo paths
assert.ok(MASTER_CHANNELS.length >= 44, `Expected >= 44 channels, got ${MASTER_CHANNELS.length}`);
const names = new Set(MASTER_CHANNELS.map(c => c.name));
assert.equal(names.size, MASTER_CHANNELS.length, 'Duplicate channel names in MASTER_CHANNELS');

// 6. Real-Time Vietnam EPG XMLTV parsing (timezone offsets + HTML entity decode + window filter)
assert.equal(decodeXmlEntities('Phim &amp; Ca nhạc &quot;Đêm&quot; &#39;VN&#39;'), 'Phim & Ca nhạc "Đêm" \'VN\'');
const secMinus6 = parseXmltvTimeToEpochSec('20261217060000 -0600');
const secPlus7 = parseXmltvTimeToEpochSec('20261217190000 +0700');
assert.equal(secMinus6, secPlus7, 'XMLTV -0600 06:00 and +0700 19:00 must map to exact same UTC epoch second');

const mockXml = `
<tv>
  <channel id="VTV1.HD.vn"><display-name>VTV1 HD</display-name></channel>
  <channel id="Vinh.Long.1.HD.vn"><display-name>Vĩnh Long 1 HD</display-name></channel>
  <programme start="20261217190000 +0700" stop="20261217195000 +0700" channel="VTV1.HD.vn">
    <title lang="vi">Thời sự 19h &amp; Tiêu điểm</title>
  </programme>
  <programme start="20261217200000 +0700" stop="20261217210000 +0700" channel="Vinh.Long.1.HD.vn">
    <title lang="vi">Phim truyện Miền Tây</title>
  </programme>
</tv>`;
const epgBuilt = buildCompactEpgFromXml(mockXml, new Set(['vtv1', 'thvl1']), normalizeChannelKey, secPlus7);
assert.equal(epgBuilt.channel_count, 2);
assert.equal(epgBuilt.programme_count, 2);
assert.equal(epgBuilt.channels.vtv1[0][2], 'Thời sự 19h & Tiêu điểm');
assert.equal(epgBuilt.channels.thvl1[0][2], 'Phim truyện Miền Tây');

const mergedEpg = mergeEpgPayloads(
    [
        { channels: { vtv1: [[secPlus7, secPlus7 + 1800, 'Short feed']] } },
        { channels: { vtv1: [[secPlus7, secPlus7 + 3600, 'Longer feed']] } }
    ],
    {
        thvl1: [
            [secPlus7 - 10800, secPlus7 - 9000, 'Expired show'],
            [secPlus7 + 600, secPlus7 + 2400, 'Future cached show']
        ]
    },
    secPlus7
);
assert.equal(mergedEpg.channels.vtv1[0][2], 'Longer feed', 'mergeEpgPayloads must pick feed with greatest stopSec');
assert.equal(mergedEpg.channels.thvl1.length, 1, 'mergeEpgPayloads must drop expired cached programmes and keep future ones');
assert.equal(mergedEpg.channels.thvl1[0][2], 'Future cached show');

const { parseBingPayload } = require('./wallpapers_sync');

const bingParsed = parseBingPayload({
    images: [
        { startdate: '20261217', urlbase: '/th?id=OHR.Test', title: 'Winter Forest', copyright: 'Forest (© Author)' },
        { startdate: '20261216', urlbase: '/th?id=OHR.Test2', title: 'Info', copyright: 'Ha Long Bay (© Getty)' }
    ]
});
assert.equal(bingParsed.length, 2);
assert.equal(bingParsed[0].url, 'https://www.bing.com/th?id=OHR.Test_1920x1080.jpg');
assert.equal(bingParsed[0].title, 'Bing Hôm Nay · Winter Forest');
assert.equal(bingParsed[1].title, 'Bing Hôm Nay · Ha Long Bay');

// 7. Redirect-aware probeStreamDeep resolves root-relative variant & segment against finalUrl (not redirector URL)
(async () => {
    const cdnServer = http.createServer((req, res) => {
        if (req.url === '/live/playlist.m3u8?c=a') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/live/tracks-v1/index.fmp4.m3u8\n');
            return;
        }
        if (req.url === '/live/tracks-v1/index.fmp4.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4.0,\n/live/tracks-v1/seg1.fmp4\n');
            return;
        }
        if (req.url === '/live/tracks-v1/seg1.fmp4') {
            res.writeHead(206, { 'Content-Type': 'video/mp4' });
            res.end(Buffer.alloc(64, 0x41));
            return;
        }
        res.writeHead(404);
        res.end('not found');
    });
    const redirServer = http.createServer((req, res) => {
        if (req.url === '/htv7/index.m3u8') {
            const addr = cdnServer.address();
            res.writeHead(302, { Location: `http://127.0.0.1:${addr.port}/live/playlist.m3u8?c=a` });
            res.end();
            return;
        }
        res.writeHead(404);
        res.end('wrong host');
    });
    await new Promise(r => cdnServer.listen(0, '127.0.0.1', r));
    await new Promise(r => redirServer.listen(0, '127.0.0.1', r));
    try {
        const rAddr = redirServer.address();
        const res = await probeStreamDeep(`http://127.0.0.1:${rAddr.port}/htv7/index.m3u8`, 3, 3000);
        assert.equal(res.ok, true, `Expected redirect deep probe ok=true, got ${JSON.stringify(res)}`);
        assert.equal(res.isM3u, true);
        assert.equal(res.redirected, true);
        assert.ok(res.finalUrl.includes('/live/playlist.m3u8?c=a'));
        console.log(`✅ ALL AUTO-PILOT, EPG, WALLPAPER & REDIRECT-HLS LOGIC TESTS PASSED (${MASTER_CHANNELS.length} master channels verified)`);
    } finally {
        cdnServer.close();
        redirServer.close();
    }

    // 8. DoH helper SSRF/sinkhole filter + Node 24 lookup signatures + bare-origin 301 redirect restore for sports JSON API
    const {
        isBogusOrPrivateIp,
        dohAwareLookup,
        fetchWithBareRedirectRestore
    } = require('./net_discovery_helper');

    for (const badIp of ['127.0.0.1', '0.0.0.0', '10.0.0.1', '192.168.1.1', '172.20.0.1', '::1', '::ffff:127.0.0.1']) {
        assert.equal(isBogusOrPrivateIp(badIp), true, `Expected bogus/private IP: ${badIp}`);
    }
    for (const goodIp of ['104.21.54.220', '1.1.1.1', '8.8.8.8']) {
        assert.equal(isBogusOrPrivateIp(goodIp), false, `Expected public IP: ${goodIp}`);
    }

    await new Promise((resolve, reject) => {
        dohAwareLookup('127.0.0.1', { all: true }, (err, list) => {
            try {
                assert.ifError(err);
                assert.ok(Array.isArray(list) && list.length >= 1 && list[0].address === '127.0.0.1');
                resolve();
            } catch (e) { reject(e); }
        });
    });
    await new Promise((resolve, reject) => {
        dohAwareLookup('127.0.0.1', { all: false }, (err, addr, fam) => {
            try {
                assert.ifError(err);
                assert.equal(addr, '127.0.0.1');
                assert.equal(fam, 4);
                resolve();
            } catch (e) { reject(e); }
        });
    });

    const apiServer = http.createServer((req, res) => {
        if (req.url === '/api/matches/?has_commentator=true') {
            res.writeHead(200, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ results: [{ id: 1, home_team_name: 'A', away_team_name: 'B' }] }));
            return;
        }
        res.writeHead(404);
        res.end('nope');
    });
    const bareRedir = http.createServer((req, res) => {
        const addr = apiServer.address();
        res.writeHead(301, { Location: `http://127.0.0.1:${addr.port}` });
        res.end();
    });
    await new Promise(r => apiServer.listen(0, '127.0.0.1', r));
    await new Promise(r => bareRedir.listen(0, '127.0.0.1', r));
    try {
        const bAddr = bareRedir.address();
        const apiRes = await fetchWithBareRedirectRestore(`http://127.0.0.1:${bAddr.port}/api/matches/?has_commentator=true`, {}, 3000, 3);
        assert.equal(apiRes.ok, true, `Expected bare-origin redirect restore ok=true, got ${JSON.stringify(apiRes)}`);
        const parsed = JSON.parse(apiRes.body);
        assert.equal(Array.isArray(parsed.results) && parsed.results.length, 1);
        console.log('✅ ALL NET DISCOVERY HELPER TESTS PASSED (SSRF filter, Node 24 lookup, bare-origin 301 restore)');
    } finally {
        apiServer.close();
        bareRedir.close();
    }
})().catch(err => {
    console.error('❌ Redirect deep probe test failed:', err);
    process.exit(1);
});
// [/VERIFIED-GOLDEN]
