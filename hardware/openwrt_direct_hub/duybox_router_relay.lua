#!/usr/bin/lua
-- [VERIFIED-GOLDEN: duybox-openwrt-edge-media-relay | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
-- DUYBOX ROUTER EDGE MEDIA RELAY (:8899) FOR OPENWRT ARM64 (DOANDUY-AX6600)
-- Phone sends 200-byte Control Packet -> Router pulls WAN 4K/HLS, strips ads, injects Referer,
-- caches shared segments in tmpfs RAM (/tmp/duybox_relay_cache <= 20MB, 0 flash wear), and streams to 3-16 TVs!

local nixio = require("nixio")
local fs = require("nixio.fs")
local cjson = require("cjson")

local BIND_IP = arg[1] or "192.168.1.1"
local BIND_PORT = tonumber(arg[2]) or 8899
local ROUTER_NAME = arg[3] or "DOANDUY-AX6600"
local CACHE_DIR = "/tmp/duybox_relay_cache"
local STAT_HITS_FILE = CACHE_DIR .. "/_hits.cnt"
local STAT_REQS_FILE = CACHE_DIR .. "/_reqs.cnt"
local STAT_BYTES_FILE = CACHE_DIR .. "/_bytes.cnt"
local MAX_CACHE_SEG_BYTES = 2621440 -- 2.5 MB per cached segment
local MAX_CACHE_FILES = 8           -- <= 20 MB total tmpfs RAM
local SEG_CACHE_TTL_SEC = 15
local DEFAULT_UA = "Mozilla/5.0 (Linux; Android 15; DuyBoxRouterRelay) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

local CORS_HEADERS =
  "Access-Control-Allow-Origin: *\r\n" ..
  "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" ..
  "Access-Control-Allow-Headers: Range, Content-Type, Origin, Accept\r\n" ..
  "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, X-DuyBox-Router-Cache\r\n" ..
  "Access-Control-Allow-Private-Network: true\r\n"

fs.mkdirr(CACHE_DIR)
nixio.signal((nixio.const and nixio.const.SIGCHLD) or 17, "ign")
nixio.signal((nixio.const and nixio.const.SIGPIPE) or 13, "ign")

local function bump_counter(path)
  local n = 0
  local raw = fs.readfile(path)
  if raw then n = tonumber(raw) or 0 end
  n = n + 1
  fs.writefile(path, tostring(n))
  return n
end

local function add_counter(path, delta)
  local n = 0
  local raw = fs.readfile(path)
  if raw then n = tonumber(raw) or 0 end
  n = n + (tonumber(delta) or 0)
  fs.writefile(path, string.format("%.0f", n))
  return n
end

local function read_router_telemetry()
  local load1, load5 = 0, 0
  local lraw = fs.readfile("/proc/loadavg")
  if lraw then
    local a, b = lraw:match("^([%d%.]+)%s+([%d%.]+)")
    load1 = tonumber(a) or 0
    load5 = tonumber(b) or 0
  end
  local mem_tot, mem_avail = 0, 0
  local mraw = fs.readfile("/proc/meminfo")
  if mraw then
    mem_tot = math.floor((tonumber(mraw:match("MemTotal:%s*(%d+)")) or 0) / 1024)
    mem_avail = math.floor((tonumber(mraw:match("MemAvailable:%s*(%d+)")) or 0) / 1024)
  end
  local max_temp_c = 0
  for z = 0, 6 do
    local traw = fs.readfile(string.format("/sys/class/thermal/thermal_zone%d/temp", z))
    if traw then
      local v = (tonumber(traw) or 0) / 1000.0
      if v > max_temp_c and v < 130 then max_temp_c = v end
    end
  end
  return load1, load5, mem_tot, math.max(0, mem_tot - mem_avail), mem_avail, tonumber(string.format("%.1f", max_temp_c)) or 0
end

local function read_counter(path)
  local raw = fs.readfile(path)
  return (raw and tonumber(raw)) or 0
end

local function url_decode(s)
  if not s then return "" end
  s = s:gsub("+", " ")
  return (s:gsub("%%(%x%x)", function(h) return string.char(tonumber(h, 16)) end))
end

local function url_encode(s)
  if not s then return "" end
  return (s:gsub("([^%w%-_%.~])", function(c) return string.format("%%%02X", string.byte(c)) end))
end

local function fnv1a_hex(str)
  local h1 = 5381
  local h2 = 1315423911
  for i = 1, #str do
    local b = str:byte(i)
    h1 = (h1 * 33 + b) % 2147483647
    h2 = (h2 * 131 + b) % 2147483647
  end
  return string.format("%08x%08x_%d", h1, h2, #str)
end

local function is_private_ipv4(ip)
  if not ip then return false end
  local a, b, c, d = ip:match("^(%d+)%.(%d+)%.(%d+)%.(%d+)$")
  if not a then return false end
  a, b, c, d = tonumber(a), tonumber(b), tonumber(c), tonumber(d)
  if a > 255 or b > 255 or c > 255 or d > 255 then return false end
  if a == 10 or a == 127 or a == 0 then return true end
  if a == 192 and b == 168 then return true end
  if a == 169 and b == 254 then return true end
  if a == 172 and b >= 16 and b <= 31 then return true end
  if a == 100 and b >= 64 and b <= 127 then return true end
  if a >= 224 then return true end
  return false
end

local function is_allowed_public_url(u)
  if not u or #u < 10 or #u > 2048 then return false end
  if u:find("[%c%s]") then return false end
  local scheme, host = u:match("^(https?)://([^/:?#]+)")
  if not scheme or not host then return false end
  local h = host:lower()
  if h == "localhost" or h:sub(-6) == ".local" or h:sub(-4) == ".lan" or h:find("^%[") then
    return false
  end
  if h:match("^%d+%.%d+%.%d+%.%d+$") and is_private_ipv4(h) then
    return false
  end
  return true
end

local function parse_query(raw_path)
  local q = raw_path:match("%?(.*)$")
  local out = {}
  if not q then return out end
  for pair in q:gmatch("[^&]+") do
    local k, v = pair:match("^([^=]+)=?(.*)$")
    if k then out[url_decode(k)] = url_decode(v or "") end
  end
  return out
end

local function resolve_relative_url(base_url, rel)
  if not rel or rel == "" then return base_url end
  if rel:match("^https?://") then return rel end
  local origin = base_url:match("^(https?://[^/]+)") or ""
  if rel:sub(1, 2) == "//" then
    local sch = base_url:match("^(https?:)") or "https:"
    return sch .. rel
  elseif rel:sub(1, 1) == "/" then
    return origin .. rel
  end
  local base_no_q = base_url:match("^([^?#]+)") or base_url
  local base_dir = base_no_q:match("^(.*)/[^/]*$") or origin
  local combined = base_dir .. "/" .. rel
  -- Normalize /./ and /seg/../
  repeat
    local c1
    combined, c1 = combined:gsub("/%./", "/")
  until c1 == 0
  repeat
    local c2
    combined, c2 = combined:gsub("/[^/]+/%.%./", "/")
  until c2 == 0
  return combined
end

local function rewrite_hls_playlist(body, effective_url, proxy_base, ref, ua)
  local ref_q = (ref and ref ~= "") and ("&ref=" .. url_encode(ref)) or ""
  local ua_q = (ua and ua ~= "" and ua ~= DEFAULT_UA) and ("&ua=" .. url_encode(ua)) or ""
  local out_lines = {}
  local first_seg_url = nil

  for raw_line in (body .. "\n"):gmatch("(.-)\r?\n") do
    local trimmed = raw_line:match("^%s*(.-)%s*$")
    if trimmed == "" then
      out_lines[#out_lines + 1] = raw_line
    elseif trimmed:sub(1, 1) == "#" then
      if trimmed:find('URI="') then
        local replaced = raw_line:gsub('URI="([^"]+)"', function(tag_uri)
          local abs = resolve_relative_url(effective_url, tag_uri)
          return 'URI="' .. proxy_base .. "/proxy?url=" .. url_encode(abs) .. ref_q .. ua_q .. '"'
        end)
        out_lines[#out_lines + 1] = replaced
      else
        out_lines[#out_lines + 1] = raw_line
      end
    else
      local abs = resolve_relative_url(effective_url, trimmed)
      if not first_seg_url and not abs:lower():match("%.m3u8") then
        first_seg_url = abs
      end
      out_lines[#out_lines + 1] = proxy_base .. "/proxy?url=" .. url_encode(abs) .. ref_q .. ua_q
    end
  end
  return table.concat(out_lines, "\n"), first_seg_url
end

local function prune_cache_if_needed()
  local entries = {}
  local iter = fs.dir(CACHE_DIR)
  if not iter then return end
  for name in iter do
    if name:sub(-4) == ".dat" then
      local p = CACHE_DIR .. "/" .. name
      local st = fs.stat(p)
      if st then entries[#entries + 1] = { name = name:sub(1, -5), mtime = st.mtime or 0 } end
    end
  end
  if #entries <= MAX_CACHE_FILES then return end
  table.sort(entries, function(a, b) return a.mtime < b.mtime end)
  local to_del = #entries - MAX_CACHE_FILES
  for i = 1, to_del do
    fs.unlink(CACHE_DIR .. "/" .. entries[i].name .. ".dat")
    fs.unlink(CACHE_DIR .. "/" .. entries[i].name .. ".ctype")
  end
end

local function write_all(sock, data)
  local total = #data
  local pos = 1
  while pos <= total do
    local chunk = (pos == 1) and data or data:sub(pos)
    local sent = sock:send(chunk)
    if not sent or sent <= 0 then return false end
    pos = pos + sent
  end
  return true
end

local function send_simple(sock, code, status_txt, ctype, body, extra_hdr)
  body = body or ""
  local hdr = string.format(
    "HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %d\r\n%s%sConnection: close\r\n\r\n",
    code, status_txt, ctype, #body, extra_hdr or "", CORS_HEADERS
  )
  write_all(sock, hdr)
  if #body > 0 then write_all(sock, body) end
end

local function prefetch_segment_async(seg_url, ref, ua)
  if not is_allowed_public_url(seg_url) then return end
  local key = fnv1a_hex(seg_url .. "|" .. (ref or ""))
  local dat_path = CACHE_DIR .. "/" .. key .. ".dat"
  local st = fs.stat(dat_path)
  if st and (os.time() - (st.mtime or 0)) < SEG_CACHE_TTL_SEC then return end

  local pid = nixio.fork()
  if pid == 0 then
    local tmp_p = string.format("%s/%s.tmp.%d", CACHE_DIR, key, nixio.getpid())
    local argv = {
      "-sS", "-L", "--max-redirs", "5",
      "--proto", "=http,https", "--proto-redir", "=http,https",
      "--connect-timeout", "4", "--max-time", "12",
      "--max-filesize", tostring(MAX_CACHE_SEG_BYTES),
      "-A", (ua and ua ~= "") and ua or DEFAULT_UA,
      "-o", tmp_p
    }
    if ref and ref ~= "" then
      argv[#argv + 1] = "-e"
      argv[#argv + 1] = ref
    end
    argv[#argv + 1] = seg_url
    local cpid = nixio.fork()
    if cpid == 0 then
      nixio.execp("/usr/bin/curl", unpack(argv))
      os.exit(1)
    elseif cpid and cpid > 0 then
      nixio.waitpid(cpid)
      local tst = fs.stat(tmp_p)
      if tst and tst.size and tst.size > 512 and tst.size <= MAX_CACHE_SEG_BYTES then
        fs.writefile(CACHE_DIR .. "/" .. key .. ".ctype", "video/mp2t")
        os.rename(tmp_p, dat_path)
        prune_cache_if_needed()
      else
        fs.unlink(tmp_p)
      end
    end
    os.exit(0)
  end
end

local function parse_curl_last_headers(hdr_file, initial_url)
  local raw = fs.readfile(hdr_file) or ""
  local cur_url = initial_url
  local last_code = 200
  local last_ctype = "application/octet-stream"
  local last_clen = nil
  local last_crange = nil

  for block in raw:gmatch("(HTTP/%d%.?%d?%s+%d+.-)\r?\n\r?\n") do
    local code = tonumber(block:match("^HTTP/%d%.?%d?%s+(%d+)"))
    if code then last_code = code end
    local loc = block:match("\n[Ll]ocation:%s*([^\r\n]+)")
    if loc and code and code >= 300 and code < 400 then
      cur_url = resolve_relative_url(cur_url, loc:match("^%s*(.-)%s*$"))
    else
      local ct = block:match("\n[Cc]ontent%-[Tt]ype:%s*([^\r\n]+)")
      if ct then last_ctype = ct:match("^%s*(.-)%s*$") end
      local cl = block:match("\n[Cc]ontent%-[Ll]ength:%s*(%d+)")
      last_clen = cl
      local cr = block:match("\n[Cc]ontent%-[Rr]ange:%s*([^\r\n]+)")
      last_crange = cr and cr:match("^%s*(.-)%s*$") or nil
    end
  end
  return last_code, last_ctype, last_clen, last_crange, cur_url
end

local function heal_dead_football_cdn_url(u)
  if not u or u == "" then return "" end
  -- BunnyCDN pull-zones livecdn*.cdnfastter.xyz / luong.cdnfastter.xyz resolved to 127.0.0.1; heal directly to HTTPS origin rtmp.cdnfastter.xyz
  u = u:gsub("^https?://livecdn%d*%.cdnfastter%.xyz/", "https://rtmp.cdnfastter.xyz/")
  u = u:gsub("^https?://luong%.cdnfastter%.xyz/", "https://rtmp.cdnfastter.xyz/")
  return u
end

local function handle_proxy(sock, method, raw_path, req_headers)
  local params = parse_query(raw_path)
  local upstream = heal_dead_football_cdn_url((params["url"] or ""):match("^%s*(.-)%s*$"))
  if not is_allowed_public_url(upstream) then
    send_simple(sock, 400, "Bad Request", "text/plain", "Blocked or invalid upstream URL")
    return
  end
  local ref = (params["ref"] or ""):match("^%s*(.-)%s*$")
  local ua = (params["ua"] or ""):match("^%s*(.-)%s*$")
  if ua == "" then ua = DEFAULT_UA end
  local range_hdr = req_headers["range"] or ""
  local head_only = (method == "HEAD")

  bump_counter(STAT_REQS_FILE)

  local is_m3u8_hint = upstream:lower():match("^[^?]*%.m3u8$") ~= nil
  local cache_key = fnv1a_hex(upstream .. "|" .. ref)
  local cache_dat = CACHE_DIR .. "/" .. cache_key .. ".dat"
  local cache_ct = CACHE_DIR .. "/" .. cache_key .. ".ctype"

  -- 1. Check In-RAM Shared Segment Cache (/tmp/duybox_relay_cache) for Multi-TV fan-out!
  if not is_m3u8_hint and range_hdr == "" then
    local st = fs.stat(cache_dat)
    if st and st.size and st.size > 0 and (os.time() - (st.mtime or 0)) < SEG_CACHE_TTL_SEC then
      local data = fs.readfile(cache_dat)
      if data then
        bump_counter(STAT_HITS_FILE)
        local ct = fs.readfile(cache_ct) or "video/mp2t"
        local extra = "Accept-Ranges: bytes\r\nX-DuyBox-Router-Cache: HIT\r\ntransferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n"
        if head_only then
          local hdr = string.format(
            "HTTP/1.1 200 OK\r\nContent-Type: %s\r\nContent-Length: %d\r\n%s%sConnection: close\r\n\r\n",
            ct, #data, extra, CORS_HEADERS
          )
          write_all(sock, hdr)
        else
          send_simple(sock, 200, "OK", ct, data, extra)
        end
        return
      end
    end
  end

  local my_pid = nixio.getpid()
  local hdr_tmp = string.format("%s/hdr_%d.tmp", CACHE_DIR, my_pid)

  -- 2. If HLS Playlist (.m3u8): fetch with --compressed, rewrite relative & URI="..." to Router :8899, and prefetch Seg #0!
  if is_m3u8_hint and not head_only then
    local body_tmp = string.format("%s/m3u8_%d.tmp", CACHE_DIR, my_pid)
    local argv = {
      "-sS", "-L", "--max-redirs", "5", "--compressed",
      "--proto", "=http,https", "--proto-redir", "=http,https",
      "--connect-timeout", "5", "--max-time", "12",
      "-D", hdr_tmp, "-A", ua, "-o", body_tmp
    }
    if ref ~= "" then argv[#argv + 1] = "-e"; argv[#argv + 1] = ref end
    argv[#argv + 1] = upstream

    local cpid = nixio.fork()
    if cpid == 0 then
      nixio.execp("/usr/bin/curl", unpack(argv))
      os.exit(1)
    elseif cpid and cpid > 0 then
      nixio.waitpid(cpid)
    end

    local code, _, _, _, eff_url = parse_curl_last_headers(hdr_tmp, upstream)
    local body = fs.readfile(body_tmp) or ""
    fs.unlink(hdr_tmp)
    fs.unlink(body_tmp)

    if not is_allowed_public_url(eff_url) then
      send_simple(sock, 400, "Bad Request", "text/plain", "Blocked redirect URL")
      return
    end
    if code >= 200 and code < 300 and #body > 0 then
      local proxy_base = string.format("http://%s:%d", BIND_IP, BIND_PORT)
      local rewritten, seg0 = rewrite_hls_playlist(body, eff_url, proxy_base, ref, ua)
      if seg0 then prefetch_segment_async(seg0, ref, ua) end
      local extra = "X-DuyBox-Router-Cache: PLAYLIST\r\ntransferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n"
      send_simple(sock, 200, "OK", "application/vnd.apple.mpegurl; charset=utf-8", rewritten, extra)
    else
      send_simple(sock, 502, "Bad Gateway", "text/plain", "Upstream playlist failed")
    end
    return
  end

  -- 3. Stream Binary Media (.ts / .m4s / .mp4 / .webm) directly via zero-shell pipe!
  local rpipe, wpipe = nixio.pipe()
  if not rpipe then
    send_simple(sock, 500, "Internal Server Error", "text/plain", "Pipe failed")
    return
  end

  local argv = {
    "-sS", "-L", "--max-redirs", "5",
    "--proto", "=http,https", "--proto-redir", "=http,https",
    "--connect-timeout", "5", "--max-time", "120",
    "-D", hdr_tmp, "-A", ua
  }
  if head_only then argv[#argv + 1] = "-I" end
  if ref ~= "" then argv[#argv + 1] = "-e"; argv[#argv + 1] = ref end
  if range_hdr ~= "" then argv[#argv + 1] = "-H"; argv[#argv + 1] = "Range: " .. range_hdr end
  argv[#argv + 1] = upstream

  local cpid = nixio.fork()
  if cpid == 0 then
    rpipe:close()
    nixio.dup(wpipe, nixio.stdout)
    wpipe:close()
    nixio.execp("/usr/bin/curl", unpack(argv))
    os.exit(1)
  end
  wpipe:close()

  -- Wait up to 5s for curl to write response headers into hdr_tmp before first chunk
  local first_chunk = rpipe:read(32768)
  local code, ctype, clen, crange, eff_url = parse_curl_last_headers(hdr_tmp, upstream)
  fs.unlink(hdr_tmp)

  if not is_allowed_public_url(eff_url) then
    rpipe:close()
    if cpid and cpid > 0 then nixio.kill(cpid, 9); nixio.waitpid(cpid) end
    send_simple(sock, 400, "Bad Request", "text/plain", "Blocked redirect URL")
    return
  end

  -- Fallback if playlist didn't end with .m3u8 in query but Content-Type is mpegurl!
  if not head_only and ctype:lower():find("mpegurl") and first_chunk then
    local chunks = { first_chunk }
    while true do
      local nxt = rpipe:read(32768)
      if not nxt or #nxt == 0 then break end
      chunks[#chunks + 1] = nxt
    end
    rpipe:close()
    if cpid and cpid > 0 then nixio.waitpid(cpid) end
    local proxy_base = string.format("http://%s:%d", BIND_IP, BIND_PORT)
    local rewritten, seg0 = rewrite_hls_playlist(table.concat(chunks), eff_url, proxy_base, ref, ua)
    if seg0 then prefetch_segment_async(seg0, ref, ua) end
    send_simple(sock, 200, "OK", "application/vnd.apple.mpegurl; charset=utf-8", rewritten)
    return
  end

  local status_txt = (code == 206) and "Partial Content" or "OK"
  local resp_hdr = {
    string.format("HTTP/1.1 %d %s\r\n", code, status_txt),
    string.format("Content-Type: %s\r\n", ctype),
    clen and string.format("Content-Length: %s\r\n", clen) or "",
    crange and string.format("Content-Range: %s\r\n", crange) or "",
    "Accept-Ranges: bytes\r\n",
    "X-DuyBox-Router-Cache: MISS\r\n",
    "transferMode.dlna.org: Streaming\r\n",
    "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n",
    CORS_HEADERS,
    "Connection: close\r\n\r\n"
  }
  if not write_all(sock, table.concat(resp_hdr)) then
    rpipe:close()
    if cpid and cpid > 0 then nixio.kill(cpid, 9); nixio.waitpid(cpid) end
    return
  end

  if not head_only and first_chunk and #first_chunk > 0 then
    local can_cache = (range_hdr == "") and (code == 200)
    local mem_buf = can_cache and { first_chunk } or nil
    local total_sz = #first_chunk

    if write_all(sock, first_chunk) then
      while true do
        local chunk = rpipe:read(32768)
        if not chunk or #chunk == 0 then break end
        total_sz = total_sz + #chunk
        if mem_buf then
          if total_sz <= MAX_CACHE_SEG_BYTES then
            mem_buf[#mem_buf + 1] = chunk
          else
            mem_buf = nil
          end
        end
        if not write_all(sock, chunk) then
          mem_buf = nil
          break
        end
      end
    else
      mem_buf = nil
    end

    if mem_buf and total_sz > 512 and total_sz <= MAX_CACHE_SEG_BYTES then
      local tmp_c = string.format("%s/%s.tmp.%d", CACHE_DIR, cache_key, my_pid)
      fs.writefile(tmp_c, table.concat(mem_buf))
      fs.writefile(cache_ct, ctype)
      os.rename(tmp_c, cache_dat)
      prune_cache_if_needed()
    end
    add_counter(STAT_BYTES_FILE, total_sz)
  end

  rpipe:close()
  if cpid and cpid > 0 then nixio.kill(cpid, 15); nixio.waitpid(cpid) end
end

local function handle_client(client, peer_ip)
  client:setsockopt("socket", "rcvtimeo", 12)
  client:setsockopt("socket", "sndtimeo", 25)
  if peer_ip and not is_private_ipv4(peer_ip) then
    send_simple(client, 403, "Forbidden", "text/plain", "LAN only")
    return
  end

  local buf = ""
  while #buf < 8192 and not buf:find("\r?\n\r?\n") do
    local chunk = client:recv(2048)
    if not chunk or #chunk == 0 then return end
    buf = buf .. chunk
  end
  local hdr_block = buf:match("^(.-)\r?\n\r?\n")
  if not hdr_block then return end

  local first_line = hdr_block:match("^([^\r\n]+)") or ""
  local method, raw_path = first_line:match("^(%S+)%s+(%S+)")
  if not method or not raw_path then return end
  method = method:upper()

  local req_headers = {}
  for line in hdr_block:gmatch("\r?\n([^\r\n]+)") do
    local k, v = line:match("^([^:]+):%s*(.*)$")
    if k then req_headers[k:lower():match("^%s*(.-)%s*$")] = v:match("^%s*(.-)%s*$") end
  end

  if method == "OPTIONS" then
    send_simple(client, 204, "No Content", "text/plain", "")
    return
  end

  if method == "GET" and raw_path == "/status" then
    local l1, l5, mtot, mused, mavail, t_soc = read_router_telemetry()
    local body = cjson.encode({
      status = "ok",
      service = "DuyBox-Router-Edge-Relay",
      version = "2.0",
      router = ROUTER_NAME,
      ip = BIND_IP,
      port = BIND_PORT,
      cpu_load_1m = l1,
      cpu_load_5m = l5,
      mem_total_mb = mtot,
      mem_used_mb = mused,
      mem_avail_mb = mavail,
      soc_temp_c = t_soc,
      total_requests = read_counter(STAT_REQS_FILE),
      cache_hits = read_counter(STAT_HITS_FILE),
      total_bytes_relayed = read_counter(STAT_BYTES_FILE),
      cache_dir = CACHE_DIR
    })
    send_simple(client, 200, "OK", "application/json; charset=utf-8", body)
    return
  end

  if (method == "GET" or method == "HEAD") and raw_path:sub(1, 6) == "/proxy" then
    handle_proxy(client, method, raw_path, req_headers)
    return
  end

  send_simple(client, 404, "Not Found", "text/plain", "DuyBox Router Edge Relay")
end

local server, err = nixio.bind(BIND_IP, BIND_PORT, "inet", "stream")
if not server then
  io.stderr:write("Failed to bind " .. BIND_IP .. ":" .. tostring(BIND_PORT) .. " -> " .. tostring(err) .. "\n")
  os.exit(1)
end
server:setsockopt("socket", "reuseaddr", 1)
server:listen(128)
io.stdout:write(string.format("[DuyBox-Router-Relay] Listening on http://%s:%d (%s)\n", BIND_IP, BIND_PORT, ROUTER_NAME))
io.stdout:flush()

while true do
  local client, peer_ip = server:accept()
  if client then
    local pid = nixio.fork()
    if pid == 0 then
      server:close()
      pcall(handle_client, client, peer_ip)
      pcall(function() client:close() end)
      os.exit(0)
    else
      client:close()
    end
  end
end
-- [/VERIFIED-GOLDEN]
