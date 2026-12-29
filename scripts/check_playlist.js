const fs = require('node:fs');
const { execFileSync } = require('node:child_process');

const CORE_CHANNEL_IDS = ['vtv1_hd', 'vtv3_hd', 'thvl1_hd', 'htv7_hd', 'htv9_hd'];

function channelIds(text) {
  const ids = new Set();
  for (const line of String(text || '').split(/\r?\n/)) {
    if (!line.startsWith('#EXTINF:')) continue;
    const id = line.match(/\btvg-id="([^"]+)"/i)?.[1].trim().toLowerCase();
    if (id && !id.endsWith('_bk')) ids.add(id);
  }
  return ids;
}

function channelCount(text) {
  return channelIds(text).size;
}

function compareChannels(previous, candidate) {
  const oldIds = channelIds(previous);
  const newIds = channelIds(candidate);
  const retained = [...oldIds].filter(id => newIds.has(id)).length;
  return { before: oldIds.size, after: newIds.size, retained,
    valid: newIds.size >= 12 && retained * 5 >= oldIds.size * 4 };
}

function validateExtinfUrls(text) {
  const lines = String(text || '').split(/\r?\n/).map(s => s.trim()).filter(Boolean);
  let waitingUrl = false;
  for (const ln of lines) {
    if (ln.startsWith('#EXTINF:')) {
      if (waitingUrl) return false;
      waitingUrl = true;
    } else if (ln.startsWith('#')) {
      continue;
    } else if (waitingUrl) {
      if (!/^https?:\/\/\S+$/i.test(ln)) return false;
      waitingUrl = false;
    }
  }
  return !waitingUrl;
}

function validatePlaylistRelease(previous, candidate) {
  const oldIds = channelIds(previous);
  const newIds = channelIds(candidate);
  const retained = [...oldIds].filter(id => newIds.has(id)).length;
  const minRequired = oldIds.size >= 40 ? Math.max(44, Math.ceil(oldIds.size * 0.95)) : 12;
  const minRetained = oldIds.size >= 40 ? Math.ceil(oldIds.size * 0.95) : 0;
  const missingCore = oldIds.size >= 40
    ? CORE_CHANNEL_IDS.filter(id => oldIds.has(id) && !newIds.has(id))
    : [];
  const extinfOk = validateExtinfUrls(candidate);
  const valid = newIds.size >= minRequired && retained >= minRetained && missingCore.length === 0 && extinfOk;
  return {
    before: oldIds.size,
    after: newIds.size,
    retained,
    minRequired,
    minRetained,
    missingCore,
    extinfOk,
    valid
  };
}

function rollbackTvArtifacts(paths, baselineFn) {
  for (const p of paths) fs.writeFileSync(p, baselineFn(p), 'utf8');
  const sourcesPath = 'config/sources.json';
  if (fs.existsSync(sourcesPath)) {
    try {
      const baseRaw = baselineFn(sourcesPath);
      const baseSources = JSON.parse(baseRaw);
      const curSources = JSON.parse(fs.readFileSync(sourcesPath, 'utf8'));
      const nonTvChanged =
        JSON.stringify(baseSources.sources) !== JSON.stringify(curSources.sources) ||
        JSON.stringify(baseSources.sports_sources) !== JSON.stringify(curSources.sports_sources);
      if (!nonTvChanged) {
        // Không có thay đổi movie/sports độc lập -> rollback toàn bộ JSON (chống tăng generation/timestamp vô nghĩa!)
        fs.writeFileSync(sourcesPath, baseRaw, 'utf8');
      } else {
        curSources.playlist_sha256 = baseSources.playlist_sha256;
        curSources.dead_streams = baseSources.dead_streams || [];
        fs.writeFileSync(sourcesPath, JSON.stringify(curSources, null, 2), 'utf8');
      }
    } catch {
      fs.writeFileSync(sourcesPath, baselineFn(sourcesPath), 'utf8');
    }
  }
}

function checkPlaylist() {
  const paths = ['config/tv_channels_clean.m3u', 'app/src/main/assets/tv_channels_clean.m3u'];
  const baseline = p => execFileSync('git', ['show', 'HEAD:' + p], { encoding: 'utf8' });
  const candidate = fs.readFileSync(paths[0], 'utf8');
  const rel = validatePlaylistRelease(baseline(paths[0]), candidate);
  const consistent = candidate === fs.readFileSync(paths[1], 'utf8');
  console.log(`Kênh chính: ${rel.before} -> ${rel.after} (min=${rel.minRequired}). Giữ ${rel.retained} ID cũ. Thiếu core: [${rel.missingCore.join(',')}]. EXTINF hợp lệ: ${rel.extinfOk}. Hai playlist đồng bộ: ${consistent}`);
  if (consistent && rel.valid) return;

  console.warn('::warning::Playlist vi phạm ngưỡng release (lệch file, mất >5% kênh, thiếu kênh quốc gia cốt lõi hoặc EXTINF không có URL hợp lệ).');
  const guardMode = process.env.PLAYLIST_GUARD || 'block';
  if (guardMode === 'block' && process.env.GITHUB_ACTIONS === 'true') {
    rollbackTvArtifacts(paths, baseline);
    console.log('Đã rollback đồng bộ 2 playlist + playlist_sha256 + dead_streams về HEAD.');
  }
}

if (require.main === module) checkPlaylist();
module.exports = { channelCount, compareChannels, validatePlaylistRelease, validateExtinfUrls, CORE_CHANNEL_IDS };
