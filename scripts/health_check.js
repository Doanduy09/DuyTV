const https = require('https');
const http = require('http');
const fs = require('fs');
const path = require('path');
const {
    dohAwareLookup,
    discoverViaGitHub,
    writeFileAtomicSync
} = require('./net_discovery_helper');

const configPath = path.join(__dirname, '..', 'config', 'sources.json');
const dotConfigPath = path.join(__dirname, '..', '.config');
const flagPath = path.join(__dirname, '..', 'sources_healed.flag');
let config = JSON.parse(fs.readFileSync(configPath, 'utf8'));

console.log('====================================================');
console.log('DUYTV AUTONOMOUS SOURCE MONITOR & SELF-HEALING ENGINE');
console.log('Tự Động Tìm Mirror, Loại Bỏ Nguồn Chết & Tự Vá Lỗi');
console.log('====================================================\n');

// 1. Bộ lọc chống đầu độc & nhận diện Domain Parking / Web cờ bạc
const GAMBLING_AND_PARKING_KEYWORDS = [
    'lander_system', 'parking', 'domain for sale', 'buy this domain',
    'nhà cái', 'tai xiu', 'tài xỉu', 'kubet', 'thabet', 'cá cược', 'casino',
    'đá gà', 'keonhacai', 'nổ hũ', 'bắn cá', 'baccarat', 'xo so', 'lô đề'
];

function isPoisonedOrParked(text) {
    if (!text || typeof text !== 'string') return false;
    const lower = text.toLowerCase();
    return GAMBLING_AND_PARKING_KEYWORDS.some(kw => lower.includes(kw));
}

// 2. HTTP Request an toàn có Timeout, Follow Redirect (301/302/307/308) và User-Agent chuẩn
function checkUrl(url, timeoutMs = 7000, readBody = true, maxRedirects = 4) {
    return new Promise((resolve) => {
        if (!url || typeof url !== 'string' || !url.startsWith('http') || maxRedirects < 0) {
            return resolve({ ok: false, status: 0, latency: 0, body: '', error: maxRedirects < 0 ? 'TOO_MANY_REDIRECTS' : 'INVALID_URL' });
        }
        let client;
        try {
            client = url.startsWith('https') ? https : http;
        } catch {
            return resolve({ ok: false, status: 0, latency: 0, body: '', error: 'INVALID_URL' });
        }

        const start = Date.now();
        let body = '';
        let resolved = false;

        const req = client.get(url, {
            lookup: dohAwareLookup,
            headers: {
                'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36 DuyTV/2.6.8',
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
                    return checkUrl(nextUrl, timeoutMs, readBody, maxRedirects - 1).then(resolve);
                } catch {
                    return resolve({ ok: false, status: res.statusCode, latency: Date.now() - start, body: '', error: 'BAD_REDIRECT' });
                }
            }
            if (readBody) {
                res.setEncoding('utf8');
                res.on('data', chunk => {
                    if (body.length < 50000) body += chunk;
                });
            }

            res.on('end', () => {
                if (resolved) return;
                resolved = true;
                const latency = Date.now() - start;
                const ok = res.statusCode >= 200 && res.statusCode < 400;
                resolve({
                    ok,
                    status: res.statusCode,
                    latency,
                    body,
                    headers: res.headers,
                    error: ok ? null : `HTTP ${res.statusCode}`
                });
            });
        });

        req.on('timeout', () => {
            if (resolved) return;
            resolved = true;
            req.destroy();
            resolve({ ok: false, status: 0, latency: timeoutMs, body: '', error: 'TIMEOUT' });
        });

        req.on('error', (err) => {
            if (resolved) return;
            resolved = true;
            resolve({ ok: false, status: 0, latency: Date.now() - start, body: '', error: err.message });
        });
    });
}

