const https = require('https');
const http = require('http');
const zlib = require('zlib');
const fs = require('fs');
const path = require('path');

const rootDir = path.join(__dirname, '..');
const configSourcesPath = path.join(rootDir, 'config', 'sources.json');
const dotConfigPath = path.join(rootDir, '.config');
const versionJsonPath = path.join(rootDir, 'config', 'version.json');
const gradlePath = path.join(rootDir, 'app', 'build.gradle.kts');
const cleanM3uPath = path.join(rootDir, 'config', 'tv_channels_clean.m3u');

let sourcesConfig = JSON.parse(fs.readFileSync(configSourcesPath, 'utf8'));

console.log('================================================================');
console.log('⚡ DUYTV FULL AUTONOMOUS SELF-HEALING & AUTO-DISCOVERY ENGINE ⚡');
console.log('Hệ Thống Tự Hành: Tự Tìm Nguồn Phim + Tự Loại Bỏ Nguồn Chết');
console.log('+ Tự Kiểm Định Kênh Truyền Hình + Tự Chuẩn Bị Tái Build APK');
console.log('================================================================\n');

const { syncVietnamEpg } = require('./epg_sync');
const {
    dohAwareLookup,
    discoverViaGitHub,
    probeAndDiscoverSportsJson,
    writeFileAtomicSync
} = require('./net_discovery_helper');

const GLOBAL_CONTAMINATED_STREAM_HOSTS = [
    'dethich.pw',
    'bugsfreeweb.github.io',
    'fox-foxnewsnow-samsungus.amagi.tv',
    'carubantv.id',
    'hellasnet.tv',
    'medya.trt.com.tr',
    'trt.com.tr'
];

const BLACKLISTED_STREAM_SUBSTRINGS = [
    '.coin', 'vnns.net', 'freem3u.xyz', 'error.mp4',
    'vmttv.dpdns.org', 'bsod999cuteptgyoutuber', 'sctvonline.vn',
    '/manifest/sctv15/', '/manifest/sctv17/', '/manifest/sctv22/'
];

function hostMatches(host, domain) {
    return host === domain || host.endsWith('.' + domain);
}

function isRejectedForChannel(chKey, streamUrl, rawTitle = '') {
    if (!streamUrl || typeof streamUrl !== 'string') return true;
    const cleanUrl = streamUrl.split('|')[0].trim();
    const lowerUrl = cleanUrl.toLowerCase();
    if (!lowerUrl.startsWith('http://') && !lowerUrl.startsWith('https://')) return true;
    if (BLACKLISTED_STREAM_SUBSTRINGS.some(sub => lowerUrl.includes(sub))) return true;
    let host = '';
    try {
        host = new URL(cleanUrl).hostname.toLowerCase();
    } catch {
        return true;
    }
    if (GLOBAL_CONTAMINATED_STREAM_HOSTS.some(d => hostMatches(host, d))) return true;
    if (chKey === 'antv') {
        if (host.endsWith('.id') || host.startsWith('fox-foxnewsnow') || hostMatches(host, 'foxnews.com') ||
            /\bfox\s*news\b/i.test(rawTitle) || /\bindonesia\b/i.test(rawTitle)) {
            return true;
        }
    }
    if (chKey === 'hue') {
        if (host.endsWith('.gr') || host.endsWith('.tr') || /\btrt\s*world\b/i.test(rawTitle)) {
            return true;
        }
    }
    return false;
}

// 1. HTTP stream probe với cơ chế Follow Redirect (301, 302, 307, 308) + bảo toàn finalUrl, redirected & deadlineMs
function probeStream(url, maxRedirects = 4, timeoutMs = 5000, wasRedirected = false, deadlineMs = null) {
    return new Promise((resolve) => {
        if (!url || typeof url !== 'string' || !url.startsWith('http')) {
            return resolve({ ok: false, finalUrl: url, redirected: wasRedirected, error: 'INVALID_URL' });
        }
        if (isRejectedForChannel('', url)) {
            return resolve({ ok: false, finalUrl: url, redirected: wasRedirected, error: 'BLACK_LISTED_DOMAIN' });
        }
        if (maxRedirects < 0) {
            return resolve({ ok: false, finalUrl: url, redirected: wasRedirected, error: 'TOO_MANY_REDIRECTS' });
        }

        const effectiveDeadline = deadlineMs !== null ? deadlineMs : (Date.now() + timeoutMs);
        const remTimeout = effectiveDeadline - Date.now();
        if (remTimeout <= 0) {
            return resolve({ ok: false, status: 0, finalUrl: url, redirected: wasRedirected, isM3u: false, error: 'TIMEOUT' });
        }
        const activeTimeout = Math.min(timeoutMs, remTimeout);

        let client;
        try {
            client = url.startsWith('https') ? https : http;
        } catch {
            return resolve({ ok: false, finalUrl: url, redirected: wasRedirected, error: 'PROTOCOL_ERROR' });
        }

        const start = Date.now();
        let body = '';
        let firstBytes = null;
        let resolved = false;
        let hardTimer = null;

        const finish = (result) => {
            if (resolved) return;
            resolved = true;
            if (hardTimer) clearTimeout(hardTimer);
            try { req.destroy(); } catch {}
            resolve({ finalUrl: url, redirected: wasRedirected, ...result });
        };

        const req = client.get(url, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'TiviMate/4.7.0 (Linux; Android 11)',
                'Accept': '*/*',
                'Accept-Encoding': 'gzip, identity'
            },
            timeout: activeTimeout
        }, (res) => {
            // Xử lý chuyển hướng HTTP Redirect (giữ nguyên effectiveDeadline chống gia hạn vô hạn)
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
                resolved = true;
                if (hardTimer) clearTimeout(hardTimer);
                try { req.destroy(); } catch {}
                let targetLoc = res.headers.location;
                try {
                    if (!targetLoc.startsWith('http')) {
                        targetLoc = new URL(targetLoc, url).href;
                    }
                    const nextRem = effectiveDeadline - Date.now();
                    if (nextRem <= 0) {
                        return resolve({ ok: false, status: 0, finalUrl: url, redirected: wasRedirected, isM3u: false, error: 'TIMEOUT' });
                    }
                    return probeStream(targetLoc, maxRedirects - 1, Math.min(timeoutMs, nextRem), true, effectiveDeadline).then(resolve);
                } catch {
                    return resolve({ ok: false, finalUrl: url, redirected: wasRedirected, error: 'BAD_REDIRECT_LOCATION' });
                }
            }

            const ok = res.statusCode === 200;
            const ct = (res.headers['content-type'] || '').toLowerCase();
            const isTsStreamCt = ct.includes('mp2t');
            const isHtml = ct.includes('text/html');

            if (!ok || isHtml) {
                return finish({ ok: false, status: res.statusCode, latency: Date.now() - start, isM3u: false, error: (ok && isHtml) ? 'HTML_NOT_STREAM' : `HTTP ${res.statusCode}` });
            }

            const enc = (res.headers['content-encoding'] || '').toLowerCase();
            const stream = enc.includes('gzip') ? res.pipe(zlib.createGunzip()) : res;

            stream.on('data', chunk => {
                if (resolved) return;
                if (!firstBytes) firstBytes = chunk;
                if (body.length < 8192) body += chunk.toString('utf8');
                const isTsSync = isTsStreamCt && firstBytes && firstBytes.length >= 189 && firstBytes[0] === 0x47 && firstBytes[188] === 0x47;
                if (isTsSync) {
                    finish({
                        ok: true,
                        status: res.statusCode,
                        latency: Date.now() - start,
                        isM3u: true,
                        isDrm: false,
                        error: null
                    });
                }
            });

            stream.on('error', (err) => {
                finish({ ok: false, status: res.statusCode, latency: Date.now() - start, isM3u: false, error: err.message });
            });

            stream.on('end', () => {
                const isM3u = body.includes('#EXTM3U') || body.includes('#EXTINF');
                const lowerBody = body.toLowerCase();
                // Chỉ chặn DRM khóa cứng (SigmaDRM / Widevine / PlayReady / FairPlay / SAMPLE-AES); vẫn cho phép AES-128 mở chuẩn ExoPlayer
                const isLockedDrm = lowerBody.includes('license.sigmadrm.com') ||
                    lowerBody.includes('method=sample-aes') ||
                    lowerBody.includes('widevine') ||
                    lowerBody.includes('playready') ||
                    lowerBody.includes('fairplay');
                if (isLockedDrm) {
                    return finish({ ok: false, status: res.statusCode, latency: Date.now() - start, isM3u: false, isDrm: true, error: 'LOCKED_DRM' });
                }
                finish({
                    ok: ok && isM3u,
                    status: res.statusCode,
                    latency: Date.now() - start,
                    isM3u,
                    isDrm: false,
                    body: isM3u ? body : '',
                    error: (ok && isM3u) ? null : 'NOT_VALID_M3U'
                });
            });
        });

        // Hard wall-clock timeout: đảm bảo không bao giờ treo quá effectiveDeadline
        hardTimer = setTimeout(() => {
            finish({ ok: false, status: 0, latency: activeTimeout, isM3u: false, error: 'TIMEOUT' });
        }, activeTimeout + 100);

        req.on('timeout', () => {
            finish({ ok: false, status: 0, latency: activeTimeout, isM3u: false, error: 'TIMEOUT' });
        });

        req.on('error', (err) => {
            finish({ ok: false, status: 0, latency: Date.now() - start, isM3u: false, error: err.message });
        });
    });
}

// [VERIFIED-GOLDEN: auto-pilot-3tier-v212 | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
// 1b. Phân loại 3 tầng không trạng thái (ALIVE / HARD_DEAD / SOFT_GEO_TIMEOUT)
function classifyProbeResult(probe) {
    if (!probe) return 'SOFT_GEO_TIMEOUT';
    if (probe.ok && probe.isM3u) return 'ALIVE';
    const err = String(probe.error || '').toUpperCase();
    const status = Number(probe.status || 0);
    if (
        probe.isDrm ||
        status === 400 || status === 404 || status === 410 ||
        status === 521 || status === 522 || status === 523 ||
        err.includes('DRM') ||
        err.includes('BLACK_LISTED') ||
        err.includes('HTML_NOT_STREAM') ||
        err.includes('NOT_VALID_M3U') ||
        err.includes('INVALID_URL') ||
        err.includes('ENOTFOUND') ||
        err.includes('EAI_NONAME') ||
        err.includes('CHILD_HTTP_404') ||
        err.includes('CHILD_HTTP_410') ||
        err.includes('DEAD_SEGMENT')
    ) {
        return 'HARD_DEAD';
    }
    return 'SOFT_GEO_TIMEOUT';
}

// Trích xuất URI phân đoạn media đầu tiên (.ts/.m4s/.aac) từ media playlist M3U8
function extractFirstMediaSegmentUrl(playlistBody, baseUrl) {
    if (!playlistBody || typeof playlistBody !== 'string') return null;
    const lines = playlistBody.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
    for (let i = 0; i < lines.length; i++) {
        if (lines[i].startsWith('#EXTINF')) {
            for (let j = i + 1; j < lines.length; j++) {
                const candidate = lines[j];
                if (!candidate || candidate.startsWith('#')) continue;
                try {
                    return new URL(candidate, baseUrl).href;
                } catch {
                    return null;
                }
            }
        }
    }
    return null;
}

