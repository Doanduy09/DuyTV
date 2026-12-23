const fs = require('node:fs');
const { execFileSync } = require('node:child_process');

function channelCount(text) {
  const ids = new Set();
  for (const line of text.split(/\r?\n/)) {
    if (!line.startsWith('#EXTINF:')) continue;
    const id = line.match(/\btvg-id="([^"]+)"/i)?.[1].trim().toLowerCase();
    if (id && !id.endsWith('_bk')) ids.add(id);
  }
  return ids.size;
}

function checkPlaylist() {
  const paths = ['config/tv_channels_clean.m3u', 'app/src/main/assets/tv_channels_clean.m3u'];
  const baseline = path => execFileSync('git', ['show', 'HEAD:' + path], { encoding: 'utf8' });
  const before = channelCount(baseline(paths[0]));
  const candidate = fs.readFileSync(paths[0], 'utf8');
  const after = channelCount(candidate);
  const consistent = candidate === fs.readFileSync(paths[1], 'utf8');
  console.log(`Kênh chính: ${before} -> ${after}. Hai playlist đồng bộ: ${consistent}`);
  if (consistent && after >= 12 && after * 5 >= before * 4) return;

  console.warn('::warning::Playlist lệch, còn dưới 12 kênh hoặc giảm trên 20% so với HEAD.');
  if (process.env.PLAYLIST_GUARD === 'block' && process.env.GITHUB_ACTIONS === 'true') {
    for (const path of paths) fs.writeFileSync(path, baseline(path));
    console.log('Giữ hai playlist từ HEAD. Các cập nhật khác tiếp tục.');
  }
}

if (require.main === module) checkPlaylist();
module.exports = { channelCount };