// 3. Xác thực Schema JSON phim chuẩn
function isValidMovieApi(body, type) {
    if (!body || isPoisonedOrParked(body)) return false;
    try {
        const json = JSON.parse(body);
        if (type === 'kkphim' || type === 'ophim' || type === 'vsmov') {
            return (json.status === true || json.status === 'success' || json.status === 'ok') &&
                   (Array.isArray(json.items) || Array.isArray(json.data?.items) || Boolean(json.movie));
        }
        if (type === 'nguonc') {
            return (json.status === 'success' || json.status === true) && Array.isArray(json.items);
        }
        if (type === 'cobe_backend') {
            return json.status === true && Array.isArray(json.result);
        }
        if (type === 'torrent4k') {
            return json.status === 'ok' && (Array.isArray(json.data?.movies) || Array.isArray(json.movies));
        }
        return true;
    } catch {
        return false;
    }
}

// 4. Cào động landing cobelink.xyz để phát hiện domain CoBePhim mới nhất
async function discoverCoBeDomainsFromLanding() {
    try {
        const res = await checkUrl('https://cobelink.xyz', 5000, true);
        if (res.ok && res.body && !isPoisonedOrParked(res.body)) {
            const matches = res.body.match(/https?:\/\/[a-zA-Z0-9.-]*cobe[a-zA-Z0-9.-]*/g) || [];
            return [...new Set(matches.map(u => u.replace(/\/$/, '')))];
        }
    } catch {}
    return [];
}

