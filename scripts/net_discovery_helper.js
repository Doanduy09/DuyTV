const dns = require('node:dns');
const fs = require('node:fs');
const http = require('node:http');
const https = require('node:https');
const net = require('node:net');

const DOH_CACHE_TTL_MS = 10 * 60 * 1000;
const DOH_ENDPOINTS = [
    { host: '1.1.1.1', path: '/dns-query', servername: 'cloudflare-dns.com' },
    { host: '8.8.8.8', path: '/resolve', servername: 'dns.google' }
];
const EXCLUDED_DISCOVERY_HOSTS = new Set([
    'localhost', '127.0.0.1', '0.0.0.0', 'example.com',
    'github.com', 'api.github.com', 'raw.githubusercontent.com',
    'githubusercontent.com', 'cdn.jsdelivr.net', 'jsdelivr.net'
]);
const SPORTS_DEFAULT_PATHS = {
    smart: '/api/matches/?has_commentator=true&page_size=50&ordering=smart',
    live: '/api/matches/?status=live&page_size=40'
};

const dohCache = new Map(); // hostname -> { ips: string[], expiresAt: number }
const dohInflight = new Map(); // hostname -> Promise<string[]>

let codeSearchBudget = 5;
let lastCodeSearchAt = 0;

function isBogusOrPrivateIp(ip) {
    if (!ip || typeof ip !== 'string') return true;
    const raw = ip.trim().toLowerCase();
    if (!raw) return true;

    // Handle IPv4-mapped IPv6 addresses (e.g. ::ffff:127.0.0.1)
    if (raw.startsWith('::ffff:')) {
        const mapped = raw.slice(7);
        if (net.isIPv4(mapped)) return isBogusOrPrivateIp(mapped);
    }

    if (net.isIPv4(raw)) {
        const parts = raw.split('.').map(Number);
        if (parts.length !== 4 || parts.some(n => !Number.isInteger(n) || n < 0 || n > 255)) return true;
        const [a, b] = parts;
        if (a === 0 || a === 10 || a === 127) return true;
        if (a === 169 && b === 254) return true;
        if (a === 172 && b >= 16 && b <= 31) return true;
        if (a === 192 && b === 168) return true;
        if (a === 100 && b >= 64 && b <= 127) return true;
        return false;
    }

    if (net.isIPv6(raw)) {
        if (raw === '::' || raw === '::1' || raw === '0:0:0:0:0:0:0:0' || raw === '0:0:0:0:0:0:0:1') return true;
        if (raw.startsWith('fc') || raw.startsWith('fd') || raw.startsWith('fe80:')) return true;
        return false;
    }

    return true;
}

function queryDohEndpoint(ep, hostname, timeoutMs = 3000) {
    return new Promise((resolve) => {
        let settled = false;
        const finish = (ips) => {
            if (settled) return;
            settled = true;
            resolve(ips);
        };
        const req = https.get({
            host: ep.host,
            port: 443,
            path: `${ep.path}?name=${encodeURIComponent(hostname)}&type=A`,
            servername: ep.servername,
            headers: { 'Accept': 'application/dns-json' },
            timeout: timeoutMs
        }, (res) => {
            let body = '';
            res.setEncoding('utf8');
            res.on('data', (chunk) => {
                if (body.length < 32768) body += chunk;
            });
            res.on('end', () => {
                if (res.statusCode !== 200) return finish([]);
                try {
                    const data = JSON.parse(body);
                    const ips = (Array.isArray(data.Answer) ? data.Answer : [])
                        .filter(a => a && a.type === 1 && typeof a.data === 'string')
                        .map(a => a.data.trim())
                        .filter(ip => net.isIPv4(ip) && !isBogusOrPrivateIp(ip));
                    finish([...new Set(ips)]);
                } catch {
                    finish([]);
                }
            });
        });
        req.on('timeout', () => { try { req.destroy(); } catch {} finish([]); });
        req.on('error', () => finish([]));
    });
}

function resolveViaDoh(hostname) {
    const key = String(hostname || '').trim().toLowerCase();
    if (!key || net.isIP(key) !== 0) return Promise.resolve([]);

    const cached = dohCache.get(key);
    if (cached && cached.expiresAt > Date.now()) {
        return Promise.resolve(cached.ips);
    }
    if (dohInflight.has(key)) {
        return dohInflight.get(key);
    }

    const p = (async () => {
        for (const ep of DOH_ENDPOINTS) {
            const ips = await queryDohEndpoint(ep, key, 3000);
            if (ips.length > 0) {
                dohCache.set(key, { ips, expiresAt: Date.now() + DOH_CACHE_TTL_MS });
                return ips;
            }
        }
        return [];
    })().finally(() => {
        dohInflight.delete(key);
    });

    dohInflight.set(key, p);
    return p;
}

