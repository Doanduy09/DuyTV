// [VERIFIED-GOLDEN: auto-pilot-unit-tests | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
process.env.DUYTV_ALLOW_LOCALHOST_PROBE = '1';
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

// --- Post-GOLDEN acceptance tests (2026-12-29): foreign contamination, strict VN geo boundary, child 5xx & multi-variant probe ---
const {
    isRejectedForChannel,
    isVnGeoCdnHost
} = require('./auto_pilot_sources');

// A. Channel-key tightening: bare TRT / TRT World must never map to Hue
assert.notEqual(normalizeChannelKey('TRT'), 'hue');
assert.notEqual(normalizeChannelKey('TRT World HD'), 'hue');
assert.equal(normalizeChannelKey('Huế TRT'), 'hue');
assert.equal(normalizeChannelKey('Huế TV - TRT Online'), 'hue');

// B. Exact hostname & channel-identity rejection (preserving shared Amagi CDN for non-Fox streams)
assert.equal(isRejectedForChannel('antv', 'https://fox-foxnewsnow-samsungus.amagi.tv/playlist.m3u8'), true);
assert.equal(isRejectedForChannel('antv', 'https://stream.carubantv.id/hls/1/stream.m3u8'), true);
assert.equal(isRejectedForChannel('hue', 'https://av.hellasnet.tv/rst/trt/index.m3u8'), true);
assert.equal(isRejectedForChannel('hue', 'https://tv-trtworld.medya.trt.com.tr/master_1080.m3u8'), true);
assert.equal(isRejectedForChannel('htv7', 'https://dethich.pw/htv7/index.m3u8'), true);
assert.equal(isRejectedForChannel('sctv2', 'https://bugsfreeweb.github.io/LiveTVCollector/sctv2.m3u8'), true);
assert.equal(isRejectedForChannel('antv', 'https://liveh12.vtvprime.vn/hls/ANNINHTV/index.m3u8'), false);
assert.equal(isRejectedForChannel('vtv1', 'https://generic-partner.amagi.tv/playlist.m3u8'), false);

// C. Strict VN geo CDN domain boundary (anti-spoof fakehuetv.com.vn)
assert.equal(isVnGeoCdnHost('https://live.huetv.com.vn/TRT-Online/playlist.m3u8'), true);
assert.equal(isVnGeoCdnHost('https://huetv.com.vn/TRT-Online/playlist.m3u8'), true);
assert.equal(isVnGeoCdnHost('https://fakehuetv.com.vn/playlist.m3u8'), false);
assert.equal(isVnGeoCdnHost('https://live-hq.evgcdn.net/live/test/chunklist.m3u8'), false);

