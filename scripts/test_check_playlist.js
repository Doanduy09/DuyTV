const assert = require('node:assert/strict');
const { channelCount, compareChannels } = require('./check_playlist');

function playlist(count, start = 0) {
  return Array.from({ length: count }, (_, i) => `#EXTINF:-1 tvg-id="VTV${start + i}",TV`).join('\n');
}

assert.equal(channelCount(playlist(2) + '\r\n#EXTINF:-1 tvg-id="vtv1",TV\n#EXTINF:-1 tvg-id="vtv1_bk",TV'), 2);
assert.equal(compareChannels('', playlist(11)).valid, false);
assert.equal(compareChannels('', playlist(12)).valid, true);
assert.equal(compareChannels(playlist(15), playlist(15, 3)).valid, true);
assert.deepEqual(compareChannels(playlist(15), playlist(15, 4)),
  { before: 15, after: 15, retained: 11, valid: false });
assert.equal(compareChannels(playlist(47), playlist(38)).valid, true);
assert.equal(compareChannels(playlist(47), playlist(37)).valid, false);
console.log('Playlist ID retention tests passed');