function dohAwareLookup(hostname, options, callback) {
    if (typeof options === 'function') {
        callback = options;
        options = {};
    }
    const opts = options || {};
    const hostLower = String(hostname || '').trim().toLowerCase();

    // Preserve explicit IPs and localhost for unit tests and direct IP requests
    if (!hostLower || net.isIP(hostLower) !== 0 || hostLower === 'localhost') {
        return dns.lookup(hostname, opts, callback);
    }

    const replyIps = (ips) => {
        if (opts.all) {
            return callback(null, ips.map(address => ({ address, family: 4 })));
        }
        return callback(null, ips[0], 4);
    };

    dns.lookup(hostname, opts, (err, addrOrList, family) => {
        const firstIp = Array.isArray(addrOrList)
            ? (addrOrList[0] && addrOrList[0].address)
            : addrOrList;

        if (!err && firstIp && !isBogusOrPrivateIp(firstIp)) {
            if (opts.all) return callback(null, addrOrList);
            return callback(null, addrOrList, family);
        }

        // System DNS failed or returned sinkhole/private IP -> fallback to DoH
        resolveViaDoh(hostLower).then((dohIps) => {
            if (dohIps.length > 0) return replyIps(dohIps);
            return callback(err || new Error(`ENOTFOUND ${hostname}`));
        }).catch(() => {
            return callback(err || new Error(`ENOTFOUND ${hostname}`));
        });
    });
}

function simpleHttpsGetJson(urlStr, headers = {}, timeoutMs = 7000) {
    return new Promise((resolve) => {
        let u;
        try { u = new URL(urlStr); } catch { return resolve({ ok: false, status: 0, body: '' }); }
        const client = u.protocol === 'https:' ? https : http;
        let resolved = false;
        const finish = (val) => {
            if (resolved) return;
            resolved = true;
            resolve(val);
        };
        const req = client.get(urlStr, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'DuyTV-AutoPilot/2.8.0 (GitHub-Actions-SelfHealing)',
                ...headers
            },
            timeout: timeoutMs
        }, (res) => {
            let body = '';
            res.setEncoding('utf8');
            res.on('data', (chunk) => {
                if (body.length < 400000) body += chunk;
            });
            res.on('end', () => finish({
                ok: res.statusCode >= 200 && res.statusCode < 300,
                status: res.statusCode || 0,
                headers: res.headers,
                body
            }));
        });
        req.on('timeout', () => { try { req.destroy(); } catch {} finish({ ok: false, status: 0, body: '' }); });
        req.on('error', () => finish({ ok: false, status: 0, body: '' }));
    });
}