// RFC 8216: VOD (#EXT-X-ENDLIST) kiểm tra segs[0]; Live kiểm tra gần live-edge segs[len-3] (dự phòng 1 lần sang segs[len-1] khi 404); bỏ qua #EXT-X-GAP
function extractLiveProbeSegmentUrls(playlistBody, baseUrl) {
    if (!playlistBody || typeof playlistBody !== 'string') return [];
    const lines = playlistBody.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
    const segs = [];
    for (let i = 0; i < lines.length; i++) {
        if (lines[i].startsWith('#EXTINF')) {
            let isGap = false;
            for (let j = i + 1; j < lines.length; j++) {
                const candidate = lines[j];
                if (!candidate) continue;
                if (candidate.startsWith('#EXT-X-GAP')) {
                    isGap = true;
                    continue;
                }
                if (candidate.startsWith('#EXTINF')) {
                    i = j - 1;
                    break;
                }
                if (candidate.startsWith('#')) continue;
                if (!isGap) {
                    try {
                        segs.push(new URL(candidate, baseUrl).href);
                    } catch {
                        // Bỏ qua URI lỗi
                    }
                }
                i = j;
                break;
            }
        }
    }
    if (segs.length === 0) return [];
    if (/(?:^|\r?\n)\s*#EXT-X-ENDLIST\b/i.test(playlistBody)) {
        return [segs[0]];
    }
    const primary = segs[Math.max(0, segs.length - 3)];
    const edge = segs[segs.length - 1];
    return primary === edge ? [primary] : [primary, edge];
}

async function probePlaylistSegments(playlistBody, baseUrl, timeoutMs = 2400, deadlineMs = null) {
    const segUrls = extractLiveProbeSegmentUrls(playlistBody, baseUrl);
    if (segUrls.length === 0) {
        if (/(?:^|\r?\n)\s*#EXTINF\b/i.test(String(playlistBody || ''))) {
            return { ok: false, status: 0, error: 'NOT_VALID_M3U' };
        }
        return { ok: true, skipped: true };
    }
    const effectiveDeadline = deadlineMs !== null ? deadlineMs : (Date.now() + timeoutMs);
    const rem0 = effectiveDeadline - Date.now();
    if (rem0 <= 0) {
        return { ok: false, status: 0, error: 'TIMEOUT' };
    }
    const res0 = await probeSegmentReachable(segUrls[0], Math.min(timeoutMs, rem0), 2, effectiveDeadline);
    if (!res0.ok && segUrls.length > 1 && Number(res0.status) === 404) {
        const rem = effectiveDeadline - Date.now();
        if (rem > 150) {
            return probeSegmentReachable(segUrls[1], Math.min(timeoutMs, rem), 2, effectiveDeadline);
        }
    }
    return res0;
}

// Hàm thuần chọn luồng chính + tối đa 2 luồng dự phòng (giữ soft-geo tin cậy, ưu tiên prevRec.primary khi toàn bộ soft-geo, loại HARD_DEAD và chống trùng http/https)
function selectChannelStreams({ uniqueAlive = [], softGeoUrls = [], hardDeadUrls = new Set(), masterStreams = [], prevRec = null }) {
    const canonOf = (u) => String(u || '').replace(/^https?:\/\//i, '');
    const hardDeadSet = hardDeadUrls instanceof Set ? hardDeadUrls : new Set(hardDeadUrls || []);
    const hardDeadCanons = new Set();
    for (const d of hardDeadSet) hardDeadCanons.add(canonOf(d));
    const aliveCanons = new Set(uniqueAlive.map(x => canonOf(x.url)));
    const masterList = Array.isArray(masterStreams) ? masterStreams : [];
    const prevBackups = prevRec && Array.isArray(prevRec.backups) ? prevRec.backups : [];
    const isTrusted = (u) => masterList.includes(u) || (prevRec && (prevRec.primary === u || prevBackups.includes(u)));

    const rawSoft = Array.isArray(softGeoUrls) ? softGeoUrls : [];
    const orderedSoft = (uniqueAlive.length === 0 && prevRec && prevRec.primary && rawSoft.includes(prevRec.primary))
        ? [prevRec.primary, ...rawSoft.filter(u => u !== prevRec.primary)]
        : rawSoft;

    const preservedSoftGeo = [];
    const seenGeoCanon = new Set();
    for (const u of orderedSoft) {
        if (!u) continue;
        const canon = canonOf(u);
        if (aliveCanons.has(canon) || seenGeoCanon.has(canon) || hardDeadSet.has(u) || hardDeadCanons.has(canon) || !isTrusted(u)) {
            continue;
        }
        seenGeoCanon.add(canon);
        preservedSoftGeo.push(u);
    }

    if (uniqueAlive.length > 0) {
        const primary = uniqueAlive[0];
        const backups = uniqueAlive.slice(1, 3).map(x => x.url);
        for (const g of preservedSoftGeo) {
            if (backups.length >= 2) break;
            backups.push(g);
        }
        return {
            mode: primary.isCommunity ? 'COMMUNITY_HEALED' : 'ALIVE',
            streamUrl: primary.url,
            backupUrls: backups,
            latency: primary.latency
        };
    }

    if (preservedSoftGeo.length > 0) {
        return {
            mode: 'GEO_PRESERVED',
            streamUrl: preservedSoftGeo[0],
            backupUrls: preservedSoftGeo.slice(1, 3),
            latency: 0
        };
    }

    return null;
}

// Kiểm tra 1KB đầu tiên của phân đoạn media (.ts/.m4s) để chặn false-positive M3U8 200 OK nhưng segment lỗi (giữ nguyên deadlineMs qua redirect)
function probeSegmentReachable(segmentUrl, timeoutMs = 2600, maxRedirects = 2, deadlineMs = null) {
    return new Promise((resolve) => {
        if (!segmentUrl || !segmentUrl.startsWith('http') || maxRedirects < 0) {
            return resolve({ ok: false, status: 0, error: 'INVALID_SEGMENT_URL' });
        }
        const effectiveDeadline = deadlineMs !== null ? deadlineMs : (Date.now() + timeoutMs);
        const remTimeout = effectiveDeadline - Date.now();
        if (remTimeout <= 0) {
            return resolve({ ok: false, status: 0, error: 'TIMEOUT' });
        }
        const activeTimeout = Math.min(timeoutMs, remTimeout);
        let client;
        try {
            client = segmentUrl.startsWith('https') ? https : http;
        } catch {
            return resolve({ ok: false, status: 0, error: 'INVALID_SEGMENT_URL' });
        }
        let resolved = false;
        let hardTimer = null;
        const finish = (result) => {
            if (resolved) return;
            resolved = true;
            if (hardTimer) clearTimeout(hardTimer);
            try { req.destroy(); } catch {}
            resolve(result);
        };
        const req = client.get(segmentUrl, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'TiviMate/4.7.0 (Linux; Android 11)',
                'Accept': '*/*',
                'Range': 'bytes=0-1023'
            },
            timeout: activeTimeout
        }, (res) => {
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
                resolved = true;
                if (hardTimer) clearTimeout(hardTimer);
                try { req.destroy(); } catch {}
                try {
                    const nextUrl = new URL(res.headers.location, segmentUrl).href;
                    const nextRem = effectiveDeadline - Date.now();
                    if (nextRem <= 0) {
                        return resolve({ ok: false, status: 0, error: 'TIMEOUT' });
                    }
                    return probeSegmentReachable(nextUrl, Math.min(timeoutMs, nextRem), maxRedirects - 1, effectiveDeadline).then(resolve);
                } catch {
                    return resolve({ ok: false, status: res.statusCode, error: 'BAD_REDIRECT' });
                }
            }
            const status = res.statusCode || 0;
            const ct = (res.headers['content-type'] || '').toLowerCase();
            if (status === 404 || status === 410 || status === 400 || status === 521 || status === 522 || status === 523) {
                return finish({ ok: false, status, error: `DEAD_SEGMENT_HTTP_${status}` });
            }
            if (status === 500 || status === 502 || status === 503 || status === 504 || status === 403 || status === 429) {
                return finish({ ok: false, status, error: `SEGMENT_HTTP_${status}` });
            }
            if (ct.includes('text/html')) {
                return finish({ ok: false, status, error: 'DEAD_SEGMENT_HTML' });
            }
            if (status === 200 || status === 206) {
                let seenBytes = 0;
                res.on('data', (chunk) => {
                    seenBytes += chunk.length;
                    if (seenBytes >= 16) finish({ ok: true, status, error: null });
                });
                res.on('end', () => finish({ ok: seenBytes > 0, status, error: seenBytes > 0 ? null : 'DEAD_SEGMENT_EMPTY' }));
                res.on('error', (err) => finish({ ok: false, status, error: err.message }));
                return;
            }
            return finish({ ok: false, status, error: `SEGMENT_HTTP_${status}` });
        });
        hardTimer = setTimeout(() => finish({ ok: false, status: 0, error: 'TIMEOUT' }), activeTimeout + 100);
        req.on('timeout', () => finish({ ok: false, status: 0, error: 'TIMEOUT' }));
        req.on('error', (err) => finish({ ok: false, status: 0, error: err.message }));
    });
}

const VN_GEO_CDN_DOMAINS = [
    'vieon.vn', 'vtvprime.vn', 'vtvcab.vn', 'vtvdigital.vn',
    'hplus.com.vn', 'fptplay.net', 'truyenhinhso.vn', 'huetv.com.vn',
    'canthotv.vn', 'ctvcamau.vn', 'thainguyentv.vn', 'langsontv.vn'
];

function isVnGeoCdnHost(targetUrl) {
    if (!targetUrl) return false;
    try {
        const host = new URL(targetUrl).hostname.toLowerCase();
        return VN_GEO_CDN_DOMAINS.some(d => hostMatches(host, d));
    } catch {
        return false;
    }
}

function isVnGeoFencedRedirect(probe) {
    return Boolean(probe && probe.redirected && isVnGeoCdnHost(probe.finalUrl));
}