// D. Child HTTP 500 never passes as ALIVE; multi-variant master recovers when 2nd variant is healthy
(async () => {
    const srv = http.createServer((req, res) => {
        if (req.url === '/master_500.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/bad_500.m3u8\n');
            return;
        }
        if (req.url === '/master_mixed.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/bad_500.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\n/good_var.m3u8\n');
            return;
        }
        if (req.url === '/master_seg500.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/child_seg500.m3u8\n');
            return;
        }
        if (req.url === '/master_seg500_recover.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/child_seg500.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\n/good_var.m3u8\n');
            return;
        }
        if (req.url === '/master_seg_timeout.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/child_seg_timeout.m3u8\n');
            return;
        }
        if (req.url === '/bad_500.m3u8') {
            res.writeHead(500, { 'Content-Type': 'text/plain' });
            res.end('Internal Error');
            return;
        }
        if (req.url === '/child_seg500.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4.0,\n/seg_500.ts\n');
            return;
        }
        if (req.url === '/child_seg_timeout.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4.0,\n/seg_slow.ts\n');
            return;
        }
        if (req.url === '/seg_500.ts') {
            res.writeHead(500, { 'Content-Type': 'text/plain' });
            res.end('Segment Error');
            return;
        }
        if (req.url === '/child_seg500_html.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4.0,\n/seg_500_html.ts\n');
            return;
        }
        if (req.url === '/seg_500_html.ts') {
            res.writeHead(500, { 'Content-Type': 'text/html' });
            res.end('<html>500 Internal Server Error</html>');
            return;
        }
        if (req.url === '/child_seg200_html.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4.0,\n/seg_200_html.ts\n');
            return;
        }
        if (req.url === '/seg_200_html.ts') {
            res.writeHead(200, { 'Content-Type': 'text/html' });
            res.end('<html>ISP Block Page</html>');
            return;
        }
        if (req.url === '/seg_slow.ts') {
            // Intentionally never respond quickly to verify deadline timeout
            const timer = setTimeout(() => {
                try { res.writeHead(200); res.end('late'); } catch {}
            }, 5000);
            req.on('close', () => clearTimeout(timer));
            return;
        }
        if (req.url === '/good_var.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4.0,\n/seg_ok.ts\n');
            return;
        }
        if (req.url === '/seg_ok.ts') {
            res.writeHead(206, { 'Content-Type': 'video/mp2t' });
            res.end(Buffer.alloc(64, 0x47));
            return;
        }
        res.writeHead(404);
        res.end('not found');
    });
    await new Promise(r => srv.listen(0, '127.0.0.1', r));
    try {
        const port = srv.address().port;
        const r500 = await probeStreamDeep(`http://127.0.0.1:${port}/master_500.m3u8`, 2, 2500);
        assert.equal(r500.ok, false, `Expected HTTP 500 child master ok=false, got ${JSON.stringify(r500)}`);
        assert.equal(classifyProbeResult(r500), 'SOFT_GEO_TIMEOUT');

        const rMixed = await probeStreamDeep(`http://127.0.0.1:${port}/master_mixed.m3u8`, 2, 2500);
        assert.equal(rMixed.ok, true, `Expected mixed multi-variant master ok=true, got ${JSON.stringify(rMixed)}`);
        assert.equal(classifyProbeResult(rMixed), 'ALIVE');

        const rSeg500 = await probeStreamDeep(`http://127.0.0.1:${port}/master_seg500.m3u8`, 2, 2000);
        assert.equal(rSeg500.ok, false, `Expected master->child->seg500 ok=false, got ${JSON.stringify(rSeg500)}`);
        assert.equal(classifyProbeResult(rSeg500), 'SOFT_GEO_TIMEOUT');

        const rDirectSeg500 = await probeStreamDeep(`http://127.0.0.1:${port}/child_seg500.m3u8`, 2, 2000);
        assert.equal(rDirectSeg500.ok, false, `Expected direct media seg500 ok=false, got ${JSON.stringify(rDirectSeg500)}`);
        assert.equal(classifyProbeResult(rDirectSeg500), 'SOFT_GEO_TIMEOUT');

        const rSeg500Html = await probeStreamDeep(`http://127.0.0.1:${port}/child_seg500_html.m3u8`, 2, 2000);
        assert.equal(rSeg500Html.ok, false, `Expected seg500 HTML ok=false, got ${JSON.stringify(rSeg500Html)}`);
        assert.equal(classifyProbeResult(rSeg500Html), 'SOFT_GEO_TIMEOUT');

        const rSeg200Html = await probeStreamDeep(`http://127.0.0.1:${port}/child_seg200_html.m3u8`, 2, 2000);
        assert.equal(rSeg200Html.ok, false, `Expected seg200 HTML ok=false, got ${JSON.stringify(rSeg200Html)}`);
        assert.equal(classifyProbeResult(rSeg200Html), 'HARD_DEAD');

        const rSegRecover = await probeStreamDeep(`http://127.0.0.1:${port}/master_seg500_recover.m3u8`, 2, 2000);
        assert.equal(rSegRecover.ok, true, `Expected seg500 + healthy 2nd variant ok=true, got ${JSON.stringify(rSegRecover)}`);
        assert.equal(classifyProbeResult(rSegRecover), 'ALIVE');

        const t0 = Date.now();
        const rSegTimeout = await probeStreamDeep(`http://127.0.0.1:${port}/master_seg_timeout.m3u8`, 2, 400);
        const elapsed = Date.now() - t0;
        assert.equal(rSegTimeout.ok, false, `Expected seg timeout ok=false, got ${JSON.stringify(rSegTimeout)}`);
        assert.equal(classifyProbeResult(rSegTimeout), 'SOFT_GEO_TIMEOUT');
        assert.ok(elapsed < 2800, `Expected bounded deadline (<2800ms), got ${elapsed}ms`);

        console.log('✅ ALL 2026-12-29 ACCEPTANCE TESTS PASSED (anti-contamination, strict VN geo, child/seg 500, timeout deadline, multi-variant)');
    } finally {
        srv.close();
    }
})().catch(err => {
    console.error('❌ 2026-12-29 acceptance test failed:', err);
    process.exit(1);
});