function filterCleanMatches(matches) {
    const out = [];
    for (const raw of matches) {
        if (!raw || typeof raw !== 'string') continue;
        const cleaned = raw.replace(/[)"'<>\\,;]+$/, '').replace(/\/+$/, '');
        try {
            const parsed = new URL(cleaned);
            const host = parsed.hostname.toLowerCase();
            if (EXCLUDED_DISCOVERY_HOSTS.has(host)) continue;
            if (host.endsWith('.github.io') && !cleaned.toLowerCase().includes('.m3u')) continue;
            if (net.isIP(host) !== 0 && isBogusOrPrivateIp(host)) continue;
            out.push(cleaned);
        } catch {
            // Skip invalid URLs
        }
    }
    return out;
}

async function discoverViaGitHub({ codeQueries = [], repoQuery = '', urlRegex }) {
    const found = new Set();
    if (!urlRegex) return [];

    const token = process.env.GITHUB_TOKEN || '';
    const baseHeaders = {
        'X-GitHub-Api-Version': '2022-11-28'
    };
    if (token) {
        baseHeaders['Authorization'] = `Bearer ${token}`;
    }

    // 1. Code Search (only when GITHUB_TOKEN is available and within strict per-run budget)
    if (token && Array.isArray(codeQueries) && codeQueries.length > 0) {
        for (const q of codeQueries) {
            if (!q || codeSearchBudget <= 0) break;
            const elapsed = Date.now() - lastCodeSearchAt;
            if (lastCodeSearchAt > 0 && elapsed < 1100) {
                await new Promise(r => setTimeout(r, 1100 - elapsed));
            }
            codeSearchBudget--;
            lastCodeSearchAt = Date.now();

            const url = `https://api.github.com/search/code?q=${encodeURIComponent(q)}&per_page=15`;
            const res = await simpleHttpsGetJson(url, {
                ...baseHeaders,
                'Accept': 'application/vnd.github.text-match+json'
            }, 7000);

            if (res.status === 403 || res.status === 429 || res.status === 422) {
                codeSearchBudget = 0;
                break;
            }
            if (!res.ok || !res.body) continue;
            try {
                const json = JSON.parse(res.body);
                const items = Array.isArray(json.items) ? json.items : [];
                for (const item of items) {
                    const tms = Array.isArray(item.text_matches) ? item.text_matches : [];
                    for (const tm of tms) {
                        const frag = tm && tm.fragment ? String(tm.fragment) : '';
                        const matches = frag.match(urlRegex) || [];
                        for (const m of filterCleanMatches(matches)) found.add(m);
                    }
                }
            } catch {}
        }
    }

    // 2. Repository Search fallback / supplement
    if (repoQuery) {
        const url = `https://api.github.com/search/repositories?q=${encodeURIComponent(repoQuery)}&sort=updated&per_page=10`;
        const res = await simpleHttpsGetJson(url, {
            ...baseHeaders,
            'Accept': 'application/vnd.github+json'
        }, 7000);
        if (res.ok && res.body) {
            try {
                const json = JSON.parse(res.body);
                const items = Array.isArray(json.items) ? json.items : [];
                for (const repo of items) {
                    const blob = `${repo.homepage || ''} ${repo.description || ''}`;
                    const matches = blob.match(urlRegex) || [];
                    for (const m of filterCleanMatches(matches)) found.add(m);
                }
            } catch {}
        }
    }

    return [...found];
}

function fetchWithBareRedirectRestore(urlStr, headers = {}, timeoutMs = 6000, maxRedirects = 4) {
    return new Promise((resolve) => {
        if (!urlStr || maxRedirects < 0) {
            return resolve({ ok: false, status: 0, finalUrl: urlStr, body: '', error: 'TOO_MANY_REDIRECTS' });
        }
        let parsedOrig;
        try {
            parsedOrig = new URL(urlStr);
        } catch {
            return resolve({ ok: false, status: 0, finalUrl: urlStr, body: '', error: 'INVALID_URL' });
        }
        const client = parsedOrig.protocol === 'https:' ? https : http;
        let resolved = false;
        const finish = (val) => {
            if (resolved) return;
            resolved = true;
            resolve(val);
        };

        const req = client.get(urlStr, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/2.8.6',
                'Referer': `${parsedOrig.origin}/`,
                'Accept': 'application/json',
                ...headers
            },
            timeout: timeoutMs
        }, (res) => {
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
                res.resume();
                resolved = true;
                try {
                    const nextParsed = new URL(res.headers.location, parsedOrig);
                    // Preserve /api/... path+query when a mirror redirects to a bare origin (e.g. xoiche1.live -> https://xoiche3.live)
                    let targetHref = nextParsed.href;
                    if (
                        (nextParsed.pathname === '/' || nextParsed.pathname === '') &&
                        !nextParsed.search &&
                        parsedOrig.pathname.startsWith('/api/')
                    ) {
                        targetHref = new URL(parsedOrig.pathname + parsedOrig.search, nextParsed.origin).href;
                    }
                    return fetchWithBareRedirectRestore(targetHref, headers, timeoutMs, maxRedirects - 1).then(resolve);
                } catch {
                    return resolve({ ok: false, status: res.statusCode || 0, finalUrl: urlStr, body: '', error: 'BAD_REDIRECT' });
                }
            }

            let body = '';
            res.setEncoding('utf8');
            res.on('data', (chunk) => {
                if (body.length < 300000) body += chunk;
            });
            res.on('end', () => finish({
                ok: res.statusCode >= 200 && res.statusCode < 300,
                status: res.statusCode || 0,
                finalUrl: urlStr,
                body,
                error: res.statusCode >= 200 && res.statusCode < 300 ? null : `HTTP ${res.statusCode}`
            }));
        });
        req.on('timeout', () => { try { req.destroy(); } catch {} finish({ ok: false, status: 0, finalUrl: urlStr, body: '', error: 'TIMEOUT' }); });
        req.on('error', (err) => finish({ ok: false, status: 0, finalUrl: urlStr, body: '', error: err.message }));
    });
}

function isValidSportsJsonBody(body, isPoisonedFn) {
    if (!body || typeof body !== 'string') return false;
    if (typeof isPoisonedFn === 'function' && isPoisonedFn(body)) return false;
    try {
        const json = JSON.parse(body);
        return Boolean(json && Array.isArray(json.results));
    } catch {
        return false;
    }
}