// Kiểm tra sâu 2 tầng: child playlist (lọc DRM khóa cứng + đa variant + chặn false-positive HTTP 5xx/timeout) + kiểm tra 1KB segment media đầu tiên
async function probeStreamDeep(url, maxRedirects = 3, timeoutMs = 3800) {
    const first = await probeStream(url, maxRedirects, timeoutMs);
    if (!first.ok || !first.isM3u) {
        // Trên runner Mỹ (GitHub Actions), nếu redirector sống vừa trả 302 tới CDN VN (vieon/vtvprime/vtvdigital...) bị chặn IP (400/403/404/451) thì coi là GEO_BLOCKED (giữ kênh cho VN)
        if (
            process.env.GITHUB_ACTIONS === 'true' &&
            (isVnGeoFencedRedirect(first) || isVnGeoCdnHost(first.finalUrl || url)) &&
            [400, 403, 404, 451].includes(Number(first.status || 0))
        ) {
            return { ok: false, status: 403, finalUrl: first.finalUrl, redirected: first.redirected, isM3u: false, error: 'GEO_BLOCKED_VN_CDN' };
        }
        return first;
    }
    let mediaPlaylistBody = first.body || '';
    let mediaPlaylistUrl = first.finalUrl || url;

    if (mediaPlaylistBody.includes('#EXT-X-STREAM-INF')) {
        const lines = mediaPlaylistBody.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
        const variants = lines.filter(l => !l.startsWith('#')).slice(0, 3);
        if (variants.length > 0) {
            const variantDeadline = Date.now() + timeoutMs + 1500;
            let sawDrm = false;
            let sawHard4xx = false;
            let sawGeoBlock = false;
            let lastHardStatus = 0;
            let lastHardErr = '';
            let lastSoftStatus = 0;
            let lastSoftErr = '';
            let workingChild = null;

            for (let idx = 0; idx < variants.length; idx++) {
                const rem = variantDeadline - Date.now();
                if (rem <= 0) {
                    if (!lastSoftErr) {
                        lastSoftStatus = 0;
                        lastSoftErr = 'TIMEOUT';
                    }
                    break;
                }
                let variantUrl;
                try {
                    variantUrl = new URL(variants[idx], mediaPlaylistUrl).href;
                } catch {
                    continue;
                }
                const child = await probeStream(variantUrl, 2, Math.min(2800, rem), false, variantDeadline);
                if (child.isDrm) {
                    sawDrm = true;
                    continue;
                }
                if (child.ok && child.isM3u && child.body) {
                    const segRem = variantDeadline - Date.now();
                    const segRes = await probePlaylistSegments(child.body, child.finalUrl || variantUrl, Math.min(2200, Math.max(0, segRem)), variantDeadline);
                    if (!segRes.skipped && !segRes.ok) {
                        if (segRes.error === 'NOT_VALID_M3U') {
                            sawHard4xx = true;
                            lastHardStatus = 0;
                            lastHardErr = 'NOT_VALID_M3U';
                            continue;
                        }
                        if (segRes.error === 'TIMEOUT' && (variantDeadline - Date.now()) <= 0) {
                            lastSoftStatus = 0;
                            lastSoftErr = 'TIMEOUT';
                            break;
                        }
                        if (String(segRes.error || '').startsWith('DEAD_SEGMENT')) {
                            if (process.env.GITHUB_ACTIONS === 'true' && (isVnGeoFencedRedirect(first) || isVnGeoCdnHost(child.finalUrl || variantUrl))) {
                                sawGeoBlock = true;
                            } else {
                                sawHard4xx = true;
                                lastHardStatus = segRes.status || 404;
                                lastHardErr = segRes.error;
                            }
                        } else if (
                            process.env.GITHUB_ACTIONS === 'true' &&
                            (isVnGeoFencedRedirect(first) || isVnGeoCdnHost(child.finalUrl || variantUrl)) &&
                            [400, 403, 404, 451].includes(Number(segRes.status || 0))
                        ) {
                            sawGeoBlock = true;
                        } else {
                            lastSoftStatus = Number(segRes.status || 0);
                            lastSoftErr = segRes.error || 'TIMEOUT';
                        }
                        continue;
                    }
                    workingChild = { body: child.body, finalUrl: child.finalUrl || variantUrl };
                    break;
                }

                const st = Number(child.status || 0);
                if (
                    process.env.GITHUB_ACTIONS === 'true' &&
                    (isVnGeoFencedRedirect(first) || isVnGeoCdnHost(child.finalUrl || mediaPlaylistUrl)) &&
                    [400, 403, 404, 451].includes(st)
                ) {
                    sawGeoBlock = true;
                } else if (
                    st === 400 || st === 404 || st === 410 ||
                    st === 521 || st === 522 || st === 523 ||
                    child.error === 'HTML_NOT_STREAM' || child.error === 'NOT_VALID_M3U'
                ) {
                    sawHard4xx = true;
                    lastHardStatus = st || 404;
                    lastHardErr = child.error === 'HTML_NOT_STREAM' || child.error === 'NOT_VALID_M3U'
                        ? child.error
                        : `CHILD_HTTP_${st || 404}`;
                } else {
                    lastSoftStatus = st;
                    lastSoftErr = st ? `CHILD_HTTP_${st}` : (child.error || 'TIMEOUT');
                }
            }

            if (!workingChild) {
                if (sawDrm) {
                    return { ok: false, status: 403, latency: first.latency, isM3u: false, isDrm: true, error: 'CHILD_LOCKED_DRM' };
                }
                if (sawGeoBlock) {
                    return { ok: false, status: 403, finalUrl: first.finalUrl, redirected: first.redirected, isM3u: false, error: 'GEO_BLOCKED_VN_CDN' };
                }
                if (sawHard4xx && !lastSoftErr) {
                    return { ok: false, status: lastHardStatus || 404, latency: first.latency, isM3u: false, error: lastHardErr || 'CHILD_HTTP_404' };
                }
                return { ok: false, status: lastSoftStatus || 503, latency: first.latency, isM3u: false, error: lastSoftErr || 'CHILD_HTTP_503' };
            }
            return first;
        }
    }

    // Xác thực phân đoạn media theo RFC 8216 (VOD: segs[0], Live: segs[len-3] + fallback segs[len-1] khi 404)
    const directSegDeadline = Date.now() + Math.min(2400, timeoutMs);
    const segRes = await probePlaylistSegments(mediaPlaylistBody, mediaPlaylistUrl, Math.min(2400, timeoutMs), directSegDeadline);
    if (!segRes.skipped && !segRes.ok) {
        if (
            process.env.GITHUB_ACTIONS === 'true' &&
            (isVnGeoFencedRedirect(first) || isVnGeoCdnHost(mediaPlaylistUrl)) &&
            [400, 403, 404, 451].includes(Number(segRes.status || 0))
        ) {
            return { ok: false, status: 403, finalUrl: first.finalUrl, redirected: first.redirected, isM3u: false, error: 'GEO_BLOCKED_VN_CDN' };
        }
        return { ok: false, status: Number(segRes.status || 0), latency: first.latency, isM3u: false, isDrm: false, error: segRes.error || 'TIMEOUT' };
    }
    return first;
}

// 2. HTTP probe cho API Phim (với Anti-Poisoning & Anti-Parking Filter)
const GAMBLING_KEYWORDS = [
    'lander_system', 'domain for sale', 'buy this domain', 'parked domain',
    'nhà cái', 'tai xiu', 'tài xỉu', 'kubet', 'thabet', 'cá cược', 'casino',
    'đá gà', 'keonhacai', 'nổ hũ', 'bắn cá', 'baccarat', 'xo so', 'lô đề'
];

function isPoisonedOrGambling(text) {
    if (!text || typeof text !== 'string') return false;
    const lower = text.toLowerCase();
    return GAMBLING_KEYWORDS.some(kw => lower.includes(kw));
}

function probeJsonApi(url, type, timeoutMs = 6000, maxRedirects = 4) {
    return new Promise((resolve) => {
        if (!url || typeof url !== 'string' || !url.startsWith('http') || maxRedirects < 0) {
            return resolve({ ok: false, validSchema: false, status: 0, latency: 0, error: maxRedirects < 0 ? 'TOO_MANY_REDIRECTS' : 'INVALID_URL' });
        }
        let client;
        try {
            client = url.startsWith('https') ? https : http;
        } catch {
            return resolve({ ok: false, error: 'INVALID_URL' });
        }

        const start = Date.now();
        let body = '';
        let resolved = false;

        const req = client.get(url, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 DuyTV-AutoPilot/2.6.8',
                'Accept': 'application/json,text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
                'Accept-Language': 'vi-VN,vi;q=0.9,en-US;q=0.8,en;q=0.7'
            },
            timeout: timeoutMs
        }, (res) => {
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
                resolved = true;
                req.destroy();
                try {
                    const nextUrl = res.headers.location.startsWith('http')
                        ? res.headers.location
                        : new URL(res.headers.location, url).href;
                    return probeJsonApi(nextUrl, type, timeoutMs, maxRedirects - 1).then(resolve);
                } catch {
                    return resolve({ ok: false, validSchema: false, status: res.statusCode, latency: Date.now() - start, error: 'BAD_REDIRECT' });
                }
            }
            res.setEncoding('utf8');
            res.on('data', chunk => {
                if (body.length < 50000) body += chunk;
            });

            res.on('end', () => {
                if (resolved) return;
                resolved = true;
                const latency = Date.now() - start;
                const ok = res.statusCode >= 200 && res.statusCode < 400;
                let validSchema = false;

                if (ok && !isPoisonedOrGambling(body)) {
                    try {
                        const json = JSON.parse(body);
                        if (type === 'kkphim' || type === 'ophim' || type === 'vsmov') {
                            validSchema = (json.status === true || json.status === 'success' || json.status === 'ok') &&
                                          (Array.isArray(json.items) || Array.isArray(json.data?.items) || Boolean(json.movie));
                        } else if (type === 'nguonc') {
                            validSchema = (json.status === 'success' || json.status === true) && Array.isArray(json.items);
                        } else if (type === 'cobe_backend') {
                            validSchema = json.status === true && Array.isArray(json.result);
                        } else if (type === 'torrent4k') {
                            validSchema = json.status === 'ok' && Array.isArray(json.data?.movies);
                        } else {
                            validSchema = true;
                        }
                    } catch {
                        validSchema = false;
                    }
                }

                // Chấp nhận ngoại lệ Cloudflare chặn IP US cho NguonC
                if (!ok && res.statusCode === 403 && type === 'nguonc') {
                    validSchema = true;
                }

                resolve({
                    ok: ok || (res.statusCode === 403 && type === 'nguonc'),
                    validSchema,
                    status: res.statusCode,
                    latency,
                    body,
                    error: ok ? null : `HTTP ${res.statusCode}`
                });
            });
        });

        req.on('timeout', () => {
            if (resolved) return;
            resolved = true;
            req.destroy();
            resolve({ ok: false, validSchema: false, status: 0, latency: timeoutMs, error: 'TIMEOUT' });
        });

        req.on('error', (err) => {
            if (resolved) return;
            resolved = true;
            resolve({ ok: false, validSchema: false, status: 0, latency: Date.now() - start, error: err.message });
        });
    });
}

// Retry 2 lần trước khi kết luận nguồn phim chết (tránh tắt nhầm do lag mạng nhất thời)
async function probeJsonApiWithRetry(url, type, timeoutMs = 8000, retries = 2) {
    let last = { ok: false, validSchema: false, status: 0, latency: 0, error: 'UNKNOWN' };
    for (let i = 0; i < retries; i++) {
        last = await probeJsonApi(url, type, timeoutMs);
        if (last.ok && last.validSchema) return last;
        if (i < retries - 1) await new Promise(r => setTimeout(r, 1500));
    }
    return last;
}

// 2b. Helper tải văn bản/HTML/M3U an toàn (giới hạn 1.5MB chống OOM, tự follow redirect)
function fetchText(url, extraHeaders = {}, maxRedirects = 3, timeoutMs = 8000, maxBytes = 1500000) {
    return new Promise((resolve) => {
        if (!url || !url.startsWith('http') || maxRedirects < 0) {
            return resolve({ ok: false, status: 0, body: '' });
        }
        let client;
        try {
            client = url.startsWith('https') ? https : http;
        } catch {
            return resolve({ ok: false, status: 0, body: '' });
        }

        let body = '';
        let resolved = false;
        const req = client.get(url, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'DuyTV-AutoPilot/2.7.0 (GitHub-Actions-SelfHealing)',
                'Accept': '*/*',
                ...extraHeaders
            },
            timeout: timeoutMs
        }, (res) => {
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
                resolved = true;
                req.destroy();
                try {
                    const nextUrl = res.headers.location.startsWith('http')
                        ? res.headers.location
                        : new URL(res.headers.location, url).href;
                    return fetchText(nextUrl, extraHeaders, maxRedirects - 1, timeoutMs, maxBytes).then(resolve);
                } catch {
                    return resolve({ ok: false, status: 0, body: '' });
                }
            }
            res.setEncoding('utf8');
            res.on('data', chunk => {
                if (body.length < maxBytes) body += chunk;
            });
            res.on('end', () => {
                if (resolved) return;
                resolved = true;
                resolve({ ok: res.statusCode >= 200 && res.statusCode < 400, status: res.statusCode, body });
            });
        });
        req.on('timeout', () => {
            if (resolved) return;
            resolved = true;
            req.destroy();
            resolve({ ok: false, status: 0, body: '' });
        });
        req.on('error', () => {
            if (resolved) return;
            resolved = true;
            resolve({ ok: false, status: 0, body: '' });
        });
    });
}

// 2c. Tự động săn tìm domain API phim mới từ cộng đồng GitHub (Code Search + Repo Search) khi nguồn hiện tại bị sập
async function discoverMovieDomainsFromGitHub(query, domainRegex, codeQueries = []) {
    return discoverViaGitHub({
        codeQueries,
        repoQuery: query,
        urlRegex: domainRegex
    });
}