// --- v2.16.58 tests: RFC 8216 live-edge segment probing & pure selectChannelStreams 6-case matrix ---
const {
    extractLiveProbeSegmentUrls,
    selectChannelStreams
} = require('./auto_pilot_sources');

// 1. Unit tests for extractLiveProbeSegmentUrls
const vodPlaylist = [
    '#EXTM3U',
    '#EXT-X-TARGETDURATION:6',
    '#EXTINF:6,', 'seg0.ts',
    '#EXTINF:6,', 'seg1.ts',
    '#EXTINF:6,', 'seg2.ts',
    '#EXTINF:6,', 'seg3.ts',
    '#EXTINF:6,', 'seg4.ts',
    '#EXT-X-ENDLIST'
].join('\n');
assert.deepEqual(
    extractLiveProbeSegmentUrls(vodPlaylist, 'https://cdn.example/hls/vod.m3u8'),
    ['https://cdn.example/hls/seg0.ts']
);

const live5Playlist = [
    '#EXTM3U',
    '#EXT-X-TARGETDURATION:6',
    '#EXTINF:6,', 'seg0.ts',
    '#EXTINF:6,', 'seg1.ts',
    '#EXTINF:6,', 'seg2.ts',
    '#EXTINF:6,', 'seg3.ts',
    '#EXTINF:6,', 'seg4.ts'
].join('\n');
assert.deepEqual(
    extractLiveProbeSegmentUrls(live5Playlist, 'https://cdn.example/hls/live.m3u8'),
    ['https://cdn.example/hls/seg2.ts', 'https://cdn.example/hls/seg4.ts']
);

const live1Playlist = [
    '#EXTM3U',
    '#EXTINF:6,', 'only.ts'
].join('\n');
assert.deepEqual(
    extractLiveProbeSegmentUrls(live1Playlist, 'https://cdn.example/hls/live1.m3u8'),
    ['https://cdn.example/hls/only.ts']
);