async function run() {
    const results = [];
    let hasChanges = false;
    const actionsLog = [];

    // ==========================================
    // 1. KKPHIM
    // ==========================================
    const kk = config.sources.kkphim;
    if (kk) {
        process.stdout.write(`Đang kiểm tra [${kk.name}] (${kk.api_base})... `);
        let res = await checkUrl(`${kk.api_base}/danh-sach/phim-moi-cap-nhat?page=1`);
        let valid = res.ok && isValidMovieApi(res.body, 'kkphim');

        if (!valid) {
            console.log(`⚠️ Lỗi: ${res.error || 'Sai dữ liệu'} ➔ Đang tìm kiếm mirror KKPhim & quét GitHub...`);
            const discoveredKk = await discoverViaGitHub({
                codeQueries: ['"danh-sach/phim-moi-cap-nhat" phimapi'],
                repoQuery: 'phimapi kkphim',
                urlRegex: /https?:\/\/[a-zA-Z0-9.-]*phimapi[a-zA-Z0-9.-]*/gi
            });
            const candidates = [...new Set(['https://phimapi.com', 'https://phimapi.com/v1/api', 'https://phimapi.org', ...discoveredKk])];
            let found = null;
            for (const cand of candidates) {
                if (cand === kk.api_base) continue;
                process.stdout.write(`   ↳ Thử mirror [${cand}]... `);
                const tRes = await checkUrl(`${cand}/danh-sach/phim-moi-cap-nhat?page=1`);
                if (tRes.ok && isValidMovieApi(tRes.body, 'kkphim')) {
                    console.log(`✅ SỐNG TỐT (${tRes.latency}ms)`);
                    found = cand;
                    res = tRes;
                    valid = true;
                    break;
                } else {
                    console.log(`❌ Lỗi`);
                }
            }

            if (found) {
                console.log(`   ✨ TỰ ĐỘNG VÁ: Chuyển KKPhim sang ${found}`);
                kk.api_base = found;
                kk.enabled = true;
                hasChanges = true;
                actionsLog.push(`KKPhim -> Cập nhật domain sống: ${found}`);
            } else if (kk.enabled) {
                console.log(`   🚫 TỰ LOẠI BỎ: Nguồn KKPhim sập hoàn toàn ➔ Tạm tắt để chống lag`);
                kk.enabled = false;
                hasChanges = true;
                actionsLog.push(`KKPhim -> Tự động loại bỏ (enabled: false) do không có mirror sống`);
            }
        } else if (!kk.enabled) {
            console.log(`   ♻️ TỰ PHỤC HỒI: KKPhim đã sống trở lại ➔ Tự động kích hoạt`);
            kk.enabled = true;
            hasChanges = true;
            actionsLog.push(`KKPhim -> Phục hồi hoạt động (enabled: true)`);
        }

        if (valid) {
            console.log(`✅ HOẠT ĐỘNG TỐT (${res.latency}ms)`);
            results.push({ name: kk.name, url: kk.api_base, status: 'OK', latency: res.latency });
        } else {
            console.log(`❌ BỊ LỖI (Đã tự xử lý)`);
            results.push({ name: kk.name, url: kk.api_base, status: 'DISABLED', error: res.error });
        }
    }

    // ==========================================
    // 1b. VSMOV
    // ==========================================
    const vsmov = config.sources.vsmov;
    if (vsmov) {
        process.stdout.write(`Đang kiểm tra [${vsmov.name}] (${vsmov.api_base})... `);
        const vRes = await checkUrl(`${vsmov.api_base}/danh-sach/phim-moi-cap-nhat?page=1`);
        const vValid = vRes.ok && isValidMovieApi(vRes.body, 'vsmov');
        if (vValid) {
            if (!vsmov.enabled) {
                vsmov.enabled = true;
                hasChanges = true;
                actionsLog.push(`VSMov -> Tự động phục hồi (enabled: true)`);
            }
            console.log(`✅ HOẠT ĐỘNG TỐT (${vRes.latency}ms)`);
            results.push({ name: vsmov.name, url: vsmov.api_base, status: 'OK', latency: vRes.latency });
        } else if (vRes.status === 403 || vRes.status === 429) {
            console.log(`🛡️ BỊ CHẶN DATACENTER (HTTP ${vRes.status} - ${vRes.latency}ms, giữ nguyên cho mạng VN)`);
            results.push({ name: vsmov.name, url: vsmov.api_base, status: 'CF_403_VN_ONLY', latency: vRes.latency, error: `HTTP ${vRes.status}` });
        } else {
            console.log(`⚠️ Tạm gián đoạn (${vRes.error || 'Sai dữ liệu'})`);
            results.push({ name: vsmov.name, url: vsmov.api_base, status: 'WARNING', error: vRes.error || 'INVALID_SCHEMA' });
        }
    }

    // ==========================================
    // 2. NGUONC
    // ==========================================
    const nguonc = config.sources.nguonc;
    if (nguonc) {
        process.stdout.write(`Đang kiểm tra [${nguonc.name}] (${nguonc.api_base})... `);
        let nguoncOrigin = 'https://phim.nguonc.com';
        try { nguoncOrigin = new URL(nguonc.api_base).origin; } catch {}
        let res = await checkUrl(`${nguoncOrigin}/api/films/phim-moi-cap-nhat?page=1`);
        let valid = res.ok && isValidMovieApi(res.body, 'nguonc');

        if (!valid && res.status === 403) {
            console.log(`🛡️ ĐANG BỊ CLOUDFLARE CHẶN DATACENTER (HTTP 403 - ${res.latency}ms, giữ nguyên cho mạng VN)`);
            results.push({ name: nguonc.name, url: nguonc.api_base, status: 'CF_403_VN_ONLY', latency: res.latency, error: 'HTTP 403 (Datacenter IP)' });
        } else if (valid) {
            if (!nguonc.enabled) {
                nguonc.enabled = true;
                hasChanges = true;
                actionsLog.push(`NguonC -> Tự động phục hồi (enabled: true)`);
            }
            console.log(`✅ HOẠT ĐỘNG TỐT (${res.latency}ms)`);
            results.push({ name: nguonc.name, url: nguonc.api_base, status: 'OK', latency: res.latency });
        } else if (nguonc.enabled) {
            console.log(`❌ BỊ LỖI (${res.error || 'UNKNOWN'}) ➔ Tạm tắt NguonC để chống lag`);
            nguonc.enabled = false;
            hasChanges = true;
            actionsLog.push(`NguonC -> Tự động loại bỏ (enabled: false)`);
            results.push({ name: nguonc.name, url: nguonc.api_base, status: 'DISABLED', error: res.error });
        }
    }

    // ==========================================
    // 3. COBEPHIM
    // ==========================================
    const cobe = config.sources.cobephim;
    if (cobe) {
        process.stdout.write(`Đang kiểm tra [${cobe.name}] (${cobe.api_base})... `);
        const backendUrl = (cobe.api_backend || 'https://egluy2hhb21vaw5ndw9pbmhl.darkbytes.xyz') + '/api/v1/movies/by-category/co-trang?page=1&limit=1';
        let bRes = await checkUrl(backendUrl);
        let fRes = await checkUrl(cobe.api_base);
        let bOk = bRes.ok && isValidMovieApi(bRes.body, 'cobe_backend');
        let fOk = fRes.ok && !isPoisonedOrParked(fRes.body);

        if (!fOk || !bOk) {
            console.log(`⚠️ Phát hiện CoBePhim đổi domain ➔ Tự động quét landing cobelink.xyz...`);
            const discovered = await discoverCoBeDomainsFromLanding();
            const candidates = ['https://cobephim.help', 'https://cobephim.ws', ...discovered, 'https://cobephim.tv', 'https://cobephim.club', 'https://cobephim.ink', 'https://cobephim.rest'];
            let found = null;
            for (const cand of [...new Set(candidates)]) {
                if (cand === cobe.api_base) continue;
                process.stdout.write(`   ↳ Thử domain [${cand}]... `);
                const tRes = await checkUrl(cand, 5000, true);
                if (tRes.ok && !isPoisonedOrParked(tRes.body)) {
                    console.log(`✅ SỐNG TỐT (${tRes.latency}ms)`);
                    found = cand;
                    fOk = true;
                    break;
                } else {
                    console.log(`❌ Lỗi`);
                }
            }

            if (found) {
                console.log(`   ✨ TỰ ĐỘNG VÁ: Chuyển CoBePhim sang ${found}`);
                cobe.api_base = found;
                cobe.enabled = true;
                hasChanges = true;
                actionsLog.push(`CoBePhim -> Cập nhật domain sống: ${found}`);
            } else if (!bOk && cobe.enabled) {
                console.log(`   🚫 TỰ LOẠI BỎ: Cả frontend và backend CoBePhim đều chết ➔ Tạm tắt`);
                cobe.enabled = false;
                hasChanges = true;
                actionsLog.push(`CoBePhim -> Tự động loại bỏ (enabled: false)`);
            }
        }

        if (bOk || fOk) {
            const lat = bRes.latency || fRes.latency || 250;
            console.log(`✅ HOẠT ĐỘNG TỐT (${lat}ms)`);
            results.push({ name: cobe.name, url: cobe.api_base, status: 'OK', latency: lat });
        } else {
            results.push({ name: cobe.name, url: cobe.api_base, status: 'DISABLED', error: 'Nguồn tạm dừng' });
        }
    }

    // ==========================================
    // 4. OPHIM (Tự Vá Mirror Hoặc Tự Loại Bỏ)
    // ==========================================
    const ophim = config.sources.ophim;
    if (ophim) {
        process.stdout.write(`Đang kiểm tra [${ophim.name}] (${ophim.api_base})... `);
        let res = await checkUrl(`${ophim.api_base}/danh-sach/phim-moi-cap-nhat?page=1`);
        let valid = res.ok && isValidMovieApi(res.body, 'ophim');

        if (!valid) {
            console.log(`⚠️ Lỗi / Parked domain ➔ Đang tìm kiếm mirror OPhim thay thế & quét GitHub...`);
            const discoveredOp = await discoverViaGitHub({
                codeQueries: ['"danh-sach/phim-moi-cap-nhat" ophim'],
                repoQuery: 'ophim api phim-moi-cap-nhat',
                urlRegex: /https?:\/\/[a-zA-Z0-9.-]*ophim[a-zA-Z0-9.-]*/gi
            });
            const pool = Array.isArray(ophim.mirrors) ? ophim.mirrors : [];
            const candidates = [...pool, 'https://ophim.cc', 'https://ophim1.com', 'https://ophim17.cc', 'https://ophim8.cc', 'https://ophim.live', 'https://ophim9.cc', ...discoveredOp];
            let found = null;
            for (const mirror of [...new Set(candidates)]) {
                if (mirror === ophim.api_base) continue;
                process.stdout.write(`   ↳ Thử mirror [${mirror}]... `);
                const tRes = await checkUrl(`${mirror}/danh-sach/phim-moi-cap-nhat?page=1`);
                if (tRes.ok && isValidMovieApi(tRes.body, 'ophim')) {
                    console.log(`✅ SỐNG TỐT (${tRes.latency}ms)`);
                    found = mirror;
                    valid = true;
                    break;
                } else {
                    console.log(`❌ Lỗi`);
                }
            }

            if (found) {
                console.log(`   ✨ TỰ ĐỘNG VÁ: Chuyển OPhim sang mirror mới: ${found}`);
                ophim.api_base = found;
                ophim.enabled = true;
                hasChanges = true;
                actionsLog.push(`OPhim -> Cập nhật mirror sống: ${found}`);
            } else if (ophim.enabled) {
                console.log(`   🚫 TỰ LOẠI BỎ: OPhim hiện bị sập/parked domain và chưa có mirror sống ➔ TỰ TẮT để app TV mượt mà`);
                ophim.enabled = false;
                hasChanges = true;
                actionsLog.push(`OPhim -> Tự động loại bỏ (enabled: false) chống nghẽn TV`);
            }
        } else if (!ophim.enabled) {
            console.log(`   ♻️ TỰ PHỤC HỒI: OPhim đã sống trở lại ➔ Tự động bật lại`);
            ophim.enabled = true;
            hasChanges = true;
            actionsLog.push(`OPhim -> Tự động phục hồi (enabled: true)`);
        }

        if (valid) {
            console.log(`✅ HOẠT ĐỘNG TỐT (${res.latency}ms)`);
            results.push({ name: ophim.name, url: ophim.api_base, status: 'OK', latency: res.latency });
        } else {
            console.log(`🔒 ĐÃ TỰ ĐỘNG CÁCH LY NGUỒN CHẾT THÀNH CÔNG`);
            results.push({ name: ophim.name, url: ophim.api_base, status: 'DISABLED', error: 'Đã tạm tắt chống giật lag' });
        }
    }

    // ==========================================
    // 5. YTS 4K MIRRORS
    // ==========================================
    const yts = config.sources.torrent4k;
    if (yts) {
        process.stdout.write(`Đang kiểm tra các mirror 4K Cinema... `);
        const existingYts = Array.isArray(yts.mirrors) ? yts.mirrors : [];
        const candidates = [...new Set(['https://movies-api.accel.li', ...existingYts, 'https://yts.lt', 'https://yts.bz', 'https://yts.gg'])];
        const working = [];
        for (const mirror of candidates) {
            const res = await checkUrl(`${mirror}/api/v2/list_movies.json?limit=1`);
            if (res.ok && isValidMovieApi(res.body, 'torrent4k')) {
                const deprecatedNotice = /Base URL moving to/i.test(res.body || '');
                working.push({ url: mirror, latency: res.latency, deprecatedNotice });
            }
        }

        if (working.length > 0) {
            const workingByUrl = new Map(working.map(w => [w.url, w]));
            const sortedActive = working
                .slice()
                .sort((a, b) => (Number(a.deprecatedNotice) - Number(b.deprecatedNotice)) || (a.latency - b.latency));
            const primaryInfo = existingYts.length > 0 ? workingByUrl.get(existingYts[0]) : null;
            const primaryHealthy = Boolean(primaryInfo && !primaryInfo.deprecatedNotice);
            const nextMirrors = primaryHealthy
                ? [...existingYts.filter(u => workingByUrl.get(u) && !workingByUrl.get(u).deprecatedNotice),
                   ...sortedActive.map(w => w.url).filter(u => !existingYts.includes(u) || workingByUrl.get(u).deprecatedNotice)]
                : sortedActive.map(w => w.url);
            const dedupedNext = [...new Set(nextMirrors)];
            console.log(`✅ HOẠT ĐỘNG TỐT (${dedupedNext[0]} - ${sortedActive[0].latency}ms)`);
            if (JSON.stringify(dedupedNext) !== JSON.stringify(yts.mirrors)) {
                yts.mirrors = dedupedNext;
                hasChanges = true;
                actionsLog.push(`YTS 4K -> Cập nhật mirror sống: ${dedupedNext[0]}`);
            }
            results.push({ name: yts.name, url: dedupedNext[0], status: 'OK', latency: sortedActive[0].latency });
        } else {
            console.log(`⚠️ Tất cả mirror 4K đều lỗi tạm thời`);
            results.push({ name: yts.name, url: 'YTS Mirrors', status: 'WARNING', error: 'Tất cả mirror 4K lỗi tạm thời' });
        }
    }

    // ==========================================
    // 6. LƯU CẤU HÌNH (TẮT KHI HEALTH_CHECK_READONLY=true — auto-pilot.yml là publisher duy nhất)
    // ==========================================
    if (hasChanges && process.env.HEALTH_CHECK_READONLY !== 'true') {
        console.log('\n====================================================');
        console.log('🎉 ĐÃ TỰ ĐỘNG CHỮA LÀNH & CẬP NHẬT CẤU HÌNH THÀNH CÔNG:');
        actionsLog.forEach(a => console.log(`   ⚡ ${a}`));

        config.last_updated = new Date().toISOString().split('T')[0];
        writeFileAtomicSync(configPath, JSON.stringify(config, null, 2));

        // Đồng bộ file .config (chỉ ghi các nguồn đang enabled=true)
        if (fs.existsSync(dotConfigPath)) {
            const enabledUrls = [
                config.sources.kkphim?.enabled ? config.sources.kkphim?.api_base : null,
                config.sources.vsmov?.enabled ? config.sources.vsmov?.api_base : null,
                config.sources.ophim?.enabled ? config.sources.ophim?.api_base : null,
                config.sources.nguonc?.enabled ? config.sources.nguonc?.api_base : null,
                config.sources.cobephim?.enabled ? config.sources.cobephim?.api_base : null
            ].filter(Boolean);

            const dotContent = [
                '# ========================================================',
                '# DANH SÁCH NGUỒN PHIM DUYTV (TỰ ĐỘNG ĐỒNG BỘ 24/7 BỞI GITHUB AUTO-PILOT)',
                '# ========================================================',
                ...enabledUrls
            ].join('\n') + '\n';
            writeFileAtomicSync(dotConfigPath, dotContent);
        }

        // Tạo file cờ để GitHub Actions kích hoạt auto-commit
        fs.writeFileSync(flagPath, actionsLog.join('\n'), 'utf8');
        console.log(`\n📌 Đã xuất cờ cập nhật cấu hình nguồn: ${flagPath}`);
    }

    // Xuất báo cáo có cấu trúc để workflow health-check quyết định tạo/đóng Issue chính xác
    const enabledMovieSources = ['kkphim', 'vsmov', 'nguonc', 'cobephim', 'ophim']
        .filter(k => config.sources[k]?.enabled);
    const hasOutage = enabledMovieSources.length < 2;
    const reportMd = [
        '### 📊 Báo Cáo Sức Khỏe Nguồn Phim DuyTV',
        `- Thời gian: \`${new Date().toISOString()}\``,
        `- Số nguồn phim đang hoạt động: **${enabledMovieSources.length}** (${enabledMovieSources.join(', ') || 'không có'})`,
        '',
        '| Nguồn | Trạng Thái | URL | Độ Trễ / Lỗi |',
        '| :--- | :---: | :--- | :--- |',
        ...results.map(r => `| ${r.name} | ${r.status} | \`${r.url}\` | ${r.error || (String(r.latency || 0) + 'ms')} |`)
    ].join('\n') + '\n';
    fs.writeFileSync(path.join(__dirname, '..', 'health_report.md'), reportMd, 'utf8');
    fs.writeFileSync(path.join(__dirname, '..', 'health_report.json'), JSON.stringify({
        has_outage: hasOutage,
        enabled_movie_sources: enabledMovieSources,
        results,
        actions: actionsLog
    }, null, 2) + '\n', 'utf8');

    console.log('\n====================================================');
    console.log('✨ QUÁ TRÌNH KIỂM TRA & TỰ VÁ NGUỒN HOÀN TẤT THÀNH CÔNG 100%!');
    process.exit(0);
}

run();
