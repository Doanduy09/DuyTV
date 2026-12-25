// [VERIFIED-GOLDEN: vn-realtime-epg-sync | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
const https = require('https');
const http = require('http');
const zlib = require('zlib');
const fs = require('fs');
const path = require('path');

const EPG_FEEDS = [
    'https://epgshare01.online/epgshare01/epg_ripper_VN1.xml.gz',
    'https://epg.pw/xmltv/epg_VN.xml.gz'
];

function decodeXmlEntities(str) {
    if (!str) return '';
    return String(str)
        .replace(/&amp;/g, '&')
        .replace(/&lt;/g, '<')
        .replace(/&gt;/g, '>')
        .replace(/&quot;/g, '"')
        .replace(/&#39;|&apos;/g, "'")
        .replace(/&#(\d+);/g, (_, n) => {
            const code = Number(n);
            return Number.isFinite(code) && code > 0 && code < 0x110000 ? String.fromCodePoint(code) : '';
        })
        .replace(/\s+/g, ' ')
        .trim();
}

// Chuyển đổi mốc thời gian chuẩn XMLTV ("20261216000000 -0600" hoặc "20261217190000 +0700") sang UTC epoch seconds
function parseXmltvTimeToEpochSec(raw) {
    if (!raw || typeof raw !== 'string') return null;
    const m = raw.trim().match(/^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})(?:\s*([+-])(\d{2})(\d{2}))?/);
    if (!m) return null;
    const year = Number(m[1]);
    const month = Number(m[2]) - 1;
    const day = Number(m[3]);
    const hour = Number(m[4]);
    const min = Number(m[5]);
    const sec = Number(m[6]);
    let utcMs = Date.UTC(year, month, day, hour, min, sec);
    if (m[7]) {
        const sign = m[7] === '-' ? -1 : 1;
        const offMin = Number(m[8]) * 60 + Number(m[9]);
        // local = utc + offset => utc = local - offset
        utcMs -= sign * offMin * 60 * 1000;
    }
    return Math.floor(utcMs / 1000);
}

function fetchXmlGz(url, maxRedirects = 3, timeoutMs = 12000, maxDecompressedBytes = 12 * 1024 * 1024) {
    return new Promise((resolve) => {
        if (!url || !url.startsWith('http') || maxRedirects < 0) return resolve('');
        const client = url.startsWith('https') ? https : http;
        let resolved = false;
        let hardTimer = null;
        const finish = (txt) => {
            if (resolved) return;
            resolved = true;
            if (hardTimer) clearTimeout(hardTimer);
            try { req.destroy(); } catch {}
            resolve(txt);
        };
        const req = client.get(url, {
            headers: {
                'User-Agent': 'DuyTV-AutoPilot-EPG/2.13.0',
                'Accept': '*/*'
            },
            timeout: timeoutMs
        }, (res) => {
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
                resolved = true;
                if (hardTimer) clearTimeout(hardTimer);
                try { req.destroy(); } catch {}
                try {
                    const nextUrl = new URL(res.headers.location, url).href;
                    return fetchXmlGz(nextUrl, maxRedirects - 1, timeoutMs, maxDecompressedBytes).then(resolve);
                } catch {
                    return resolve('');
                }
            }
            if (res.statusCode !== 200) return finish('');
            const isGz = url.toLowerCase().endsWith('.gz') ||
                String(res.headers['content-encoding'] || '').toLowerCase().includes('gzip') ||
                String(res.headers['content-type'] || '').toLowerCase().includes('gzip');
            const stream = isGz ? res.pipe(zlib.createGunzip()) : res;
            const chunks = [];
            let total = 0;
            stream.on('data', (chunk) => {
                total += chunk.length;
                if (total > maxDecompressedBytes) {
                    finish('');
                    return;
                }
                chunks.push(chunk);
            });
            stream.on('end', () => finish(Buffer.concat(chunks).toString('utf8')));
            stream.on('error', () => finish(''));
        });
        hardTimer = setTimeout(() => finish(''), timeoutMs + 1000);
        req.on('timeout', () => finish(''));
        req.on('error', () => finish(''));
    });
}