// 2. Pure selectChannelStreams 6-case matrix
// Case 1: 2 ALIVE + 1 trusted soft-geo -> backupUrls = [alive2, soft1]
{
    const res = selectChannelStreams({
        uniqueAlive: [
            { url: 'https://a1.example/1.m3u8', latency: 100, isCommunity: false },
            { url: 'https://a2.example/2.m3u8', latency: 150, isCommunity: false }
        ],
        softGeoUrls: ['https://s1.example/s1.m3u8'],
        hardDeadUrls: new Set(),
        masterStreams: ['https://a1.example/1.m3u8', 'https://a2.example/2.m3u8', 'https://s1.example/s1.m3u8'],
        prevRec: null
    });
    assert.equal(res.mode, 'ALIVE');
    assert.equal(res.streamUrl, 'https://a1.example/1.m3u8');
    assert.deepEqual(res.backupUrls, ['https://a2.example/2.m3u8', 'https://s1.example/s1.m3u8']);
}
// Case 2: 3 ALIVE + 2 trusted soft-geo -> backupUrls capped at 2 ([alive2, alive3])
{
    const res = selectChannelStreams({
        uniqueAlive: [
            { url: 'https://a1.example/1.m3u8', latency: 100, isCommunity: false },
            { url: 'https://a2.example/2.m3u8', latency: 120, isCommunity: false },
            { url: 'https://a3.example/3.m3u8', latency: 140, isCommunity: false }
        ],
        softGeoUrls: ['https://s1.example/s1.m3u8', 'https://s2.example/s2.m3u8'],
        hardDeadUrls: new Set(),
        masterStreams: ['https://s1.example/s1.m3u8', 'https://s2.example/s2.m3u8'],
        prevRec: null
    });
    assert.deepEqual(res.backupUrls, ['https://a2.example/2.m3u8', 'https://a3.example/3.m3u8']);
}
// Case 3: 0 ALIVE + 3 trusted soft-geo -> GEO_PRESERVED primary soft1, backups [soft2, soft3]
{
    const res = selectChannelStreams({
        uniqueAlive: [],
        softGeoUrls: ['https://s1.example/s1.m3u8', 'https://s2.example/s2.m3u8', 'https://s3.example/s3.m3u8'],
        hardDeadUrls: new Set(),
        masterStreams: ['https://s1.example/s1.m3u8', 'https://s2.example/s2.m3u8'],
        prevRec: { primary: 'https://s1.example/s1.m3u8', backups: ['https://s3.example/s3.m3u8'] }
    });
    assert.equal(res.mode, 'GEO_PRESERVED');
    assert.equal(res.streamUrl, 'https://s1.example/s1.m3u8');
    assert.deepEqual(res.backupUrls, ['https://s2.example/s2.m3u8', 'https://s3.example/s3.m3u8']);
}
// Case 4: 0 ALIVE + 1 trusted soft-geo + 1 HARD_DEAD -> HARD_DEAD excluded
{
    const res = selectChannelStreams({
        uniqueAlive: [],
        softGeoUrls: ['https://s1.example/s1.m3u8', 'https://dead.example/d.m3u8'],
        hardDeadUrls: new Set(['https://dead.example/d.m3u8']),
        masterStreams: ['https://s1.example/s1.m3u8', 'https://dead.example/d.m3u8'],
        prevRec: null
    });
    assert.equal(res.mode, 'GEO_PRESERVED');
    assert.equal(res.streamUrl, 'https://s1.example/s1.m3u8');
    assert.deepEqual(res.backupUrls, []);
}
// Case 5: 0 ALIVE + 1 untrusted soft-geo -> null
{
    const res = selectChannelStreams({
        uniqueAlive: [],
        softGeoUrls: ['https://untrusted.example/u.m3u8'],
        hardDeadUrls: new Set(),
        masterStreams: ['https://official.example/o.m3u8'],
        prevRec: null
    });
    assert.equal(res, null);
}
// Case 6: Canonical http:// vs https:// dedup against uniqueAlive and hardDeadUrls
{
    const res = selectChannelStreams({
        uniqueAlive: [
            { url: 'https://dup.example/live.m3u8', latency: 100, isCommunity: false }
        ],
        softGeoUrls: [
            'http://dup.example/live.m3u8',
            'http://dead-canon.example/live.m3u8',
            'https://keep.example/live.m3u8'
        ],
        hardDeadUrls: new Set(['https://dead-canon.example/live.m3u8']),
        masterStreams: [
            'http://dup.example/live.m3u8',
            'http://dead-canon.example/live.m3u8',
            'https://keep.example/live.m3u8'
        ],
        prevRec: null
    });
    assert.equal(res.streamUrl, 'https://dup.example/live.m3u8');
    assert.deepEqual(res.backupUrls, ['https://keep.example/live.m3u8']);
}
// Case 7 (Codex Step-4 regression): prevRec.primary keeps priority over master stream when all soft-geo
{
    const res = selectChannelStreams({
        uniqueAlive: [],
        softGeoUrls: ['https://master.example/live.m3u8', 'https://prev.example/live.m3u8'],
        hardDeadUrls: new Set(),
        masterStreams: ['https://master.example/live.m3u8'],
        prevRec: { primary: 'https://prev.example/live.m3u8', backups: [] }
    });
    assert.equal(res.mode, 'GEO_PRESERVED');
    assert.equal(res.streamUrl, 'https://prev.example/live.m3u8');
    assert.deepEqual(res.backupUrls, ['https://master.example/live.m3u8']);
}
// Case 8 (Codex Step-4 regression): #EXT-X-GAP segments skipped when selecting playable probe segment
{
    const gapPlaylist = [
        '#EXTM3U',
        '#EXTINF:4,', '#EXT-X-GAP', 'gap.ts',
        '#EXTINF:4,', 'good.ts',
        '#EXT-X-ENDLIST'
    ].join('\n');
    assert.deepEqual(
        extractLiveProbeSegmentUrls(gapPlaylist, 'https://cdn.example/hls/live.m3u8'),
        ['https://cdn.example/hls/good.ts']
    );
}

