const assert = require('node:assert/strict');
const { channelCount, compareChannels, validatePlaylistRelease, validateExtinfUrls } = require('./check_playlist');

function playlist(count, start = 0) {
  return Array.from({ length: count }, (_, i) => `#EXTINF:-1 tvg-id="VTV${start + i}",TV`).join('\n');
}

function fullPlaylist(ids) {
  return ['#EXTM3U', ...ids.map(id => `#EXTINF:-1 tvg-id="${id}",${id}\nhttps://cdn.example/${id}.m3u8`)].join('\n');
}

assert.equal(channelCount(playlist(2) + '\r\n#EXTINF:-1 tvg-id="vtv1",TV\n#EXTINF:-1 tvg-id="vtv1_bk",TV'), 2);
assert.equal(compareChannels('', playlist(11)).valid, false);
assert.equal(compareChannels('', playlist(12)).valid, true);
assert.equal(compareChannels(playlist(15), playlist(15, 3)).valid, true);
assert.deepEqual(compareChannels(playlist(15), playlist(15, 4)),
  { before: 15, after: 15, retained: 11, valid: false });
assert.equal(compareChannels(playlist(47), playlist(38)).valid, true);
assert.equal(compareChannels(playlist(47), playlist(37)).valid, false);

// Part A strict release guard tests (A08-A10)
const base47 = ['vtv1_hd', 'vtv3_hd', 'thvl1_hd', 'htv7_hd', 'htv9_hd', ...Array.from({ length: 42 }, (_, i) => `ch_${i}`)];
assert.equal(validatePlaylistRelease(fullPlaylist(base47), fullPlaylist(base47)).valid, true);
assert.equal(validatePlaylistRelease(fullPlaylist(base47), fullPlaylist(base47.slice(0, 37))).valid, false);
assert.equal(validatePlaylistRelease(fullPlaylist(base47), fullPlaylist(base47.slice(0, 44))).valid, false);
assert.equal(validatePlaylistRelease(fullPlaylist(base47), fullPlaylist(base47.filter(x => x !== 'vtv1_hd'))).valid, false);
// P1-05: Replacing all 42 non-core channels while keeping only 5 core IDs must FAIL retention guard!
const replaced42 = ['vtv1_hd', 'vtv3_hd', 'thvl1_hd', 'htv7_hd', 'htv9_hd', ...Array.from({ length: 42 }, (_, i) => `fake_${i}`)];
assert.equal(validatePlaylistRelease(fullPlaylist(base47), fullPlaylist(replaced42)).valid, false);
assert.equal(validateExtinfUrls('#EXTM3U\n#EXTINF:-1 tvg-id="a",A\n#EXTINF:-1 tvg-id="b",B\nhttps://cdn.example/b.m3u8'), false);
assert.equal(validateExtinfUrls('#EXTM3U\n#EXTINF:-1 tvg-id="a",A\nhttps://cdn.example/a.m3u8'), true);
console.log('Playlist ID retention + Part A strict release guard tests passed');
