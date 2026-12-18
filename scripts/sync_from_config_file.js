const fs = require('fs');
const path = require('path');

const rootDir = path.join(__dirname, '..');
const dotConfigPath = path.join(rootDir, '.config');
const sourcesJsonPath = path.join(rootDir, 'config', 'sources.json');
const envConfigLink = (process.env.CONFIG_LINK || '').trim();

(async () => {
let extraLines = [];
if (envConfigLink) {
    const tokens = envConfigLink.split(/[\r\n,\s]+/).map(s => s.trim()).filter(Boolean);
    if (tokens.length === 1 && /^https?:\/\//i.test(tokens[0]) &&
        (/\.(config|txt)(\?|$)/i.test(tokens[0]) || /\/(raw|gist|paste)/i.test(tokens[0]))) {
        try {
            const resp = await fetch(tokens[0], { signal: AbortSignal.timeout(10000) });
            if (!resp.ok) throw new Error('HTTP ' + resp.status);
            const body = await resp.text();
            extraLines = body.split(/\r?\n/).map(l => l.trim()).filter(l => l.length > 0 && !l.startsWith('#'));
            console.log(`Đã tải ${extraLines.length} dòng cấu hình từ CONFIG_LINK (${tokens[0]}).`);
        } catch (err) {
            console.error(`Không tải được file CONFIG_LINK (${tokens[0]}): ${err.message}`);
            process.exit(1);
        }
    } else {
        extraLines = tokens;
    }
}

if (!fs.existsSync(dotConfigPath) && extraLines.length === 0) {
    console.log('File .config không tồn tại và CONFIG_LINK trống, bỏ qua đồng bộ.');
    process.exit(0);
}

const content = fs.existsSync(dotConfigPath) ? fs.readFileSync(dotConfigPath, 'utf8') : '';
const fileLines = content.split(/\r?\n/)
    .map(line => line.trim())
    .filter(line => line.length > 0 && !line.startsWith('#'));
const lines = Array.from(new Set([...fileLines, ...extraLines]));
if (extraLines.length > 0 && lines.join('\n') !== fileLines.join('\n')) {
    fs.writeFileSync(dotConfigPath, lines.join('\n') + '\n', 'utf8');
}

console.log(`Đã đọc ${lines.length} đường link từ file .config:`, lines);

let sourcesConfig = {
    version: 1,
    last_updated: new Date().toISOString().split('T')[0],
    sources: {}
};

if (fs.existsSync(sourcesJsonPath)) {
    try {
        sourcesConfig = JSON.parse(fs.readFileSync(sourcesJsonPath, 'utf8'));
    } catch {}
}

if (!sourcesConfig.sources) sourcesConfig.sources = {};

// Dọn dẹp các nguồn custom cũ để luôn đồng bộ chính xác với .config
Object.keys(sourcesConfig.sources).forEach(k => {
    if (k.startsWith('custom_')) {
        delete sourcesConfig.sources[k];
    }
});

// Duyệt từng link trong .config và tự động phân loại hoặc thêm vào nguồn
lines.forEach((url, idx) => {
    let cleanUrl = url.trim();
    if (!cleanUrl.startsWith('http://') && !cleanUrl.startsWith('https://')) {
        cleanUrl = 'https://' + cleanUrl;
    }
    if (cleanUrl.endsWith('/')) cleanUrl = cleanUrl.slice(0, -1);

    const lower = cleanUrl.toLowerCase();

    // Nhận diện nguồn quen thuộc
    if (lower.includes('vsmov')) {
        sourcesConfig.sources.vsmov = {
            name: "VSMov",
            api_base: lower.endsWith('/api') ? cleanUrl : cleanUrl + '/api',
            enabled: true
        };
    } else if (lower.includes('ophim') || lower.includes('rapphim')) {
        const existingMirrors = sourcesConfig.sources.ophim?.mirrors || [];
        sourcesConfig.sources.ophim = {
            name: "OPhim",
            api_base: lower.includes('rapphim') ? "https://ophim.cc" : cleanUrl,
            mirrors: existingMirrors.length > 0 ? existingMirrors : ["https://ophim.cc", "https://ophim1.com"],
            enabled: true
        };
    } else if (lower.includes('phimapi') || lower.includes('mephim')) {
        sourcesConfig.sources.kkphim = {
            name: "KKPhim",
            api_base: lower.includes('mephim') ? "https://phimapi.com" : cleanUrl,
            image_cdn: "https://phimimg.com",
            enabled: true
        };
    } else if (lower.includes('nguonc') || lower.includes('phim.nguon')) {
        sourcesConfig.sources.nguonc = {
            name: "NguonC",
            api_base: cleanUrl,
            enabled: true
        };
    } else if (lower.includes('cobe')) {
        const existingBackend = sourcesConfig.sources.cobephim?.api_backend;
        sourcesConfig.sources.cobephim = {
            name: "CoBePhim",
            api_base: cleanUrl,
            api_backend: existingBackend || "https://egluy2hhb21vaw5ndw9pbmhl.darkbytes.xyz",
            enabled: true
        };
    } else if (lower.includes('yts') || lower.includes('accel.li')) {
        if (!sourcesConfig.sources.torrent4k) {
            sourcesConfig.sources.torrent4k = { name: "YTS 4K", mirrors: [], enabled: true };
        }
        if (!sourcesConfig.sources.torrent4k.mirrors.includes(cleanUrl)) {
            sourcesConfig.sources.torrent4k.mirrors.push(cleanUrl);
        }
    } else {
        // Nguồn phim mới (ví dụ mephim, rapphim, ...)
        let domainName = '';
        try {
            const u = new URL(cleanUrl);
            domainName = u.hostname.replace('www.', '');
        } catch {
            domainName = `custom_source_${idx + 1}`;
        }

        const key = 'custom_' + domainName.replace(/[^a-zA-Z0-9]/g, '_');
        sourcesConfig.sources[key] = {
            name: domainName.toUpperCase(),
            api_base: cleanUrl,
            enabled: true
        };
    }
});

sourcesConfig.last_updated = new Date().toISOString().split('T')[0];
fs.writeFileSync(sourcesJsonPath, JSON.stringify(sourcesConfig, null, 2), 'utf8');
console.log('✅ Đã cập nhật xong toàn bộ nguồn từ file .config vào sources.json!');
})().catch(err => {
    console.error(err);
    process.exit(1);
});