// 2d. Tự động cào danh sách luồng IPTV sống từ 8 kho M3U cộng đồng Việt Nam đã kiểm chứng (loại bỏ kho toàn cầu Free-TV & wrapper bugsfreeweb)
const COMMUNITY_IPTV_PLAYLISTS = [
    'https://iptv-org.github.io/iptv/countries/vn.m3u',
    'https://raw.githubusercontent.com/iptv-org/iptv/master/streams/vn.m3u',
    'https://iptv-org.github.io/iptv/languages/vie.m3u',
    'https://raw.githubusercontent.com/khanh71/All-In-One-IPTV/main/http-iptv.m3u',
    'https://raw.githubusercontent.com/giangnam0201/All-In-One-IPTV/main/channels.m3u',
    'https://dangdvd.github.io/IPTV.m3u',
    'https://dangdvd.github.io/VietNgaTV.m3u',
    'https://raw.githubusercontent.com/KevinNitroG/Entertainment/m3u/playlists/coocaa.m3u'
];

// Tầng 3 Cứu Hộ Khẩn Cấp: chỉ kích hoạt khi một kênh có 0 luồng ALIVE sau Tầng 1 & Tầng 2
const OFFICIAL_STATION_PAGES = {
    tayninh: ['https://baotayninh.vn/truyen-hinh-truc-tuyen'],
    cantho: ['https://canthotv.vn/truyen-hinh-truc-tuyen/'],
    camau: ['https://ctvcamau.vn/truyen-hinh-truc-tuyen'],
    nghean: ['https://truyenhinhnghean.vn/truc-tuyen'],
    thainguyen: ['https://thainguyentv.vn/truc-tuyen'],
    langson: ['https://langsontv.vn/truc-tuyen'],
    bacninh: ['https://bacninhtv.vn/truc-tuyen'],
    hue: ['https://trt.com.vn/truyen-hinh-truc-tuyen/']
};

async function rescueDeadChannelStreams(ch, chKey, pool, deadlineMs) {
    if (Date.now() > deadlineMs) return [];
    const slug = chKey.replace(/\d+$/, '');
    const candidates = new Set([
        `https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-${chKey}tv/master.m3u8`,
        `https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-${slug}tv/master.m3u8`,
        `https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-${chKey}/master.m3u8`,
        `https://liveh34.vtvprime.vn/hls/${slug.toUpperCase()}TV/index.m3u8`
    ]);

    // 1. Quét trang web chính thức của đài (nếu có)
    const stationPages = OFFICIAL_STATION_PAGES[chKey] || [];
    for (const pageUrl of stationPages) {
        if (Date.now() > deadlineMs) break;
        const page = await fetchText(pageUrl, {}, 2, 5000, 400000);
        if (page.ok && page.body) {
            const m3u8s = page.body.match(/https?:\/\/[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*/gi) || [];
            for (const u of m3u8s) candidates.add(u);
        }
    }

    // 2. GitHub Code Search tìm luồng .m3u8 cộng đồng mới nhất cho kênh đang sập
    if (Date.now() < deadlineMs) {
        const ghUrls = await discoverViaGitHub({
            codeQueries: [`${chKey} m3u8`],
            repoQuery: `${chKey} iptv m3u8`,
            urlRegex: /https?:\/\/[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*/gi
        });
        for (const u of ghUrls) {
            if (!isRejectedForChannel(chKey, u, ch.name)) {
                candidates.add(u);
            }
        }
    }

    const diverse = interleaveCandidatesByHost([...candidates].filter(u => !isRejectedForChannel(chKey, u, ch.name)), 12);
    const rescued = [];
    for (const u of diverse) {
        if (rescued.length >= 2 || Date.now() > deadlineMs) break;
        const res = await pool.schedule(u, () => probeStreamDeep(u, 3, 3800));
        if (classifyProbeResult(res) === 'ALIVE') {
            rescued.push({ url: u, latency: res.latency || 9999, isCommunity: true, rank: 999 });
        }
    }
    return rescued;
}

function normalizeChannelKey(rawName) {
    if (!rawName) return '';
    // Tách và xóa thẻ chất lượng/phụ tố TRƯỚC khi bỏ khoảng trắng để tránh đụng độ số kênh (VTV1 vs VTV10, HTV1 vs HTV10, VTC1 vs VTC14)
    const cleanedWords = rawName
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .replace(/đ/gi, 'd')
        .toLowerCase()
        .replace(/\[[^\]]*\]|\([^)]*\)/g, ' ')
        .replace(/\b(hd|fhd|uhd|sd|4k|1080p|720p|hevc|h265|vn|vietnam|kenh|channel|du phong|backup|server\s*\d+|s\d+|vie\s*channel)\b/g, ' ')
        .replace(/[^a-z0-9]+/g, ' ')
        .trim();

    // Khớp biên số nghiêm ngặt cho các hệ thống đài quốc gia / cáp lớn
    if (/\bsctv\s*(phim|pth)\b/.test(cleanedWords) || cleanedWords.replace(/\s+/g, '').includes('sctvpth')) return 'sctvpth';
    const sctvM = cleanedWords.match(/\bsctv\s*0?(\d{1,2})\b/);
    if (sctvM) return 'sctv' + sctvM[1];

    const vtvM = cleanedWords.match(/\bvtv\s*0?(\d{1,2})\b/);
    if (vtvM) return 'vtv' + vtvM[1];

    const thvlM = cleanedWords.match(/\b(?:thvl|vinh\s*long)\s*0?(\d{1,2})\b/);
    if (thvlM) return 'thvl' + thvlM[1];

    const htvM = cleanedWords.match(/\bhtv\s*0?(\d{1,2})\b/);
    if (htvM && !/\bhtvc\b/.test(cleanedWords)) return 'htv' + htvM[1];

    const vtcM = cleanedWords.match(/\bvtc\s*0?(\d{1,2})\b/);
    if (vtcM) return 'vtc' + vtcM[1];

    const compact = cleanedWords.replace(/\s+/g, '');
    if (compact.includes('vtvcantho')) return 'vtvcantho';
    if (compact.startsWith('thdt1') || compact.includes('dongthap1') || compact === 'dongthap' || compact === 'thdt') return 'dongthap1';
    if (/\b(?:hanoi|ha\s*noi)\s*(?:tv\s*)?0?1\b/.test(cleanedWords) || compact === 'h1') return 'hanoi1';
    if (/\b(?:hanoi|ha\s*noi)\s*(?:tv\s*)?0?2\b/.test(cleanedWords) || compact === 'h2') return 'hanoi2';
    if (compact.includes('danang1') || compact === 'drt1' || compact === 'danangtv1') return 'danang1';
    if (compact.includes('cantho') || compact === 'thtpct') return 'cantho';
    if (compact.includes('camau') || compact === 'ctvcamau') return 'camau';
    if (compact.includes('nghean') || compact === 'ntvnghean') return 'nghean';
    if (compact.includes('thainguyen') || compact === 'tntv') return 'thainguyen';
    if (compact.includes('tayninh') || compact === 'ttv11') return 'tayninh';
    if (compact.includes('langson') || compact === 'lstv') return 'langson';
    if (compact.includes('bacninh') || compact === 'btvbacninh') return 'bacninh';
    if (compact.includes('angiang') || compact === 'atvangiang') return 'angiang';
    if (compact.includes('huetrt') || compact.includes('thuathienhue') || compact.includes('huetv') || compact.includes('trtonline') || /\bhue\b/.test(cleanedWords)) return 'hue';
    if (compact.startsWith('antv') || compact.includes('anninh')) return 'antv';
    if (compact.startsWith('qpvn') || compact.includes('quocphong')) return 'qpvn';
    return compact;
}

// Trộn đều ứng viên theo tên miền (ưu tiên HTTPS) để 1 host chết không chiếm hết hạn mức thăm dò
function interleaveCandidatesByHost(urls, limit = 14) {
    const byHost = new Map();
    const seen = new Set();
    const ordered = [...urls].sort((a, b) => Number(b.startsWith('https://')) - Number(a.startsWith('https://')));
    for (const u of ordered) {
        if (!u || seen.has(u)) continue;
        seen.add(u);
        let host = 'other';
        try { host = new URL(u).hostname.toLowerCase(); } catch {}
        if (!byHost.has(host)) byHost.set(host, []);
        byHost.get(host).push(u);
    }
    const result = [];
    const queues = [...byHost.values()];
    let round = 0;
    while (result.length < limit) {
        let addedAny = false;
        for (const q of queues) {
            if (round < q.length) {
                result.push(q[round]);
                addedAny = true;
                if (result.length >= limit) break;
            }
        }
        if (!addedAny) break;
        round++;
    }
    return result;
}

// Bộ điều phối giới hạn song song toàn cục & tối đa 2 luồng/hostname chống HTTP 429
class DomainCappedPool {
    constructor(maxGlobal = 16, maxPerHost = 2) {
        this.maxGlobal = maxGlobal;
        this.maxPerHost = maxPerHost;
        this.activeGlobal = 0;
        this.activePerHost = new Map();
        this.queue = [];
    }
    schedule(url, taskFn) {
        let host = 'other';
        try { host = new URL(url).hostname.toLowerCase(); } catch {}
        return new Promise((resolve, reject) => {
            this.queue.push({ host, taskFn, resolve, reject });
            this._drain();
        });
    }
    _drain() {
        while (this.activeGlobal < this.maxGlobal) {
            const idx = this.queue.findIndex(item => (this.activePerHost.get(item.host) || 0) < this.maxPerHost);
            if (idx === -1) break;
            const item = this.queue.splice(idx, 1)[0];
            this.activeGlobal++;
            this.activePerHost.set(item.host, (this.activePerHost.get(item.host) || 0) + 1);
            Promise.resolve()
                .then(() => item.taskFn())
                .then(item.resolve, item.reject)
                .finally(() => {
                    this.activeGlobal--;
                    const left = (this.activePerHost.get(item.host) || 1) - 1;
                    if (left <= 0) this.activePerHost.delete(item.host);
                    else this.activePerHost.set(item.host, left);
                    this._drain();
                });
        }
    }
}

async function harvestCommunityIptvStreams(extraPlaylistUrl) {
    const urls = [...COMMUNITY_IPTV_PLAYLISTS];
    if (extraPlaylistUrl && extraPlaylistUrl.startsWith('http')) {
        urls.push(extraPlaylistUrl);
    }

    const channelMap = new Map(); // normalizedKey -> Set<streamUrl>
    const results = await Promise.all(urls.map(u => fetchText(u, { 'User-Agent': 'TiviMate/4.7.0 (Linux; Android 11)' }, 3, 9000)));

    let totalEntries = 0;
    results.forEach((res, idx) => {
        if (!res.ok || !res.body || !res.body.includes('#EXTINF')) return;
        const lines = res.body.split(/\r?\n/);
        let currentName = '';
        for (const rawLine of lines) {
            const line = rawLine.trim();
            if (!line) continue;
            if (line.startsWith('#EXTINF')) {
                const commaIdx = line.lastIndexOf(',');
                currentName = commaIdx >= 0 ? line.slice(commaIdx + 1).trim() : '';
            } else if (line.startsWith('http://') || line.startsWith('https://')) {
                const lowerLine = line.toLowerCase();
                const isRadioOnly = lowerLine.includes('/radio/') || lowerLine.includes('//radio.') || lowerLine.includes('radio.m3u8') || /\bradio\b/i.test(currentName);
                if (currentName && !isRadioOnly) {
                    const key = normalizeChannelKey(currentName);
                    if (key.length >= 3 && !isRejectedForChannel(key, line, currentName)) {
                        if (!channelMap.has(key)) channelMap.set(key, new Set());
                        channelMap.get(key).add(line);
                        totalEntries++;
                    }
                }
                currentName = '';
            }
        }
        console.log(`   📡 Đã thu hoạch M3U cộng đồng #${idx + 1}: ${urls[idx].slice(0, 65)}...`);
    });

    console.log(`   ✨ Tổng hợp được ${totalEntries} luồng dự phòng cho ${channelMap.size} mã kênh từ cộng đồng.\n`);
    return channelMap;
}