function buildCompactEpgFromXml(xmlText, allowedChannelKeys, normalizeChannelKey, nowSec = Math.floor(Date.now() / 1000)) {
    const channelIdToKey = new Map();
    const channelBlockRe = /<channel\s+[^>]*id="([^"]+)"[^>]*>([\s\S]*?)<\/channel>/gi;
    let cm;
    while ((cm = channelBlockRe.exec(xmlText)) !== null) {
        const xmlId = cm[1];
        const inner = cm[2];
        const nameMatch = inner.match(/<display-name[^>]*>([^<]+)<\/display-name>/i);
        const displayName = decodeXmlEntities(nameMatch ? nameMatch[1] : xmlId.replace(/\.vn$/i, '').replace(/\./g, ' '));
        const keyFromName = normalizeChannelKey(displayName);
        const keyFromId = normalizeChannelKey(xmlId.replace(/\.vn$/i, '').replace(/\./g, ' '));
        const matchedKey = allowedChannelKeys.has(keyFromName)
            ? keyFromName
            : (allowedChannelKeys.has(keyFromId) ? keyFromId : '');
        if (matchedKey) {
            channelIdToKey.set(xmlId, matchedKey);
        }
    }

    const windowStart = nowSec - 2 * 3600;
    const windowEnd = nowSec + 48 * 3600;
    const byKey = new Map(); // key -> Array<[startSec, stopSec, title]>

    const progRe = /<programme\s+([^>]+)>([\s\S]*?)<\/programme>/gi;
    let pm;
    while ((pm = progRe.exec(xmlText)) !== null) {
        const attrs = pm[1];
        const body = pm[2];
        const chM = attrs.match(/channel="([^"]+)"/i);
        if (!chM) continue;
        const normKey = channelIdToKey.get(chM[1]);
        if (!normKey) continue;

        const startM = attrs.match(/start="([^"]+)"/i);
        const stopM = attrs.match(/stop="([^"]+)"/i);
        if (!startM || !stopM) continue;

        const startSec = parseXmltvTimeToEpochSec(startM[1]);
        const stopSec = parseXmltvTimeToEpochSec(stopM[1]);
        if (!startSec || !stopSec || stopSec <= startSec) continue;
        if (stopSec < windowStart || startSec > windowEnd) continue;

        const titleM = body.match(/<title[^>]*>([^<]+)<\/title>/i);
        const title = decodeXmlEntities(titleM ? titleM[1] : '');
        if (!title) continue;

        if (!byKey.has(normKey)) byKey.set(normKey, []);
        byKey.get(normKey).push([startSec, stopSec, title.slice(0, 96)]);
    }

    const channelsObj = {};
    let totalProgrammes = 0;
    for (const key of [...byKey.keys()].sort()) {
        const sorted = byKey.get(key).sort((a, b) => a[0] - b[0]);
        const deduped = [];
        for (const item of sorted) {
            const last = deduped[deduped.length - 1];
            if (last && last[0] === item[0]) continue;
            deduped.push(item);
        }
        if (deduped.length > 0) {
            channelsObj[key] = deduped.slice(0, 80);
            totalProgrammes += channelsObj[key].length;
        }
    }

    return {
        updated_at: nowSec,
        channel_count: Object.keys(channelsObj).length,
        programme_count: totalProgrammes,
        channels: channelsObj
    };
}

function mergeEpgPayloads(payloads, existingChannelsObj = null, nowSec = Math.floor(Date.now() / 1000)) {
    const windowStart = nowSec - 2 * 3600;
    const windowEnd = nowSec + 48 * 3600;
    const candidatesByKey = new Map();

    const addCandidate = (key, list) => {
        if (!Array.isArray(list) || list.length === 0) return;
        const norm = list
            .filter(t => Array.isArray(t) && t.length >= 3 && Number.isFinite(t[0]) && Number.isFinite(t[1]) && t[1] > t[0] && t[1] >= windowStart && t[0] <= windowEnd && typeof t[2] === 'string' && t[2].trim())
            .sort((a, b) => a[0] - b[0]);
        const deduped = [];
        for (const item of norm) {
            const last = deduped[deduped.length - 1];
            if (last && last[0] === item[0]) continue;
            deduped.push(item);
        }
        const capped = deduped.slice(0, 80);
        if (capped.length === 0) return;
        if (!candidatesByKey.has(key)) candidatesByKey.set(key, []);
        candidatesByKey.get(key).push(capped);
    };

    for (const p of (payloads || [])) {
        if (!p || !p.channels || typeof p.channels !== 'object') continue;
        for (const [key, list] of Object.entries(p.channels)) {
            addCandidate(key, list);
        }
    }

    if (existingChannelsObj && typeof existingChannelsObj === 'object') {
        for (const [key, list] of Object.entries(existingChannelsObj)) {
            addCandidate(key, list);
        }
    }

    const channels = {};
    let totalProgrammes = 0;
    for (const key of [...candidatesByKey.keys()].sort()) {
        const cands = candidatesByKey.get(key);
        let best = cands[0];
        for (let i = 1; i < cands.length; i++) {
            const cur = cands[i];
            const bestEnd = best[best.length - 1][1];
            const curEnd = cur[cur.length - 1][1];
            if (curEnd > bestEnd || (curEnd === bestEnd && cur.length > best.length)) {
                best = cur;
            }
        }
        channels[key] = best.slice(0, 80);
        totalProgrammes += channels[key].length;
    }

    return {
        updated_at: nowSec,
        channel_count: Object.keys(channels).length,
        programme_count: totalProgrammes,
        channels
    };
}

