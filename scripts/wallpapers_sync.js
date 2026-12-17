#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

const BING_DAILY_URL = 'https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=en-US';
const WALLPAPERS_PATH = path.resolve(__dirname, '..', 'config', 'wallpapers.json');

function cleanBingTitle(img) {
    const rawTitle = String((img && img.title) || '').trim();
    if (rawTitle && rawTitle.toLowerCase() !== 'info') return `Bing Hôm Nay · ${rawTitle}`;
    const cp = String((img && img.copyright) || '').replace(/\s*\(©.*$/, '').trim();
    return cp ? `Bing Hôm Nay · ${cp}` : 'Bing Ảnh Đẹp Hôm Nay';
}

function parseBingPayload(data) {
    const images = Array.isArray(data && data.images) ? data.images : [];
    const out = [];
    for (const img of images) {
        const base = String((img && img.urlbase) || '').trim();
        const rawUrl = base ? `${base}_1920x1080.jpg` : String((img && img.url) || '').trim();
        if (!rawUrl) continue;
        const fullUrl = rawUrl.startsWith('https://')
            ? rawUrl
            : rawUrl.startsWith('/')
                ? `https://www.bing.com${rawUrl}`
                : '';
        if (!fullUrl.startsWith('https://')) continue;
        const startDate = String((img && img.startdate) || out.length).trim();
        out.push({
            id: `bing_${startDate}`,
            title: cleanBingTitle(img),
            url: fullUrl
        });
    }
    return out;
}

async function syncBingDailyWallpapers() {
    if (!fs.existsSync(WALLPAPERS_PATH)) return { updated: false, count: 0 };
    const existing = JSON.parse(fs.readFileSync(WALLPAPERS_PATH, 'utf8'));
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 8000);
    try {
        const res = await fetch(BING_DAILY_URL, {
            signal: controller.signal,
            headers: { 'User-Agent': 'DuyTV-AutoPilot/2.2' }
        });
        if (!res.ok) return { updated: false, count: 0 };
        const json = await res.json();
        const dailyBing = parseBingPayload(json);
        if (dailyBing.length === 0) return { updated: false, count: 0 };
        existing.daily_bing = dailyBing;
        existing.updated_at = new Date().toISOString().slice(0, 10);
        fs.writeFileSync(WALLPAPERS_PATH, JSON.stringify(existing, null, 2) + '\n', 'utf8');
        console.log(`🖼️ Đã đồng bộ ${dailyBing.length} ảnh Bing Daily 1080p vào config/wallpapers.json (${dailyBing[0].title})`);
        return { updated: true, count: dailyBing.length };
    } catch (err) {
        console.warn(`⚠️ Không thể tải Bing Daily hôm nay (giữ danh sách cũ): ${err.message}`);
        return { updated: false, count: 0 };
    } finally {
        clearTimeout(timer);
    }
}

module.exports = { parseBingPayload, syncBingDailyWallpapers };

if (require.main === module) {
    syncBingDailyWallpapers().catch(err => {
        console.error(err);
        process.exitCode = 1;
    });
}
