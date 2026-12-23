const fs = require('node:fs');
const { execFileSync } = require('node:child_process');

function channelIds(text) {
  const ids = new Set();
  for (const line of text.split(/\r?\n/)) {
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

function checkPlaylist() {
  const paths = ['config/tv_channels_clean.m3u', 'app/src/main/assets/tv_channels_clean.m3u'];
  const baseline = path => execFileSync('git', ['show', 'HEAD:' + path], { encoding: 'utf8' });
  const candidate = fs.readFileSync(paths[0], 'utf8');
  const { before, after, retained, valid } = compareChannels(baseline(paths[0]), candidate);
  const consistent = candidate === fs.readFileSync(paths[1], 'utf8');
  console.log(`Kênh chính: ${before} -> ${after}. Giữ ${retained} ID cũ. Hai playlist đồng bộ: ${consistent}`);
  if (consistent && valid) return;

  console.warn('::warning::Playlist lệch, còn dưới 12 kênh hoặc mất trên 20% ID cũ so với HEAD.');
  if (process.env.PLAYLIST_GUARD === 'block' && process.env.GITHUB_ACTIONS === 'true') {
    for (const path of paths) fs.writeFileSync(path, baseline(path));
    console.log('Giữ hai playlist từ HEAD. Các cập nhật khác tiếp tục.');
  }
}

if (require.main === module) checkPlaylist();
module.exports = { channelCount, compareChannels };