async function probeAndDiscoverSportsJson(prevSportsJsonItems = [], isPoisonedFn = null) {
    const seedOrigins = new Set([
        'https://khoga1.live',
        'https://khoga.live',
        'https://khoga2.live',
        'https://khoga3.live',
        'https://xoiche.live',
        'https://xoiche1.live',
        'https://xoiche2.live',
        'https://xoiche3.live'
    ]);
    for (const item of prevSportsJsonItems) {
        if (item && item.url) {
            try { seedOrigins.add(new URL(item.url).origin); } catch {}
        }
    }

    const probeOrigin = async (origin) => {
        const testUrl = new URL(SPORTS_DEFAULT_PATHS.smart, origin).href;
        const res = await fetchWithBareRedirectRestore(testUrl, {}, 6000, 4);
        const poisoned = typeof isPoisonedFn === 'function' && isPoisonedFn(res.body || '');
        if (res.ok && !poisoned && isValidSportsJsonBody(res.body, isPoisonedFn)) {
            let finalOrigin = origin;
            try { finalOrigin = new URL(res.finalUrl).origin; } catch {}
            return { ok: true, origin: finalOrigin, status: res.status, poisoned: false };
        }
        return { ok: false, origin, status: res.status, poisoned, error: res.error || '' };
    };

    const originsArr = [...seedOrigins];
    const probeResults = await Promise.all(originsArr.map(o => probeOrigin(o)));
    const aliveOrigins = [...new Set(probeResults.filter(r => r.ok).map(r => r.origin))];

    // Only spend GitHub Code Search budget when known origins are all down
    if (aliveOrigins.length === 0) {
        const discovered = await discoverViaGitHub({
            codeQueries: ['"has_commentator" "api/matches"'],
            repoQuery: 'khoga xoiche api matches',
            urlRegex: /https?:\/\/[a-zA-Z0-9.-]+/gi
        });
        const extraOrigins = [];
        for (const d of discovered) {
            try {
                const orig = new URL(d).origin;
                if (!seedOrigins.has(orig) && !/\.json$|\.m3u/.test(d.toLowerCase())) {
                    extraOrigins.push(orig);
                }
            } catch {}
        }
        const extraChecks = await Promise.all(extraOrigins.slice(0, 6).map(o => probeOrigin(o)));
        for (const r of extraChecks) {
            if (r.ok && !aliveOrigins.includes(r.origin)) aliveOrigins.push(r.origin);
        }
    }

    if (aliveOrigins.length > 0) {
        const endpoints = [];
        const seen = new Set();
        for (let i = 0; i < aliveOrigins.length; i++) {
            const origin = aliveOrigins[i];
            const hostLabel = origin.replace(/^https?:\/\//i, '');
            const smartUrl = new URL(SPORTS_DEFAULT_PATHS.smart, origin).href;
            if (!seen.has(smartUrl)) {
                seen.add(smartUrl);
                endpoints.push({ name: `Live Football API (${hostLabel})`, type: 'json', url: smartUrl });
            }
            if (i === 0) {
                const liveUrl = new URL(SPORTS_DEFAULT_PATHS.live, origin).href;
                if (!seen.has(liveUrl)) {
                    seen.add(liveUrl);
                    endpoints.push({ name: `Live Matches API (${hostLabel})`, type: 'json', url: liveUrl });
                }
            }
        }
        return { endpoints, usedFallback: false, aliveOrigins };
    }

    // All origins temporarily down (e.g. Cloudflare 521/502/503/522/524/403/429) -> preserve up to 2 Last-Known-Good JSON URLs
    const softStatusByOrigin = new Map();
    for (const r of probeResults) {
        const isSoft = !r.poisoned && ([403, 429, 502, 503, 504, 520, 521, 522, 523, 524].includes(r.status) || r.error === 'TIMEOUT');
        if (isSoft) softStatusByOrigin.set(r.origin, true);
    }
    const kept = [];
    const seenKept = new Set();
    for (const item of prevSportsJsonItems) {
        if (!item || !item.url || seenKept.has(item.url)) continue;
        let orig = '';
        try { orig = new URL(item.url).origin; } catch { continue; }
        if (!softStatusByOrigin.get(orig)) continue;
        seenKept.add(item.url);
        kept.push({ name: item.name || `Live Football API (${orig.replace(/^https?:\/\//i, '')})`, type: 'json', url: item.url });
        if (kept.length >= 2) break;
    }
    return { endpoints: kept, usedFallback: true, aliveOrigins: [] };
}

function writeFileAtomicSync(targetPath, content) {
    const tmpPath = `${targetPath}.${process.pid}.tmp`;
    fs.writeFileSync(tmpPath, content, 'utf8');
    try {
        fs.renameSync(tmpPath, targetPath);
    } catch (err) {
        try {
            fs.writeFileSync(targetPath, content, 'utf8');
        } finally {
            try { fs.unlinkSync(tmpPath); } catch {}
        }
    }
}

module.exports = {
    isBogusOrPrivateIp,
    resolveViaDoh,
    dohAwareLookup,
    discoverViaGitHub,
    fetchWithBareRedirectRestore,
    probeAndDiscoverSportsJson,
    writeFileAtomicSync
};
