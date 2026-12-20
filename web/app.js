(() => {
  'use strict';

  const M3U_SOURCES = [
    'https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/tv_channels_clean.m3u',
    'https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/tv_channels_clean.m3u'
  ];
  const EPG_SOURCES = [
    'https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/epg_vn.json',
    'https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/epg_vn.json'
  ];

  const state = {
    channels: [],
    epgMap: {},
    selectedGroup: 'TẤT CẢ',
    query: '',
    multiviewCount: 1,
    activeSlot: 0,
    slots: [null, null, null, null],
    hlsInstances: [null, null, null, null],
    lanBridgeUrl: localStorage.getItem('duytv_lan_bridge') || ''
  };

  function detectPlatformTag() {
    const ua = navigator.userAgent || '';
    if (typeof window.tizen !== 'undefined' || /Tizen/i.test(ua)) return 'SAMSUNG TIZEN TV';
    if (typeof window.webOSSystem !== 'undefined' || /Web0S|webOS/i.test(ua)) return 'LG webOS TV';
    if (/VIDAA|Hisense/i.test(ua)) return 'HISENSE VIDAA TV';
    if (/iPad|iPhone|iPod/i.test(ua)) return 'APPLE iOS · NATIVE HLS';
    if (/Macintosh/i.test(ua) && navigator.maxTouchPoints > 1) return 'iPadOS · NATIVE HLS';
    if (/Macintosh/i.test(ua)) return 'macOS · PWA';
    if (/Windows/i.test(ua)) return 'WINDOWS · PWA';
    if (/Linux/i.test(ua)) return 'LINUX · PWA';
    return 'DUYTV EVERYWHERE';
  }

  function normalizeEpgKey(name) {
    return (name || '')
      .normalize('NFD').replace(/[\u0300-\u036f]/g, '')
      .toLowerCase()
      .replace(/\b(hd|fhd|uhd|sd|4k|1080p|720p|vn|vietnam|kenh|channel)\b/g, ' ')
      .replace(/[^a-z0-9]+/g, '');
  }

  function getNowNextEpg(channelName) {
    const key = normalizeEpgKey(channelName);
    const items = state.epgMap[key];
    if (!Array.isArray(items) || !items.length) return { now: 'Đang phát trực tiếp', next: '' };
    const nowSec = Math.floor(Date.now() / 1000);
    const idx = items.findIndex((p) => nowSec >= p.s && nowSec < p.e);
    if (idx < 0) return { now: items[0].t || 'Đang phát trực tiếp', next: '' };
    return {
      now: items[idx].t || 'Đang phát trực tiếp',
      next: items[idx + 1]?.t || ''
    };
  }

  function parseM3U(text) {
    const lines = text.split(/\r?\n/);
    const map = new Map();
    let meta = null;
    for (const raw of lines) {
      const line = raw.trim();
      if (!line) continue;
      if (line.startsWith('#EXTINF')) {
        const name = line.includes(',') ? line.slice(line.lastIndexOf(',') + 1).trim() : 'Kênh TV';
        const logoM = line.match(/tvg-logo="([^"]*)"/i);
        const grpM = line.match(/group-title="([^"]*)"/i);
        meta = {
          name,
          logo: logoM ? logoM[1] : '',
          group: grpM && grpM[1] ? grpM[1] : 'Tổng Hợp'
        };
      } else if (!line.startsWith('#') && /^https?:\/\//i.test(line)) {
        const info = meta || { name: 'Kênh TV', logo: '', group: 'Tổng Hợp' };
        const key = info.name.toLowerCase();
        if (!map.has(key)) {
          map.set(key, {
            id: `ch_${map.size + 1}`,
            name: info.name,
            logo: info.logo,
            group: info.group,
            urls: [line],
            urlIndex: 0
          });
        } else {
          const ex = map.get(key);
          if (!ex.urls.includes(line)) ex.urls.push(line);
        }
        meta = null;
      }
    }
    return Array.from(map.values());
  }

  async function fetchFirstOk(urls) {
    for (const url of urls) {
      try {
        const res = await fetch(url, { cache: 'no-store' });
        if (res.ok) return await res.text();
      } catch (_) {}
    }
    return '';
  }

  function renderVideoGrid() {
    const grid = document.getElementById('videoGrid');
    grid.className = `video-grid grid-${state.multiviewCount}`;
    for (let i = state.multiviewCount; i < 4; i++) {
      destroySlotPlayer(i);
    }
    grid.innerHTML = '';
    for (let i = 0; i < state.multiviewCount; i++) {
      const slot = document.createElement('div');
      slot.className = `video-slot${i === state.activeSlot ? ' active-audio' : ''}`;
      slot.dataset.slot = String(i);
      const video = document.createElement('video');
      video.id = `videoSlot_${i}`;
      video.playsInline = true;
      video.autoplay = true;
      video.controls = state.multiviewCount === 1;
      video.muted = i !== state.activeSlot;
      video.setAttribute('x-webkit-airplay', 'allow');
      const label = document.createElement('div');
      label.className = 'slot-label';
      label.id = `slotLabel_${i}`;
      label.textContent = state.slots[i] ? `${i === state.activeSlot ? '🔊 ' : '🔇 '}${state.slots[i].name}` : `Khung #${i + 1}`;
      slot.appendChild(video);
      slot.appendChild(label);
      slot.addEventListener('click', () => {
        state.activeSlot = i;
        syncAudioSlot();
      });
      grid.appendChild(slot);
      if (state.slots[i]) attachStreamToSlot(i, state.slots[i]);
    }
  }

  function syncAudioSlot() {
    for (let i = 0; i < state.multiviewCount; i++) {
      const v = document.getElementById(`videoSlot_${i}`);
      const slotEl = document.querySelector(`.video-slot[data-slot="${i}"]`);
      const lbl = document.getElementById(`slotLabel_${i}`);
      if (v) v.muted = i !== state.activeSlot;
      if (slotEl) slotEl.classList.toggle('active-audio', i === state.activeSlot);
      if (lbl && state.slots[i]) {
        lbl.textContent = `${i === state.activeSlot ? '🔊 ' : '🔇 '}${state.slots[i].name}`;
      }
    }
    const ch = state.slots[state.activeSlot];
    if (ch) updateNowBar(ch);
  }

  function destroySlotPlayer(slotIdx) {
    if (state.hlsInstances[slotIdx]) {
      try { state.hlsInstances[slotIdx].destroy(); } catch (_) {}
      state.hlsInstances[slotIdx] = null;
    }
  }

  function attachStreamToSlot(slotIdx, channel) {
    const video = document.getElementById(`videoSlot_${slotIdx}`);
    if (!video || !channel) return;
    destroySlotPlayer(slotIdx);
    const streamUrl = channel.urls[channel.urlIndex % channel.urls.length];

    const fallbackNext = () => {
      if (channel.urls.length > 1) {
        channel.urlIndex = (channel.urlIndex + 1) % channel.urls.length;
        attachStreamToSlot(slotIdx, channel);
      }
    };

    if (video.canPlayType('application/vnd.apple.mpegurl')) {
      // Apple Safari / iOS / iPadOS / macOS / Apple TV Native HLS (ultra-low battery + AirPlay)
      video.src = streamUrl;
      video.onerror = fallbackNext;
      video.play().catch(() => {});
    } else if (window.Hls && window.Hls.isSupported()) {
      const hls = new window.Hls({
        lowLatencyMode: true,
        enableWorker: true,
        maxBufferLength: 15,
        manifestLoadingTimeOut: 4500,
        manifestLoadingMaxRetry: 1
      });
      hls.loadSource(streamUrl);
      hls.attachMedia(video);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => video.play().catch(() => {}));
      hls.on(window.Hls.Events.ERROR, (_, data) => {
        if (data && data.fatal) fallbackNext();
      });
      state.hlsInstances[slotIdx] = hls;
    } else {
      video.src = streamUrl;
      video.play().catch(() => {});
    }
    syncAudioSlot();
  }

  function playChannel(channel) {
    state.slots[state.activeSlot] = channel;
    attachStreamToSlot(state.activeSlot, channel);
    updateNowBar(channel);
    renderChannelList();
  }

  function updateNowBar(ch) {
    const epg = getNowNextEpg(ch.name);
    document.getElementById('nowTitle').textContent = `🔴 ${ch.name} (Link ${ch.urlIndex + 1}/${ch.urls.length})`;
    document.getElementById('nowEpg').textContent = epg.next ? `📺 ${epg.now}  •  Tiếp: ${epg.next}` : `📺 ${epg.now}`;
  }

  function getFilteredChannels() {
    const q = state.query.trim().toLowerCase();
    return state.channels.filter((c) => {
      const okGroup = state.selectedGroup === 'TẤT CẢ' || c.group === state.selectedGroup;
      const okQuery = !q || c.name.toLowerCase().includes(q) || c.group.toLowerCase().includes(q);
      return okGroup && okQuery;
    });
  }

  function renderGroups() {
    const bar = document.getElementById('groupBar');
    const groups = ['TẤT CẢ', ...Array.from(new Set(state.channels.map((c) => c.group)))];
    bar.innerHTML = '';
    groups.slice(0, 14).forEach((g) => {
      const btn = document.createElement('button');
      btn.className = `group-chip${g === state.selectedGroup ? ' active' : ''}`;
      btn.textContent = g;
      btn.addEventListener('click', () => {
        state.selectedGroup = g;
        renderGroups();
        renderChannelList();
      });
      bar.appendChild(btn);
    });
  }

  function renderChannelList() {
    const container = document.getElementById('channelList');
    const list = getFilteredChannels();
    const activeCh = state.slots[state.activeSlot];
    container.innerHTML = '';
    list.forEach((ch) => {
      const epg = getNowNextEpg(ch.name);
      const item = document.createElement('button');
      item.className = `channel-item${activeCh && activeCh.id === ch.id ? ' playing' : ''}`;
      item.tabIndex = 0;
      item.innerHTML = `
        ${ch.logo ? `<img class="ch-logo" src="${ch.logo}" alt="" loading="lazy" onerror="this.style.display='none'" />` : ''}
        <div class="ch-meta">
          <div class="ch-name">${ch.name}</div>
          <div class="ch-epg">${epg.now}</div>
        </div>
        <span class="ch-badge">${ch.urls.length > 1 ? `${ch.urls.length} link` : 'LIVE'}</span>
      `;
      item.addEventListener('click', () => playChannel(ch));
      container.appendChild(item);
    });
  }

  function stepChannel(delta) {
    const list = getFilteredChannels();
    if (!list.length) return;
    const cur = state.slots[state.activeSlot];
    const idx = cur ? list.findIndex((c) => c.id === cur.id) : -1;
    const nextIdx = (idx + delta + list.length) % list.length;
    playChannel(list[nextIdx]);
  }

  function openModal(title, html) {
    document.getElementById('modalTitle').textContent = title;
    document.getElementById('modalBody').innerHTML = html;
    document.getElementById('modalBackdrop').classList.remove('hidden');
  }

  function closeModal() {
    document.getElementById('modalBackdrop').classList.add('hidden');
  }

  function showEpgModal() {
    const rows = getFilteredChannels().slice(0, 40).map((ch) => {
      const epg = getNowNextEpg(ch.name);
      return `<div class="epg-row"><strong>${ch.name}</strong><span style="color:#00E676">${epg.now}</span><span>${epg.next || '—'}</span></div>`;
    }).join('');
    openModal('📅 Lịch Phát Sóng EPG 2D (DuyTV Everywhere)', rows || '<p>Đang đồng bộ lịch phát sóng...</p>');
  }

  function showLanBridgeModal() {
    const savedHub = localStorage.getItem('duybox_hub_url') || 'http://192.168.1.114:8899/web';
    openModal('📺 DuyBox Cinema Glass · Trung Tâm Đa Tivi (LAN)', `
      <p style="font-size:13px;color:#CBD5E1;line-height:1.5">
        Trang này (<b>doanduy09.github.io</b>) chạy trên <b>HTTPS</b> nên trình duyệt chặn gọi thẳng vào thiết bị LAN HTTP.
        Để mở <b>đầy đủ giao diện Cinema Glass giống hệt màn hình Tivi</b> (tự quét điện thoại, tab riêng từng Tivi, thêm Remote/Loa Bluetooth, xem hình 16:9 &amp; chuột), anh mở trực tiếp 1 trong 3 địa chỉ LAN đồng bộ sau:
      </p>
      <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:8px;margin:10px 0">
        <a class="pill-btn" style="text-align:center;text-decoration:none" href="http://192.168.1.114:8899/web" target="_blank" rel="noopener">📱 Hub Z Flip5 (.114)</a>
        <a class="pill-btn" style="text-align:center;text-decoration:none" href="http://192.168.1.240:8899/web" target="_blank" rel="noopener">📱 Hub Z Flip3 (.240)</a>
        <a class="pill-btn" style="text-align:center;text-decoration:none" href="http://192.168.1.1" target="_blank" rel="noopener">🛜 LuCI Router (📺 DuyBox TV)</a>
      </div>
      <p style="font-size:12px;color:#94A3B8;margin-top:8px">Hoặc lưu URL Hub DuyBox tùy chỉnh của anh:</p>
      <input id="lanUrlInput" class="field-input" value="${savedHub}" />
      <button id="btnOpenCustomHub" class="pill-btn" style="margin-top:6px">🚀 Mở Trung Tâm DuyBox Đã Lưu</button>
    `);
    document.getElementById('btnOpenCustomHub')?.addEventListener('click', () => {
      const base = (document.getElementById('lanUrlInput')?.value || '').trim();
      if (!/^http:\/\/(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i.test(base)) return;
      localStorage.setItem('duybox_hub_url', base);
      window.open(base, '_blank', 'noopener');
    });
  }

  function showCustomSourceModal() {
    openModal('➕ Nạp Nguồn M3U / Xtream Codes Trực Tiếp', `
      <p style="font-size:13px;color:#CBD5E1">Dán link danh sách kênh M3U hoặc URL Xtream <code>get.php</code>:</p>
      <input id="customM3uInput" class="field-input" placeholder="https://example.com/playlist.m3u" />
      <button id="btnLoadCustomM3u" class="pill-btn">📥 Tải Danh Sách Kênh</button>
      <div id="customSrcMsg" style="font-size:12px;color:#00E676"></div>
    `);
    document.getElementById('btnLoadCustomM3u')?.addEventListener('click', async () => {
      const url = (document.getElementById('customM3uInput')?.value || '').trim();
      const msg = document.getElementById('customSrcMsg');
      if (!/^https?:\/\//i.test(url)) return;
      const txt = await fetchFirstOk([url]);
      const parsed = parseM3U(txt);
      if (parsed.length) {
        state.channels = [...parsed, ...state.channels];
        renderGroups();
        renderChannelList();
        msg.textContent = `✅ Đã thêm ${parsed.length} kênh mới!`;
      } else {
        msg.textContent = '⚠️ Không đọc được danh sách kênh từ URL này (kiểm tra CORS hoặc định dạng M3U).';
      }
    });
  }

  // TV D-Pad Spatial Navigation & Desktop Keyboard Shortcuts
  document.addEventListener('keydown', (e) => {
    if (document.activeElement && document.activeElement.tagName === 'INPUT') return;
    if (e.key === 'Escape' || e.key === 'Backspace' || e.keyCode === 10009 || e.keyCode === 461) {
      if (!document.getElementById('modalBackdrop').classList.contains('hidden')) {
        e.preventDefault();
        closeModal();
      }
    } else if (e.key === 'PageUp' || e.key === 'ChannelUp' || e.keyCode === 427) {
      e.preventDefault();
      stepChannel(1);
    } else if (e.key === 'PageDown' || e.key === 'ChannelDown' || e.keyCode === 428) {
      e.preventDefault();
      stepChannel(-1);
    } else if (e.key === ' ') {
      const v = document.getElementById(`videoSlot_${state.activeSlot}`);
      if (v) { e.preventDefault(); v.paused ? v.play() : v.pause(); }
    } else if (e.key.toLowerCase() === 'f') {
      document.getElementById('videoGrid')?.requestFullscreen?.().catch(() => {});
    } else if (e.key.toLowerCase() === 'm') {
      const v = document.getElementById(`videoSlot_${state.activeSlot}`);
      if (v) v.muted = !v.muted;
    }
  });

  async function init() {
    document.getElementById('osBadge').textContent = detectPlatformTag();
    renderVideoGrid();

    document.getElementById('searchInput').addEventListener('input', (e) => {
      state.query = e.target.value || '';
      renderChannelList();
    });
    document.getElementById('btnEpg').addEventListener('click', showEpgModal);
    document.getElementById('btnLanBridge').addEventListener('click', showLanBridgeModal);
    document.getElementById('btnCustomSource').addEventListener('click', showCustomSourceModal);
    document.getElementById('btnCloseModal').addEventListener('click', closeModal);
    document.getElementById('btnPrevCh').addEventListener('click', () => stepChannel(-1));
    document.getElementById('btnNextCh').addEventListener('click', () => stepChannel(1));
    document.getElementById('btnBackup').addEventListener('click', () => {
      const ch = state.slots[state.activeSlot];
      if (!ch || ch.urls.length <= 1) return;
      ch.urlIndex = (ch.urlIndex + 1) % ch.urls.length;
      attachStreamToSlot(state.activeSlot, ch);
      updateNowBar(ch);
    });
    document.getElementById('btnFullscreen').addEventListener('click', () => {
      document.getElementById('videoGrid')?.requestFullscreen?.().catch(() => {});
    });
    document.getElementById('btnMultiview').addEventListener('click', () => {
      state.multiviewCount = state.multiviewCount === 1 ? 2 : state.multiviewCount === 2 ? 4 : 1;
      if (state.activeSlot >= state.multiviewCount) state.activeSlot = 0;
      for (let i = 0; i < state.multiviewCount; i++) {
        if (!state.slots[i] && state.channels[i]) state.slots[i] = state.channels[i];
      }
      document.getElementById('btnMultiview').textContent = `📺 Multiview: ${state.multiviewCount}`;
      renderVideoGrid();
    });

    if ('serviceWorker' in navigator) {
      navigator.serviceWorker.register('./sw.js').catch(() => {});
    }

    const [m3uText, epgText] = await Promise.all([
      fetchFirstOk(M3U_SOURCES),
      fetchFirstOk(EPG_SOURCES)
    ]);
    try {
      const parsedEpg = JSON.parse(epgText || '{}');
      state.epgMap = parsedEpg.channels || parsedEpg || {};
    } catch (_) {}
    state.channels = parseM3U(m3uText);
    renderGroups();
    renderChannelList();
    if (state.channels.length) playChannel(state.channels[0]);
  }

  window.addEventListener('DOMContentLoaded', init);
})();