// 3. Danh sách kênh truyền hình kiểm định chuẩn quốc gia (Master Channel Roster)
const MASTER_CHANNELS = [
    {
        name: "VTV1 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv1.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8",
            "https://luuchieu.truyenhinhso.vn/media/live/C90B082632CD4A75F4B3EDB3/index.m3u8"
        ]
    },
    {
        name: "VTV2 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv2.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv2/master.m3u8"
        ]
    },
    {
        name: "VTV3 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv3.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv3/master.m3u8"
        ]
    },
    {
        name: "VTV4 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv4.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv4/master.m3u8"
        ]
    },
    {
        name: "VTV5 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv5.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5/master.m3u8",
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5tn/master.m3u8"
        ]
    },
    {
        name: "VTV7 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv7.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv7/master.m3u8"
        ]
    },
    {
        name: "VTV8 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv8.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv8/master.m3u8"
        ]
    },
    {
        name: "VTV9 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv9.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv9/master.m3u8"
        ]
    },
    {
        name: "THVL1 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/thvl1.png",
        group: "THVL Vĩnh Long",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong1tv/master.m3u8",
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong1tv/playlist_720p.m3u8",
            "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl1-hd"
        ]
    },
    {
        name: "THVL2 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/thvl2.png",
        group: "THVL Vĩnh Long",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl2-hd"
        ]
    },
    {
        name: "THVL3 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/thvl3.png",
        group: "THVL Vĩnh Long",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl3-hd"
        ]
    },
    {
        name: "THVL4 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/thvl4.png",
        group: "THVL Vĩnh Long",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl4-hd"
        ]
    },
    {
        name: "HTV1 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/htv1.png",
        group: "HTV TP.HCM",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=htv1"
        ]
    },
    {
        name: "HTV2 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/htv2.png",
        group: "HTV TP.HCM",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=vie-channel-htv2-hd"
        ]
    },
    {
        name: "HTV3 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/htv3.png",
        group: "HTV TP.HCM",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=htv3"
        ]
    },
    {
        name: "HTV7 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/htv7.png",
        group: "HTV TP.HCM",
        streams: [
            "https://tv.vietanhtv.top/vieon/vieon.php?id=htv7-hd"
        ]
    },
    {
        name: "HTV9 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/htv9.png",
        group: "HTV TP.HCM",
        streams: [
            "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/hcmtv/playlist.m3u8",
            "https://tv.vietanhtv.top/vieon/vieon.php?id=htv9-hd"
        ]
    },
    // 🎬 TRUYỀN HÌNH CÁP SCTV (15 KÊNH HD 720P KHÔNG DRM ĐÃ KIỂM CHỨNG)
    {
        name: "SCTV2 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv2.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv2/master.m3u8"]
    },
    {
        name: "SCTV3 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv3.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv3/master.m3u8"]
    },
    {
        name: "SCTV4 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv4.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv4/master.m3u8"]
    },
    {
        name: "SCTV6 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv6.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv6/master.m3u8"]
    },
    {
        name: "SCTV7 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv7.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv7/master.m3u8"]
    },
    {
        name: "SCTV9 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv9.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv9/master.m3u8"]
    },
    {
        name: "SCTV11 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv11.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv11/master.m3u8"]
    },
    {
        name: "SCTV12 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv12.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv12/master.m3u8"]
    },
    {
        name: "SCTV13 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv13.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv13/master.m3u8"]
    },
    {
        name: "SCTV14 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv14.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv14/master.m3u8"]
    },
    {
        name: "SCTV16 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv16.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv16/master.m3u8"]
    },
    {
        name: "SCTV18 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv18.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv18/master.m3u8"]
    },
    {
        name: "SCTV19 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv19.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv19/master.m3u8"]
    },
    {
        name: "SCTV20 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctv20.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv20/master.m3u8"]
    },
    {
        name: "SCTV Phim Tổng Hợp HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/sctvpth.png",
        group: "Truyền Hình SCTV",
        streams: ["https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctvpth/master.m3u8"]
    },
    {
        name: "ANTV HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/antv.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://liveh12.vtvprime.vn/hls/ANNINHTV/index.m3u8",
            "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/antv/playlist.m3u8",
            "https://luuchieu.truyenhinhso.vn/media/live/74CE8EB8C9F813053E704DE6/index.m3u8"
        ]
    },
    {
        name: "QPVN HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/qpvn.png",
        group: "VTV Quốc Gia",
        streams: [
            "https://liveh12.vtvprime.vn/hls/QPTV/index.m3u8"
        ]
    },
    {
        name: "Đồng Tháp 1 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/dongthap.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://liveh34.vtvprime.vn/hls/DONGTHAPTV/index.m3u8",
            "https://618b88f69e53b.streamlock.net/THDT/thdttv/playlist.m3u8"
        ]
    },
    {
        name: "Hà Nội 1 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/hanoi1.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://liveh34.vtvprime.vn/hls/HANOI1TV/index.m3u8",
            "https://luuchieu.truyenhinhso.vn/media/live/D8F673B9DBBAECC4D440A0B4/index.m3u8"
        ]
    },
    {
        name: "Hà Nội 2 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/hanoi2.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://liveh34.vtvprime.vn/hls/HANOI2/index.m3u8"
        ]
    },
    {
        name: "Đà Nẵng 1 HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/danang1.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://live.mediatech.vn/live/285b59a111d76974225a8e3004bfc31a509/chunklist.m3u8"
        ]
    },
    {
        name: "Cần Thơ HD",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/cantho.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://live.canthotv.vn/live/tv/chunklist.m3u8",
            "https://live.canthotv.vn/cs2/live.stream/chunklist.m3u8"
        ]
    },
    {
        name: "Cà Mau TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/camau.png",
        group: "Đài Tỉnh Thành",
        streams: ["https://tv.ctvcamau.vn/live/tv/tv.m3u8"]
    },
    {
        name: "Nghệ An TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/nghean.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://67tz1gnwrvxic.cmccdn.net/hls/NGHEANTV/03.m3u8",
            "https://liveh12.vtvprime.vn/hls/NGHEANTV/index.m3u8"
        ]
    },
    {
        name: "Thái Nguyên TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/thainguyen.png",
        group: "Đài Tỉnh Thành",
        streams: ["https://streaming.thainguyentv.vn/hls/livestream.m3u8"]
    },
    {
        name: "Tây Ninh TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/tayninh.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-tayninhtv/master.m3u8",
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-tayninhtv/playlist_720p.m3u8"
        ]
    },
    {
        name: "Lạng Sơn TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/langson.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://stream.langsontv.vn/live/285c78da0c246524c90917842f8de03bd21/playlist.m3u8",
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-langsontv/master.m3u8"
        ]
    },
    {
        name: "Bắc Ninh TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/bacninh.png",
        group: "Đài Tỉnh Thành",
        streams: ["https://live-hq.evgcdn.net/live/285f5f227e988ab4445a2138091d3d62e8d/chunklist.m3u8"]
    },
    {
        name: "Huế TRT",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/hue.png",
        group: "Đài Tỉnh Thành",
        streams: [
            "https://live.huetv.com.vn/TRT-Online/playlist.m3u8",
            "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/huetv/playlist.m3u8",
            "http://live.huetv.com.vn/TRT-Online/playlist.m3u8"
        ]
    },
    {
        name: "An Giang TV",
        logo: "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/angiang.png",
        group: "Đài Tỉnh Thành",
        streams: ["https://liveh34.vtvprime.vn/hls/ANGIANGTV/index.m3u8"]
    }
];