// 3. Loopback HTTP tests for RFC 8216 Live-edge recovery, VOD strictness & malformed empty #EXTINF
(async () => {
    const http = require('http');
    const srv = http.createServer((req, res) => {
        if (req.url === '/live_recover.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:6,\n/l_0.ts\n#EXTINF:6,\n/l_1.ts\n#EXTINF:6,\n/l_2_404.ts\n#EXTINF:6,\n/l_3.ts\n#EXTINF:6,\n/l_4_ok.ts\n');
            return;
        }
        if (req.url === '/live_all404.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:6,\n/l_0.ts\n#EXTINF:6,\n/l_1.ts\n#EXTINF:6,\n/l_2_404.ts\n#EXTINF:6,\n/l_3.ts\n#EXTINF:6,\n/l_4_404.ts\n');
            return;
        }
        if (req.url === '/vod_seg0_404.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:6,\n/v_0_404.ts\n#EXTINF:6,\n/v_1.ts\n#EXTINF:6,\n/v_2.ts\n#EXTINF:6,\n/v_3.ts\n#EXTINF:6,\n/l_4_ok.ts\n#EXT-X-ENDLIST\n');
            return;
        }
        if (req.url === '/malformed_extinf.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXTINF:4,\n#EXT-X-ENDLIST\n');
            return;
        }
        if (req.url === '/master_malformed_child.m3u8') {
            res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl' });
            res.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/malformed_extinf.m3u8\n');
            return;
        }
        if (req.url === '/l_4_ok.ts') {
            res.writeHead(206, { 'Content-Type': 'video/mp2t' });
            res.end(Buffer.alloc(64, 0x47));
            return;
        }
        res.writeHead(404);
        res.end('gone');
    });
    await new Promise(r => srv.listen(0, '127.0.0.1', r));
    try {
        const port = srv.address().port;
        const rRecover = await probeStreamDeep(`http://127.0.0.1:${port}/live_recover.m3u8`, 2, 2000);
        assert.equal(rRecover.ok, true, `Expected live seg2=404 -> seg4=206 ALIVE, got ${JSON.stringify(rRecover)}`);
        assert.equal(classifyProbeResult(rRecover), 'ALIVE');

        const rAll404 = await probeStreamDeep(`http://127.0.0.1:${port}/live_all404.m3u8`, 2, 2000);
        assert.equal(rAll404.ok, false, `Expected live seg2=404 & seg4=404 HARD_DEAD, got ${JSON.stringify(rAll404)}`);
        assert.equal(classifyProbeResult(rAll404), 'HARD_DEAD');

        const rVod404 = await probeStreamDeep(`http://127.0.0.1:${port}/vod_seg0_404.m3u8`, 2, 2000);
        assert.equal(rVod404.ok, false, `Expected VOD seg0=404 HARD_DEAD without live-edge fallback, got ${JSON.stringify(rVod404)}`);
        assert.equal(classifyProbeResult(rVod404), 'HARD_DEAD');

        const rMalformedDirect = await probeStreamDeep(`http://127.0.0.1:${port}/malformed_extinf.m3u8`, 2, 2000);
        assert.equal(rMalformedDirect.ok, false, `Expected malformed direct #EXTINF without URI ok=false, got ${JSON.stringify(rMalformedDirect)}`);
        assert.equal(classifyProbeResult(rMalformedDirect), 'HARD_DEAD');

        const rMalformedChild = await probeStreamDeep(`http://127.0.0.1:${port}/master_malformed_child.m3u8`, 2, 2000);
        assert.equal(rMalformedChild.ok, false, `Expected malformed child #EXTINF without URI ok=false, got ${JSON.stringify(rMalformedChild)}`);
        assert.equal(classifyProbeResult(rMalformedChild), 'HARD_DEAD');

        console.log('✅ ALL v2.16.58 TESTS PASSED (RFC 8216 live-edge probe, VOD strictness, GAP skip, malformed #EXTINF, prevRec.primary priority)');
    } finally {
        srv.close();
    }

    // 8. Part A Real-Time Self-Healing & Multi-Backup Tests (A01-A18)
    const {
        selectChannelStreamsExpanded,
        isPublicStreamUrl,
        isSensitiveStreamUrl,
        buildNextDeadStreams,
        computeSemanticSnapshot,
        sha256Text
    } = require('./auto_pilot_sources');

    // A01 + A02: 7 alive URLs across multiple CDNs -> max 5 (1 primary + 4 backups), independent CDNs prioritized ahead of same-origin renditions
    const sel7 = selectChannelStreamsExpanded({
        uniqueAlive: [
            { url: 'https://cdn-a.example/master.m3u8', latency: 80, isCommunity: false },
            { url: 'https://cdn-a.example/720p.m3u8', latency: 75, isCommunity: false },
            { url: 'https://cdn-a.example/480p.m3u8', latency: 70, isCommunity: false },
            { url: 'https://cdn-b.example/live.m3u8', latency: 120, isCommunity: true },
            { url: 'https://cdn-c.example/live.m3u8', latency: 130, isCommunity: true },
            { url: 'https://cdn-d.example/live.m3u8', latency: 140, isCommunity: true },
            { url: 'https://cdn-e.example/live.m3u8', latency: 150, isCommunity: true }
        ],
        maxBackups: 4
    });
    assert.equal(sel7.backupUrls.length, 4, 'Must cap backups at 4 (5 total)');
    assert.equal(sel7.streamUrl, 'https://cdn-a.example/master.m3u8');
    assert.deepEqual(sel7.backupUrls, [
        'https://cdn-b.example/live.m3u8',
        'https://cdn-c.example/live.m3u8',
        'https://cdn-d.example/live.m3u8',
        'https://cdn-e.example/live.m3u8'
    ], 'Independent CDNs must rank ahead of same-origin sub-renditions');

    // A12: Zero-churn stability — keeps prevRec.primary & backup order even when latency fluctuates
    const selStable = selectChannelStreamsExpanded({
        uniqueAlive: [
            { url: 'https://cdn-b.example/live.m3u8', latency: 40, isCommunity: false },
            { url: 'https://cdn-a.example/live.m3u8', latency: 190, isCommunity: false },
            { url: 'https://cdn-c.example/live.m3u8', latency: 60, isCommunity: true }
        ],
        prevRec: { primary: 'https://cdn-a.example/live.m3u8', backups: ['https://cdn-c.example/live.m3u8', 'https://cdn-b.example/live.m3u8'] },
        maxBackups: 4
    });
    assert.equal(selStable.streamUrl, 'https://cdn-a.example/live.m3u8');
    assert.deepEqual(selStable.backupUrls, ['https://cdn-c.example/live.m3u8', 'https://cdn-b.example/live.m3u8']);

    // A03 + A04 + A05 + A06 + A16: Geo-aware tombstones, no TTL renewal on unchanged dead stream, recovery clears tombstone
    const tNow = 1798500000;
    const prevTombs = [{
        channel_id: 'vtv1_hd',
        url: 'https://dead-old.example/live.m3u8',
        confirmed_at: tNow - 1000,
        expires_at: tNow + 6200,
        reason: 'confirmed_404'
    }];
    const nextTombs = buildNextDeadStreams({
        prevDeadStreams: prevTombs,
        channelProbeMeta: [
            // 403/429/522 -> MUST NOT tombstone
            { channelId: 'vtv1_hd', url: 'https://geo.example/403.m3u8', tier: 'SOFT_GEO_TIMEOUT', status: 403, error: 'HTTP 403', confirmedTwoPass: true },
            { channelId: 'vtv1_hd', url: 'https://cf.example/522.m3u8', tier: 'HARD_DEAD', status: 522, error: 'HTTP 522', confirmedTwoPass: true },
            // VN geo host 404 on GHA -> MUST NOT tombstone
            { channelId: 'vtv1_hd', url: 'https://liveh12.vtvprime.vn/hls/VTV1/index.m3u8', tier: 'HARD_DEAD', status: 404, error: 'HTTP 404', confirmedTwoPass: true },
            // Single-pass 404 -> MUST NOT tombstone
            { channelId: 'vtv1_hd', url: 'https://one-pass.example/live.m3u8', tier: 'HARD_DEAD', status: 404, error: 'HTTP 404', confirmedTwoPass: false },
            // Token-bearing URL -> MUST NOT persist in Git tombstones
            { channelId: 'vtv1_hd', url: 'https://secret.example/live.m3u8?token=abc123', tier: 'HARD_DEAD', status: 410, error: 'HTTP 410', confirmedTwoPass: true },
            // Two-pass confirmed non-geo 404 -> MUST tombstone
            { channelId: 'vtv1_hd', url: 'https://confirmed-dead.example/live.m3u8', tier: 'HARD_DEAD', status: 404, error: 'HTTP 404', confirmedTwoPass: true },
            // Existing tombstone still dead -> MUST keep original expires_at (no infinite renewal!)
            { channelId: 'vtv1_hd', url: 'https://dead-old.example/live.m3u8', tier: 'HARD_DEAD', status: 404, error: 'HTTP 404', confirmedTwoPass: true }
        ],
        aliveUrlSet: new Set(['https://recovered.example/live.m3u8']),
        isGithubActions: true,
        nowEpochSec: tNow,
        ttlSec: 7200
    });
    const tombUrls = nextTombs.map(x => x.url);
    assert.deepEqual(tombUrls, ['https://confirmed-dead.example/live.m3u8', 'https://dead-old.example/live.m3u8']);
    const oldKept = nextTombs.find(x => x.url === 'https://dead-old.example/live.m3u8');
    assert.equal(oldKept.expires_at, tNow + 6200, 'Existing tombstone expires_at must NOT be renewed');

    // A16: Recovered URL clears tombstone immediately + contradicts HARD_DEAD metadata (ALIVE always wins!)
    const afterRecover = buildNextDeadStreams({
        prevDeadStreams: nextTombs,
        channelProbeMeta: [
            { channelId: 'vtv1_hd', url: 'https://dead-old.example/live.m3u8', tier: 'HARD_DEAD', status: 410, error: 'HTTP 410', confirmedTwoPass: true }
        ],
        aliveUrlSet: new Set(['https://dead-old.example/live.m3u8']),
        isGithubActions: true,
        nowEpochSec: tNow + 10
    });
    assert.equal(afterRecover.some(x => x.url === 'https://dead-old.example/live.m3u8'), false);

    // P1-01 + P1-02: VN geo CDN 410/HTML NEVER tombstoned on GHA; expired tombstone does NOT bypass 2-pass confirmation
    const geoAndExpired = buildNextDeadStreams({
        prevDeadStreams: [{ channel_id: 'vtv1_hd', url: 'https://expired.example/live.m3u8', confirmed_at: tNow - 9000, expires_at: tNow - 10, reason: 'confirmed_404' }],
        channelProbeMeta: [
            { channelId: 'vtv1_hd', url: 'https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8', tier: 'HARD_DEAD', status: 410, error: 'HTTP 410', confirmedTwoPass: true },
            { channelId: 'htv7_hd', url: 'https://drm-livecdn.hplus.com.vn/htv7/index.m3u8', tier: 'HARD_DEAD', status: 200, error: 'HTML_NOT_STREAM', confirmedTwoPass: true },
            { channelId: 'vtv1_hd', url: 'https://expired.example/live.m3u8', tier: 'HARD_DEAD', status: 404, error: 'HTTP 404', confirmedTwoPass: false }
        ],
        aliveUrlSet: new Set(),
        isGithubActions: true,
        nowEpochSec: tNow
    });
    assert.deepEqual(geoAndExpired, [], 'VN geo 410/HTML and expired unconfirmed 404 must produce zero tombstones');

    // Public URL (incl. IPv6 private/loopback) & sensitive URL guards
    assert.equal(isPublicStreamUrl('https://cdn.example/live.m3u8'), true);
    assert.equal(isPublicStreamUrl('http://user:pass@cdn.example/live.m3u8'), false);
    assert.equal(isPublicStreamUrl('http://192.168.1.10/live.m3u8'), false);
    assert.equal(isPublicStreamUrl('http://127.0.0.1/live.m3u8'), false);
    assert.equal(isPublicStreamUrl('http://[::1]/live.m3u8'), false);
    assert.equal(isPublicStreamUrl('http://[fe80::1]/live.m3u8'), false);
    assert.equal(isPublicStreamUrl('http://[::ffff:127.0.0.1]/live.m3u8'), false);
    assert.equal(isSensitiveStreamUrl('https://cdn.example/live.m3u8?token=xyz'), true);
    assert.equal(isSensitiveStreamUrl('https://cdn.example/live.m3u8?access_token=abc'), true);
    assert.equal(isSensitiveStreamUrl('https://cdn.example/live.m3u8?X-Amz-Signature=deadbeef'), true);
    assert.equal(isSensitiveStreamUrl('https://cdn.example/live.m3u8?hdnts=exp=123'), true);
    assert.equal(isSensitiveStreamUrl('https://cdn.example/live.m3u8'), false);

    // A11: Semantic diff snapshot invariant (identical data -> identical hash, zero commit churn)
    const snap1 = computeSemanticSnapshot({ sources: { a: 1 }, sportsSources: [], m3uContent: '#EXTM3U\n', deadStreams: nextTombs });
    const snap2 = computeSemanticSnapshot({ sources: { a: 1 }, sportsSources: [], m3uContent: '#EXTM3U\n  ', deadStreams: nextTombs });
    assert.equal(snap1, snap2);
    assert.equal(sha256Text('abc').length, 64);

    console.log('✅ ALL PART A TESTS PASSED (A01-A16 selector diversity, zero-churn, geo-aware tombstones, recovery, public/token guards, semantic diff)');
})().catch(err => {
    console.error('❌ v2.16.58 / Part A test failed:', err);
    process.exit(1);
});