async function syncVietnamEpg({ rootDir, masterChannels, normalizeChannelKey }) {
    const allowedKeys = new Set(masterChannels.map(c => normalizeChannelKey(c.name)).filter(Boolean));
    // Bổ sung các mã kênh thể thao / phổ biến bổ trợ
    ['htvthethao', 'vtvcantho', 'vtc1', 'vtc14'].forEach(k => allowedKeys.add(k));

    const outPath = path.join(rootDir, 'config', 'epg_vn.json');
    let existingChannels = null;
    try {
        if (fs.existsSync(outPath)) {
            const parsed = JSON.parse(fs.readFileSync(outPath, 'utf8'));
            if (parsed && parsed.channels && typeof parsed.channels === 'object') {
                existingChannels = parsed.channels;
            }
        }
    } catch {}

    const fetchResults = await Promise.all(
        EPG_FEEDS.map(async (feedUrl) => {
            try {
                const xml = await fetchXmlGz(feedUrl, 3, 12000);
                if (!xml || !xml.includes('<programme')) return null;
                const compact = buildCompactEpgFromXml(xml, allowedKeys, normalizeChannelKey);
                return { feedUrl, compact };
            } catch {
                return null;
            }
        })
    );
    const validFeeds = fetchResults.filter(Boolean);
    if (validFeeds.length === 0) {
        console.log('⚠️ EPG Sync: Không tải đủ lịch phát sóng thực tế -> giữ nguyên config/epg_vn.json cũ.');
        return { updated: false, channelCount: 0, programmeCount: 0 };
    }

    const bestPayload = mergeEpgPayloads(validFeeds.map(f => f.compact), existingChannels);
    const sourceUsed = validFeeds.map(f => f.feedUrl).join(' + ');

    if (!bestPayload || bestPayload.channel_count < 10 || bestPayload.programme_count < 100) {
        console.log('⚠️ EPG Sync: Không tải đủ lịch phát sóng thực tế -> giữ nguyên config/epg_vn.json cũ.');
        return { updated: false, channelCount: 0, programmeCount: 0 };
    }

    const serialized = JSON.stringify({
        updated_at: bestPayload.updated_at,
        source: sourceUsed,
        channels: bestPayload.channels
    });
    fs.writeFileSync(outPath, serialized + '\n', 'utf8');
    const sizeKb = (Buffer.byteLength(serialized, 'utf8') / 1024).toFixed(1);
    console.log(`📅 EPG Việt Nam thực tế: ✅ ${bestPayload.channel_count} kênh · ${bestPayload.programme_count} chương trình (${sizeKb} KB -> config/epg_vn.json)`);
    return {
        updated: true,
        channelCount: bestPayload.channel_count,
        programmeCount: bestPayload.programme_count,
        sizeKb: Number(sizeKb)
    };
}

module.exports = {
    decodeXmlEntities,
    parseXmltvTimeToEpochSec,
    buildCompactEpgFromXml,
    mergeEpgPayloads,
    syncVietnamEpg
};

if (require.main === module) {
    const { MASTER_CHANNELS, normalizeChannelKey } = require('./auto_pilot_sources');
    syncVietnamEpg({
        rootDir: path.join(__dirname, '..'),
        masterChannels: MASTER_CHANNELS,
        normalizeChannelKey
    }).catch(err => {
        console.error('❌ EPG sync lỗi:', err.message);
        process.exit(1);
    });
}
// [/VERIFIED-GOLDEN]