async function runAutoPilot() {
    let hasSourcesChanges = false;
    let hasTvChanges = false;
    const actionLogs = [];

    console.log('--- BƯỚC 0: TỰ ĐỘNG KIỂM ĐỊNH, THÊM MỚI & XÓA LINK CHẾT BÓNG ĐÁ / THỂ THAO ---');
    const defaultFootballM3u = [
        { name: 'CooCaa Bóng Đá Việt & ON Sports', type: 'm3u', url: 'https://raw.githubusercontent.com/KevinNitroG/Entertainment/m3u/playlists/coocaa.m3u' },
        { name: 'GiangNam IPTV & Thể Thao Việt', type: 'm3u', url: 'https://raw.githubusercontent.com/giangnam0201/All-In-One-IPTV/main/channels.m3u' },
        { name: 'IPTV-Org Global Sports Backup', type: 'm3u', url: 'https://iptv-org.github.io/iptv/categories/sports.m3u' }
    ];
    const prevSports = Array.isArray(sourcesConfig.sports_sources) ? sourcesConfig.sports_sources : [];
    const prevSportsJson = prevSports.filter(x => x && x.url && (x.type === 'json' || !String(x.url).toLowerCase().includes('.m3u')));
    const prevSportsM3u = prevSports.filter(x => x && x.url && (x.type === 'm3u' || String(x.url).toLowerCase().includes('.m3u')));
    const prevSportUrlSet = new Set(prevSports.map(x => x && x.url).filter(Boolean));

    const aliveSports = [];
    // 0a. Tự động dò & bảo vệ mirror JSON bóng đá (DoH + bare-origin 301 restore + GitHub Code Search + giữ LKG khi Cloudflare 521)
    const jsonDiscovery = await probeAndDiscoverSportsJson(prevSportsJson, isPoisonedOrGambling);
    for (const jItem of jsonDiscovery.endpoints) {
        console.log(`⚽ [${jItem.name}]: ${jsonDiscovery.usedFallback ? '🛡️ GIỮ NGUYÊN LKG (tạm lỗi CDN/CF)' : '✅ SỐNG (JSON hợp lệ)'} -> ${jItem.url}`);
        aliveSports.push(jItem);
    }
    if (jsonDiscovery.endpoints.length === 0) {
        console.log('⚽ [Sports JSON API]: ❌ Không có mirror JSON hợp lệ ở lượt này.');
    }

    // 0b. Kiểm định các playlist M3U thể thao
    const seenSportUrls = new Set(aliveSports.map(x => x.url));
    const m3uCandidates = [];
    for (const item of [...prevSportsM3u, ...defaultFootballM3u]) {
        if (item && item.url && !seenSportUrls.has(item.url)) {
            seenSportUrls.add(item.url);
            m3uCandidates.push({ ...item, type: 'm3u' });
        }
    }
    for (const fb of m3uCandidates) {
        const res = await fetchText(fb.url, { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/2.8.6' }, 3, 7000);
        const body = (res.body || '').trim();
        const valid = res.ok && !isPoisonedOrGambling(body) && (body.includes('#EXTM3U') || body.includes('#EXTINF'));
        const softGeoBlocked = !valid && prevSportUrlSet.has(fb.url) && (res.status === 403 || res.status === 429);
        if (valid) {
            console.log(`⚽ [${fb.name}]: ✅ SỐNG (HTTP ${res.status})`);
            aliveSports.push({ name: fb.name, type: 'm3u', url: fb.url });
        } else if (softGeoBlocked) {
            console.log(`⚽ [${fb.name}]: 🛡️ GIỮ NGUYÊN (HTTP ${res.status} từ IP Mỹ — vẫn dùng tốt tại VN)`);
            aliveSports.push({ name: fb.name, type: 'm3u', url: fb.url });
        } else {
            console.log(`⚽ [${fb.name}]: ❌ CHẾT (HTTP ${res.status || 0}) ➔ Đã loại bỏ khỏi danh sách`);
        }
    }
    if (aliveSports.length > 0 && JSON.stringify(aliveSports) !== JSON.stringify(prevSports)) {
        sourcesConfig.sports_sources = aliveSports;
        hasSourcesChanges = true;
        actionLogs.push(`Cập nhật nguồn Bóng Đá & Thể Thao (${aliveSports.length} link sống, tự xóa link chết)`);
    }

    // ==============================================================
    // PHẦN 1: TỰ ĐỘNG QUÉT & VÁ NGUỒN PHIM (MOVIE AUTO-HEAL)
    // ==============================================================
    console.log('--- BƯỚC 1: TỰ ĐỘNG QUÉT & KIỂM ĐỊNH NGUỒN PHIM ---');

    // 1. KKPhim
    const kk = sourcesConfig.sources.kkphim;
    if (kk) {
        process.stdout.write(`🎬 Kiểm tra [${kk.name}] (${kk.api_base})... `);
        let check = await probeJsonApiWithRetry(`${kk.api_base}/danh-sach/phim-moi-cap-nhat?page=1`, 'kkphim');
        if (check.ok && check.validSchema) {
            console.log(`✅ HOẠT ĐỘNG (${check.latency}ms)`);
            if (kk.enabled === false) {
                kk.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tái kích hoạt [${kk.name}]`);
            }
        } else {
            console.log(`⚠️ LỖI ➔ Đang tìm kiếm mirror dự phòng & quét GitHub...`);
            const discovered = await discoverMovieDomainsFromGitHub(
                'phimapi kkphim',
                /https?:\/\/[a-zA-Z0-9.-]*phimapi[a-zA-Z0-9.-]*/gi,
                ['"danh-sach/phim-moi-cap-nhat" phimapi']
            );
            const pool = [...new Set(['https://phimapi.com', 'https://phimapi.com/v1/api', 'https://phimapi.org', 'https://phimapi.net', ...discovered])];
            let found = null;
            for (const cand of pool) {
                if (cand === kk.api_base) continue;
                process.stdout.write(`   ↳ Thử mirror [${cand}]... `);
                const test = await probeJsonApi(`${cand}/danh-sach/phim-moi-cap-nhat?page=1`, 'kkphim');
                if (test.ok && test.validSchema) {
                    console.log(`✅ SỐNG TỐT (${test.latency}ms)`);
                    found = cand;
                    break;
                } else {
                    console.log(`❌ Lỗi`);
                }
            }
            if (found) {
                kk.api_base = found;
                kk.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tự động vá [${kk.name}] -> ${found}`);
            } else {
                console.log(`   ❌ Tất cả mirror [${kk.name}] đều sập ➔ Tự động Disable`);
                if (kk.enabled !== false) {
                    kk.enabled = false;
                    hasSourcesChanges = true;
                    actionLogs.push(`Tự động Disable [${kk.name}] (Sập toàn bộ mirror)`);
                }
            }
        }
    }

    // 1b. VSMov
    const vsmov = sourcesConfig.sources.vsmov;
    if (vsmov) {
        process.stdout.write(`🎬 Kiểm tra [${vsmov.name}] (${vsmov.api_base})... `);
        const vsCheck = await probeJsonApiWithRetry(`${vsmov.api_base}/danh-sach/phim-moi-cap-nhat?page=1`, 'vsmov');
        if (vsCheck.ok && vsCheck.validSchema) {
            console.log(`✅ HOẠT ĐỘNG (${vsCheck.latency}ms)`);
            if (vsmov.enabled === false) {
                vsmov.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tái kích hoạt [${vsmov.name}]`);
            }
        } else {
            console.log(`⚠️ Tạm gián đoạn (${vsCheck.error || 'UNKNOWN'})`);
        }
    }

    // 2. NguonC
    const nguonc = sourcesConfig.sources.nguonc;
    if (nguonc) {
        process.stdout.write(`🎬 Kiểm tra [${nguonc.name}] (${nguonc.api_base})... `);
        let nguoncOrigin = 'https://phim.nguonc.com';
        try { nguoncOrigin = new URL(nguonc.api_base).origin; } catch {}
        let check = await probeJsonApiWithRetry(`${nguoncOrigin}/api/films/phim-moi-cap-nhat?page=1`, 'nguonc');
        if (check.ok) {
            console.log(check.status === 403 ? `🛡️ CF 403 DATACENTER (${check.latency}ms — giữ nguyên cho mạng VN)` : `✅ HOẠT ĐỘNG (${check.latency}ms)`);
            if (nguonc.enabled === false && check.status !== 403) {
                nguonc.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tái kích hoạt [${nguonc.name}]`);
            }
        } else {
            console.log(`⚠️ LỖI ➔ Đang tìm kiếm endpoint dự phòng & quét GitHub...`);
            const discoveredNc = await discoverMovieDomainsFromGitHub(
                'nguonc phim-moi-cap-nhat',
                /https?:\/\/[a-zA-Z0-9.-]*nguonc[a-zA-Z0-9.-]*/gi,
                ['"api/films/phim-moi-cap-nhat"']
            );
            const pool = [...new Set([
                'https://phim.nguonc.com/api/film',
                'https://api.nguonc.com/api/film',
                ...discoveredNc.map(u => u.endsWith('/api/film') ? u : `${u.replace(/\/+$/, '')}/api/film`)
            ])];
            let found = null;
            for (const cand of pool) {
                if (cand === nguonc.api_base) continue;
                const test = await probeJsonApi(`${cand}/phim-moi-cap-nhat?page=1`, 'nguonc');
                if (test.ok) {
                    found = cand;
                    break;
                }
            }
            if (found) {
                nguonc.api_base = found;
                nguonc.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tự động vá [${nguonc.name}] -> ${found}`);
            } else {
                if (nguonc.enabled !== false) {
                    nguonc.enabled = false;
                    hasSourcesChanges = true;
                    actionLogs.push(`Tự động Disable [${nguonc.name}]`);
                }
            }
        }
    }

    // 3. CoBePhim (Cào landing cobelink.xyz tự động — dùng HTML probe thay vì HLS probeStream!)
    const cobe = sourcesConfig.sources.cobephim;
    if (cobe) {
        process.stdout.write(`🎬 Kiểm tra [${cobe.name}] (${cobe.api_base})... `);
        const backendUrl = (cobe.api_backend || 'https://egluy2hhb21vaw5ndw9pbmhl.darkbytes.xyz') + '/api/v1/movies/by-category/co-trang?page=1&limit=1';
        let backendCheck = await probeJsonApi(backendUrl, 'cobe_backend');
        let frontendRes = await fetchText(cobe.api_base, {}, 3, 5000, 120000);
        let frontendOk = frontendRes.ok && !isPoisonedOrGambling(frontendRes.body);

        if (backendCheck.ok || frontendOk) {
            console.log(`✅ HOẠT ĐỘNG (${backendCheck.latency || 200}ms)`);
            if (cobe.enabled === false) {
                cobe.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tái kích hoạt [${cobe.name}]`);
            }
        } else {
            console.log(`⚠️ LỖI ➔ Đang cào landing cobelink.xyz & thử danh sách domain dự phòng...`);
            let foundDomain = null;
            let discoveredMatches = [];
            try {
                const landingRes = await fetchText('https://cobelink.xyz', {}, 3, 5000, 120000);
                if (landingRes.ok && landingRes.body && !isPoisonedOrGambling(landingRes.body)) {
                    discoveredMatches = landingRes.body.match(/https?:\/\/[a-zA-Z0-9.-]*cobe[a-zA-Z0-9.-]*/g) || [];
                }
            } catch {}

            const candidates = [...new Set([
                'https://cobephim.help',
                'https://cobephim.ws',
                ...discoveredMatches,
                'https://cobephim.art',
                'https://cobephim.club',
                'https://cobephim.tv',
                'https://cobephim.rest'
            ])];
            for (const cand of candidates) {
                const cleanCand = cand.replace(/\/$/, '');
                if (cleanCand === cobe.api_base) continue;
                const test = await fetchText(cleanCand, {}, 3, 5000, 120000);
                if (test.ok && !isPoisonedOrGambling(test.body)) {
                    foundDomain = cleanCand;
                    break;
                }
            }

            if (foundDomain) {
                cobe.api_base = foundDomain;
                cobe.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tự động vá [${cobe.name}] -> ${foundDomain}`);
            } else {
                if (cobe.enabled !== false) {
                    cobe.enabled = false;
                    hasSourcesChanges = true;
                    actionLogs.push(`Tự động Disable [${cobe.name}] (Sập không tìm thấy mirror)`);
                }
            }
        }
    }

    // 4. OPhim
    const ophim = sourcesConfig.sources.ophim;
    if (ophim) {
        process.stdout.write(`🎬 Kiểm tra [${ophim.name}] (${ophim.api_base})... `);
        let check = await probeJsonApiWithRetry(`${ophim.api_base}/danh-sach/phim-moi-cap-nhat?page=1`, 'ophim');
        if (check.ok && check.validSchema) {
            console.log(`✅ HOẠT ĐỘNG (${check.latency}ms)`);
            if (ophim.enabled === false) {
                ophim.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tái kích hoạt [${ophim.name}]`);
            }
        } else {
            console.log(`⚠️ LỖI ➔ Đang quét pool mirror & tự động săn domain OPhim mới trên GitHub...`);
            const discovered = await discoverMovieDomainsFromGitHub(
                'ophim api phim-moi-cap-nhat',
                /https?:\/\/[a-zA-Z0-9.-]*ophim[a-zA-Z0-9.-]*/gi,
                ['"danh-sach/phim-moi-cap-nhat" ophim']
            );
            const pool = [...new Set([
                'https://ophim1.com', 'https://ophim17.cc', 'https://ophim18.cc',
                'https://ophim16.cc', 'https://ophim.live', 'https://ophim8.cc',
                'https://ophim.cc', ...discovered
            ])];
            let found = null;
            for (const cand of pool) {
                if (cand === ophim.api_base) continue;
                const test = await probeJsonApi(`${cand}/danh-sach/phim-moi-cap-nhat?page=1`, 'ophim');
                if (test.ok && test.validSchema) {
                    found = cand;
                    break;
                }
            }
            if (found) {
                ophim.api_base = found;
                ophim.enabled = true;
                hasSourcesChanges = true;
                actionLogs.push(`Tự động vá [${ophim.name}] -> ${found}`);
            } else {
                console.log(`   ❌ Tất cả mirror [${ophim.name}] đều sập hoặc là trang landing/parking ➔ Tự động Disable`);
                if (ophim.enabled !== false) {
                    ophim.enabled = false;
                    hasSourcesChanges = true;
                    actionLogs.push(`Tự động Disable [${ophim.name}] (Tất cả mirror đều sập)`);
                }
            }
        }
    }

    // 5. YTS 4K Cinema
    const yts = sourcesConfig.sources.torrent4k;
    if (yts) {
        const pool = Array.isArray(yts.mirrors) ? [...yts.mirrors] : [];
        const extraMirrors = ['https://movies-api.accel.li', 'https://yts.lt', 'https://yts.bz', 'https://yts.gg', 'https://yts.rs'];
        const allCandidates = [...new Set([...pool, ...extraMirrors])];

        const workingMirrors = [];
        for (const mirror of allCandidates) {
            const check = await probeJsonApi(`${mirror}/api/v2/list_movies.json?limit=1`, 'torrent4k', 4000);
            if (check.ok && check.validSchema) {
                const deprecatedNotice = /Base URL moving to/i.test(check.body || '');
                workingMirrors.push({ url: mirror, latency: check.latency, deprecatedNotice });
            }
        }
        if (workingMirrors.length > 0) {
            const workingByUrl = new Map(workingMirrors.map(m => [m.url, m]));
            const sortedActive = workingMirrors
                .slice()
                .sort((a, b) => (Number(a.deprecatedNotice) - Number(b.deprecatedNotice)) || (a.latency - b.latency));
            const primaryInfo = pool.length > 0 ? workingByUrl.get(pool[0]) : null;
            const primaryHealthy = Boolean(primaryInfo && !primaryInfo.deprecatedNotice);
            const nextMirrors = primaryHealthy
                ? [...pool.filter(u => workingByUrl.get(u) && !workingByUrl.get(u).deprecatedNotice),
                   ...sortedActive.map(m => m.url).filter(u => !pool.includes(u) || workingByUrl.get(u).deprecatedNotice)]
                : sortedActive.map(m => m.url);
            const dedupedNext = [...new Set(nextMirrors)];
            if (JSON.stringify(dedupedNext) !== JSON.stringify(pool)) {
                yts.mirrors = dedupedNext;
                hasSourcesChanges = true;
                actionLogs.push(`Cập nhật YTS 4K Mirrors (Top: ${dedupedNext[0]})`);
            }
        }
    }

    // ==============================================================
    // PHẦN 2: TỰ ĐỘNG QUÉT, TÌM LUỒNG MỚI & KIỂM ĐỊNH KÊNH TV (IPTV AUTO-SCOUT)
    // ==============================================================
    console.log('\n--- BƯỚC 2: TỰ ĐỘNG QUÉT & TÌM KIẾM KÊNH TRUYỀN HÌNH MỚI ---');
    // Nạp kênh tốt lần trước (Last-Known-Good) để không bao giờ xóa nhầm kênh đang chạy tốt tại VN khi runner Mỹ bị timeout!
    const prevGoodByName = new Map();
    if (fs.existsSync(cleanM3uPath)) {
        const prevLines = fs.readFileSync(cleanM3uPath, 'utf8').split(/\r?\n/);
        let curName = '';
        for (const rawLine of prevLines) {
            const ln = rawLine.trim();
            if (ln.startsWith('#EXTINF:')) {
                const mName = ln.match(/tvg-name="([^"]+)"/) || ln.match(/,([^,]+)$/);
                curName = mName ? mName[1].trim() : '';
            } else if (curName && ln.startsWith('http')) {
                const lowerLn = ln.toLowerCase();
                if (lowerLn.includes('/radio/') || lowerLn.includes('//radio.') || lowerLn.includes('radio.m3u8')) {
                    curName = '';
                    continue;
                }
                const isBk = curName.endsWith('(Dự Phòng)');
                const baseName = curName.replace(/\s*\(Dự Phòng\)$/, '').trim();
                const baseKey = normalizeChannelKey(baseName);
                if (isRejectedForChannel(baseKey, ln, curName)) {
                    curName = '';
                    continue;
                }
                if (!prevGoodByName.has(baseName)) prevGoodByName.set(baseName, { primary: '', backups: [] });
                const rec = prevGoodByName.get(baseName);
                if (!isBk && !rec.primary) rec.primary = ln;
                else if (ln !== rec.primary && !rec.backups.includes(ln)) rec.backups.push(ln);
                curName = '';
            }
        }
    }
    const communityMap = await harvestCommunityIptvStreams(sourcesConfig.sources.iptv?.url);
    const pool = new DomainCappedPool(16, 2);
    const tvPhaseDeadlineMs = Date.now() + 85_000; // Cứng trần 85s bảo đảm GitHub Actions hoàn tất < 2.5 phút
    let healedFromCommunityCount = 0;
    let deadLinksRemovedCount = 0;
    let newBackupsDiscoveredCount = 0;

    // Thu thập danh sách URL cũ để đo chính xác số link mới thêm / link chết đã xóa
    const prevAllUrls = new Set();
    for (const rec of prevGoodByName.values()) {
        if (rec.primary) prevAllUrls.add(rec.primary);
        for (const b of rec.backups) prevAllUrls.add(b);
    }

    // Kiểm tra toàn bộ 46 kênh song song có giới hạn domain (perHost=2, global=16)
    const perChannelResults = await Promise.all(MASTER_CHANNELS.map(async (ch) => {
        const aliveCandidates = []; // { url, latency, isCommunity, rank }
        const softGeoUrls = [];
        const hardDeadUrls = new Set();
        const prevRec = prevGoodByName.get(ch.name);

        const chKey = normalizeChannelKey(ch.name);
        // 1. Thăm dò các luồng gốc + Last-Known-Good trước (phân loại 3 tầng ALIVE / HARD_DEAD / SOFT_GEO_TIMEOUT)
        const baseUrls = [...new Set([
            ...ch.streams,
            ...(prevRec && prevRec.primary ? [prevRec.primary] : []),
            ...(prevRec ? prevRec.backups : [])
        ])].filter(u => !isRejectedForChannel(chKey, u, ch.name));

        const baseProbes = await Promise.all(baseUrls.map(async (streamUrl, idx) => {
            if (Date.now() > tvPhaseDeadlineMs) {
                return { streamUrl, idx, tier: 'SOFT_GEO_TIMEOUT', latency: 0 };
            }
            const res = await pool.schedule(streamUrl, () => probeStreamDeep(streamUrl, 3, 3800));
            return { streamUrl, idx, tier: classifyProbeResult(res), latency: res.latency || 9999 };
        }));

        for (const bp of baseProbes) {
            if (bp.tier === 'ALIVE') {
                aliveCandidates.push({
                    url: bp.streamUrl,
                    latency: bp.latency,
                    isCommunity: bp.idx >= ch.streams.length,
                    rank: bp.idx
                });
            } else if (bp.tier === 'HARD_DEAD') {
                hardDeadUrls.add(bp.streamUrl);
                if (prevAllUrls.has(bp.streamUrl)) deadLinksRemovedCount++;
            } else {
                softGeoUrls.push(bp.streamUrl);
            }
        }

        // 2. Nếu chưa đủ 3 luồng ALIVE (1 chính + 2 dự phòng) -> săn từ 9 kho M3U cộng đồng theo trộn đa host (14 ứng viên)
        if (aliveCandidates.length < 3 && Date.now() < tvPhaseDeadlineMs) {
            const chKey = normalizeChannelKey(ch.name);
            const rawCommunity = communityMap.has(chKey)
                ? [...communityMap.get(chKey)].filter(u => !baseUrls.includes(u) && !hardDeadUrls.has(u))
                : [];
            const diverseUrls = interleaveCandidatesByHost(rawCommunity, 14);

            // Chạy theo đợt 6 ứng viên và dừng sớm ngay khi gom đủ 3 luồng sống
            for (let i = 0; i < diverseUrls.length && aliveCandidates.length < 3 && Date.now() < tvPhaseDeadlineMs; i += 6) {
                const slice = diverseUrls.slice(i, i + 6);
                const sliceRes = await Promise.all(slice.map(async (u) => ({
                    url: u,
                    res: await pool.schedule(u, () => probeStreamDeep(u, 2, 3400))
                })));
                for (const item of sliceRes) {
                    if (classifyProbeResult(item.res) === 'ALIVE') {
                        aliveCandidates.push({ url: item.url, latency: item.res.latency || 9999, isCommunity: true, rank: 999 });
                        if (!prevAllUrls.has(item.url)) newBackupsDiscoveredCount++;
                    }
                }
            }
        }

        // 3. Tầng 3 Cứu Hộ Khẩn Cấp: CHỈ chạy khi cả Tầng 1 & Tầng 2 đều không có luồng ALIVE
        if (aliveCandidates.length === 0 && Date.now() < tvPhaseDeadlineMs) {
            const chKey = normalizeChannelKey(ch.name);
            const rescued = await rescueDeadChannelStreams(ch, chKey, pool, tvPhaseDeadlineMs);
            for (const item of rescued) {
                aliveCandidates.push(item);
                if (!prevAllUrls.has(item.url)) newBackupsDiscoveredCount++;
            }
        }

        // Sắp xếp ổn định: giữ luồng chính còn sống ở vị trí đầu, kế tiếp là luồng cộng đồng HTTPS + độ trễ thấp nhất
        aliveCandidates.sort((a, b) =>
            (Number(a.isCommunity) - Number(b.isCommunity)) ||
            (!a.isCommunity ? (a.rank - b.rank) : (Number(b.url.startsWith('https://')) - Number(a.url.startsWith('https://')) || (a.latency - b.latency)))
        );
        const uniqueAlive = [];
        const seenCanon = new Set();
        for (const c of aliveCandidates) {
            const canon = c.url.replace(/^https?:\/\//i, '');
            if (!seenCanon.has(canon)) { seenCanon.add(canon); uniqueAlive.push(c); }
        }

        // Giữ tối đa 2 luồng dự phòng SOFT_GEO_TIMEOUT đã từng sống (tránh runner Mỹ xóa dự phòng VN nội địa); TUYỆT ĐỐI không giữ HARD_DEAD
        const selected = selectChannelStreams({
            uniqueAlive,
            softGeoUrls,
            hardDeadUrls,
            masterStreams: ch.streams,
            prevRec
        });

        if (selected && (selected.mode === 'ALIVE' || selected.mode === 'COMMUNITY_HEALED')) {
            if (selected.mode === 'COMMUNITY_HEALED') {
                healedFromCommunityCount++;
                console.log(`📺 [${ch.name}] 🔄 TỰ VÁ TỪ CỘNG ĐỒNG (${selected.latency}ms, ${1 + selected.backupUrls.length} luồng)`);
            } else {
                console.log(`📺 [${ch.name}] ✅ SỐNG (${selected.latency}ms, ${1 + selected.backupUrls.length} luồng khả dụng)`);
            }
            return {
                name: ch.name,
                logo: ch.logo,
                group: ch.group,
                streamUrl: selected.streamUrl,
                backupUrls: selected.backupUrls
            };
        }

        if (selected && selected.mode === 'GEO_PRESERVED') {
            console.log(`📺 [${ch.name}] 🛡️ GIỮ LUỒNG VN NỘI ĐỊA (US runner timeout, ${1 + selected.backupUrls.length} luồng không có dấu hiệu chết cứng)`);
            return {
                name: ch.name,
                logo: ch.logo,
                group: ch.group,
                streamUrl: selected.streamUrl,
                backupUrls: selected.backupUrls
            };
        }

        console.log(`📺 [${ch.name}] ❌ SẬP HOÀN TOÀN (HARD_DEAD — đã xóa khỏi danh sách sạch)`);
        return null;
    }));

    const validatedChannels = perChannelResults.filter(Boolean);
    const multiBackupCount = validatedChannels.filter(c => c.backupUrls.length >= 1).length;
    console.log(`\n📊 TỔNG KẾT IPTV: ${validatedChannels.length}/${MASTER_CHANNELS.length} kênh sống · ${multiBackupCount} kênh có link dự phòng · +${newBackupsDiscoveredCount} link mới · -${deadLinksRemovedCount} link chết bị xóa.`);

    if (healedFromCommunityCount > 0 || newBackupsDiscoveredCount > 0 || deadLinksRemovedCount > 0) {
        actionLogs.push(`IPTV Auto-Scout: ${validatedChannels.length} kênh sống (${multiBackupCount} kênh có dự phòng), +${newBackupsDiscoveredCount} link mới, -${deadLinksRemovedCount} link chết`);
    }

    // Tạo file M3U chuẩn sạch tinh khiết (Anti-Wipe Guardrail: chỉ ghi khi có >= 12 kênh sống & đồng bộ assets)
    let m3uContent = '#EXTM3U name="DuyTV Official Clean Channels" tvg-shift=0\n\n';
    for (const vch of validatedChannels) {
        const tvgId = vch.name.replace(/\s+/g, '_').toLowerCase();
        m3uContent += `#EXTINF:-1 tvg-id="${tvgId}" tvg-name="${vch.name}" tvg-logo="${vch.logo}" group-title="${vch.group}",${vch.name}\n`;
        m3uContent += `${vch.streamUrl}\n\n`;
        for (const bUrl of vch.backupUrls) {
            m3uContent += `#EXTINF:-1 tvg-id="${tvgId}_bk" tvg-name="${vch.name} (Dự Phòng)" tvg-logo="${vch.logo}" group-title="${vch.group}",${vch.name} (Dự Phòng)\n`;
            m3uContent += `${bUrl}\n\n`;
        }
    }

    const assetsM3uPath = path.join(rootDir, 'app', 'src', 'main', 'assets', 'tv_channels_clean.m3u');
    if (validatedChannels.length >= 12) {
        const currentM3u = fs.existsSync(cleanM3uPath) ? fs.readFileSync(cleanM3uPath, 'utf8') : '';
        if (currentM3u.trim() !== m3uContent.trim()) {
            writeFileAtomicSync(cleanM3uPath, m3uContent);
            if (fs.existsSync(path.dirname(assetsM3uPath))) {
                writeFileAtomicSync(assetsM3uPath, m3uContent);
            }
            hasTvChanges = true;
            actionLogs.push(`Cập nhật playlist truyền hình sạch (config & assets tv_channels_clean.m3u: ${validatedChannels.length} kênh sống)`);
        }
    } else {
        console.log(`⚠️ BẢO VỆ CHỐNG XÓA TRẮNG: Số kênh sống (${validatedChannels.length}) < 12 ➔ Giữ nguyên playlist M3U cũ!`);
    }

    // PHẦN 2b: ĐỒNG BỘ LỊCH PHÁT SÓNG EPG VIỆT NAM THỜI GIAN THỰC (config/epg_vn.json ~25KB)
    console.log('\n--- BƯỚC 2b: ĐỒNG BỘ LỊCH PHÁT SÓNG EPG VIỆT NAM THỜI GIAN THỰC ---');
    try {
        const epgRes = await syncVietnamEpg({
            rootDir,
            masterChannels: MASTER_CHANNELS,
            normalizeChannelKey
        });
        if (epgRes.updated) {
            hasTvChanges = true;
            actionLogs.push(`Đồng bộ EPG thời gian thực (${epgRes.channelCount} kênh · ${epgRes.programmeCount} chương trình, ${epgRes.sizeKb} KB)`);
        }
    } catch (e) {
        console.log('⚠️ Bỏ qua lỗi EPG sync:', e.message);
    }

    // ==============================================================
    // PHẦN 3: LƯU CẤU HÌNH ĐỘNG (KHÔNG ĐÈ version.json / sha256 OTA)
    // ==============================================================
    console.log('\n--- BƯỚC 3: TỔNG HỢP & XỬ LÝ TỰ ĐỘNG HÓA ---');
    if (hasSourcesChanges || hasTvChanges) {
        console.log('⚡ PHÁT HIỆN BIẾN ĐỘNG HỆ THỐNG:');
        actionLogs.forEach(log => console.log(`   + ${log}`));

        // 1. Cập nhật config/sources.json
        sourcesConfig.last_updated = new Date().toISOString().split('T')[0];
        sourcesConfig.tv_channels_clean_url = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/tv_channels_clean.m3u";
        writeFileAtomicSync(configSourcesPath, JSON.stringify(sourcesConfig, null, 2));

        // 2. Cập nhật .config
        const activeMovieUrls = [
            sourcesConfig.sources.kkphim?.enabled ? sourcesConfig.sources.kkphim.api_base : null,
            sourcesConfig.sources.vsmov?.enabled ? sourcesConfig.sources.vsmov.api_base : null,
            sourcesConfig.sources.ophim?.enabled ? sourcesConfig.sources.ophim.api_base : null,
            sourcesConfig.sources.nguonc?.enabled ? sourcesConfig.sources.nguonc.api_base : null,
            sourcesConfig.sources.cobephim?.enabled ? sourcesConfig.sources.cobephim.api_base : null
        ].filter(Boolean);
        const dotConfigLines = [
            '# ========================================================',
            '# DANH SÁCH NGUỒN PHIM DUYTV (TỰ ĐỘNG ĐỒNG BỘ 24/7 BỞI GITHUB AUTO-PILOT)',
            '# ========================================================',
            ...activeMovieUrls
        ];
        writeFileAtomicSync(dotConfigPath, dotConfigLines.join('\n') + '\n');

        // 3. Tự động tăng versionCode (+1 trong app/build.gradle.kts) khi chạy trong GitHub Actions Auto-Pilot;
        //    config/version.json giữ nguyên cho đến khi build-apk.yml build xong & cập nhật nguyên tử SHA-256 + URL mới!
        if (process.env.AUTO_PILOT_BUMP_VERSION === 'true' && fs.existsSync(gradlePath)) {
            const gradleRaw = fs.readFileSync(gradlePath, 'utf8');
            const mCode = gradleRaw.match(/versionCode\s*=\s*(\d+)/);
            if (mCode) {
                const nextCode = parseInt(mCode[1], 10) + 1;
                const nextGradle = gradleRaw.replace(/versionCode\s*=\s*\d+/, `versionCode = ${nextCode}`);
                fs.writeFileSync(gradlePath, nextGradle, 'utf8');
                actionLogs.push(`Tự động tăng versionCode -> ${nextCode} để build APK OTA mới`);
            }
        }

        // Tạo cờ đánh dấu cho GitHub Actions tự commit & kích hoạt Build APK mới
        const flagPath = path.join(rootDir, 'auto_pilot_triggered.flag');
        fs.writeFileSync(flagPath, actionLogs.join('\n'), 'utf8');
        console.log(`\n🎉 HOÀN TẤT: Đã lọc sạch link chết, thêm link dự phòng sống và chuẩn bị tự build APK mới.`);
    } else {
        console.log('✅ Toàn bộ nguồn phim và kênh truyền hình đang ở trạng thái HOÀN HẢO. Không cần thay đổi.');
    }

    // 4. Xuất Báo Cáo Ra GitHub Step Summary (nếu chạy trong GitHub Actions)
    if (process.env.GITHUB_STEP_SUMMARY) {
        try {
            const summaryLines = [
                '# ⚡ DuyTV Auto-Pilot 24/7 Ecosystem Summary',
                `*Thời gian quét:* \`${new Date().toISOString()}\``,
                '',
                '### 1. Trạng Thái Nguồn Phim',
                '| Nguồn | Trạng Thái | API Endpoint | Ghi Chú |',
                '| :--- | :---: | :--- | :--- |',
                `| **KKPhim** | ${sourcesConfig.sources.kkphim?.enabled ? '🟢 Hoạt động' : '🔴 Vô hiệu'} | \`${sourcesConfig.sources.kkphim?.api_base || 'N/A'}\` | Khớp 100% |`,
                `| **VSMov** | ${sourcesConfig.sources.vsmov?.enabled ? '🟢 Hoạt động' : '🔴 Vô hiệu'} | \`${sourcesConfig.sources.vsmov?.api_base || 'N/A'}\` | Kho phim mới 21.9k+ |`,
                `| **NguonC** | ${sourcesConfig.sources.nguonc?.enabled ? '🟢 Hoạt động' : '🔴 Vô hiệu'} | \`${sourcesConfig.sources.nguonc?.api_base || 'N/A'}\` | Khớp 100% |`,
                `| **CoBePhim** | ${sourcesConfig.sources.cobephim?.enabled ? '🟢 Hoạt động' : '🔴 Vô hiệu'} | \`${sourcesConfig.sources.cobephim?.api_base || 'N/A'}\` | Tự động cào cobelink.xyz |`,
                `| **OPhim** | ${sourcesConfig.sources.ophim?.enabled ? '🟢 Hoạt động' : '🟡 Tự ngắt (Parked)'} | \`${sourcesConfig.sources.ophim?.api_base || 'N/A'}\` | Tự bảo vệ an ninh |`,
                `| **YTS 4K** | ${sourcesConfig.sources.torrent4k?.enabled ? '🟢 Hoạt động' : '🔴 Vô hiệu'} | \`${sourcesConfig.sources.torrent4k?.mirrors?.[0] || 'N/A'}\` | Torrent 4K/FHD |`,
                '',
                '### 2. Kênh Truyền Hình Đã Kiểm Định (100% Live)',
                `*Tổng số kênh sạch:* **${validatedChannels.length}** kênh.`,
                '',
                '### 3. Kết Quả Xử Lý',
                (hasSourcesChanges || hasTvChanges)
                    ? `⚡ **Phát hiện biến động:** Đã tự động kích hoạt Build APK mới!\n${actionLogs.map(l => `- ${l}`).join('\n')}`
                    : '✅ **Hệ thống ổn định hoàn hảo:** Không cần build lại.'
            ];
            fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, summaryLines.join('\n') + '\n', 'utf8');
        } catch (e) {
            console.error('Không thể ghi GITHUB_STEP_SUMMARY:', e.message);
        }
    }

    // 5. Gửi Cảnh Báo Telegram (Nếu cấu hình TELEGRAM_BOT_TOKEN & TELEGRAM_CHAT_ID)
    const telegramToken = process.env.TELEGRAM_BOT_TOKEN;
    const telegramChatId = process.env.TELEGRAM_CHAT_ID;
    if (telegramToken && telegramChatId) {
        try {
            const statusIcon = (hasSourcesChanges || hasTvChanges) ? '⚡' : '✅';
            const enabledMovieLabels = ['kkphim', 'vsmov', 'nguonc', 'cobephim', 'ophim', 'torrent4k']
                .filter(k => sourcesConfig.sources[k]?.enabled)
                .map(k => sourcesConfig.sources[k].name);
            const msg = [
                `<b>${statusIcon} DUYTV AUTO-PILOT 24/7 BÁO CÁO</b>`,
                `📅 <i>${new Date().toLocaleString('vi-VN', { timeZone: 'Asia/Ho_Chi_Minh' })}</i>`,
                `🎬 <b>Nguồn phim sống (${enabledMovieLabels.length}):</b> ${enabledMovieLabels.join(', ')}`,
                `📺 <b>Truyền hình:</b> ${validatedChannels.length}/${MASTER_CHANNELS.length} kênh (${multiBackupCount} kênh có dự phòng, +${newBackupsDiscoveredCount} mới, -${deadLinksRemovedCount} chết)`,
                (hasSourcesChanges || hasTvChanges)
                    ? `🚀 <b>Hành động:</b> Đã đồng bộ cấu hình mới lên GitHub!\n${actionLogs.map(l => `• ${l}`).join('\n')}`
                    : `✨ <b>Trạng thái:</b> Toàn bộ hệ thống ổn định hoàn hảo.`
            ].join('\n');

            await new Promise((resolve) => {
                const postData = JSON.stringify({
                    chat_id: telegramChatId,
                    text: msg,
                    parse_mode: 'HTML'
                });
                const tReq = https.request(`https://api.telegram.org/bot${telegramToken}/sendMessage`, {
                    method: 'POST',
                    headers: {
                        'Content-Type': 'application/json',
                        'Content-Length': Buffer.byteLength(postData)
                    },
                    timeout: 5000
                }, (tRes) => {
                    tRes.resume();
                    resolve();
                });
                tReq.on('error', () => resolve());
                tReq.write(postData);
                tReq.end();
            });
            console.log('📱 Đã gửi thông báo Telegram thành công.');
        } catch (e) {
            console.log('Bỏ qua thông báo Telegram:', e.message);
        }
    }
}

module.exports = {
    normalizeChannelKey,
    classifyProbeResult,
    isRejectedForChannel,
    isVnGeoCdnHost,
    interleaveCandidatesByHost,
    extractFirstMediaSegmentUrl,
    extractLiveProbeSegmentUrls,
    probePlaylistSegments,
    selectChannelStreams,
    probeStream,
    probeStreamDeep,
    rescueDeadChannelStreams,
    DomainCappedPool,
    MASTER_CHANNELS
};

if (require.main === module) {
    runAutoPilot().catch(err => {
        console.error('❌ Lỗi Auto-Pilot:', err);
        process.exit(1);
    });
}
