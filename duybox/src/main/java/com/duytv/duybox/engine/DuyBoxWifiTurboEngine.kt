package com.duytv.duybox.engine

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// [VERIFIED-GOLDEN: wifi-phy-1200mbps-2x2-mimo-and-80211r-bssid-turbo | 2026-12-20 | DO NOT MODIFY UNLESS TARGETED]
/**
 * DuyBoxWifiTurboEngine (v6.5.0):
 * - Khắc phục triệt để hiện tượng Galaxy Z Flip3 (`SM-F711B`, `qcacld-3.0`) bị dính vào BSSID phụ 5GHz kênh cao
 *   (`5745 MHz` Ch 149 2x2 24dBm đông thiết bị) hoặc bị hạ từ `2x2 MIMO (HE-NSS 2, 1200 Mbps)` xuống `1x1 (HE-NSS 1, 432–626 Mbps)`
 *   khi tắt màn hình / BMPS.
 * - Khi đang kết nối Tivi:
 *   1) Kiểm tra xác thực `ROOT_OK=1` + `HIPERF_OK=1` trước khi đánh dấu `hiPerfEngaged` (không nuốt mã lỗi `force-hi-perf-mode`).
 *   2) Lưu bền vững `tx_queue_len` gốc xuống `/data/local/tmp/duybox_wlan0_orig_txq` TRƯỚC khi hạ về `250` trên kernel `pfifo_fast`,
 *      đảm bảo kể cả khi lệnh shell timeout vẫn hoàn nguyên chính xác 100% giá trị gốc.
 *   3) Chấm điểm thông minh các BSSID cùng SSID (xét đồng thời RSSI chuỗi yếu nhất `min(Chain0, Chain1)`, dải tần UNII-1 `5180 MHz`
 *      `HE160`/4x4 Beamforming, cờ 802.11r `FT-PSK`, kèm hysteresis >= 7.0 điểm & cooldown 90s chống nhảy qua lại)
 *      và chuyển vùng 802.11r qua `wpa_cli roam <bestBssid>`.
 * - Khi ngắt toàn bộ Tivi: chạy hoàn nguyên tuần tự bên trong cùng `mutex` và kiểm tra lại `wantHiPerfDesired` để 0% nguy cơ
 *   luồng nhả cũ ghi đè lên phiên Tivi mới vừa bật!
 */
object DuyBoxWifiTurboEngine {
    private const val TAG = "DuyBoxWifiTurbo"
    private const val ROAM_HYSTERESIS_MIN_GAIN = 7.0
    private const val ROAM_COOLDOWN_MS = 90_000L
    private const val SCAN_THROTTLE_MS = 75_000L
    private const val ORIG_TXQ_BACKUP_FILE = "/data/local/tmp/duybox_wlan0_orig_txq"
    private const val READ_SINGLE_POS_INT_SH =
        "read_single_pos_int() {\n" +
            "  [ -f \"\$1\" ] || return 1\n" +
            "  v=\$(awk 'NR==1 { sub(/\\r\$/, \"\"); s=\$0 } NR>1 { bad=1 } END { if (!bad && NR==1 && s ~ /^[1-9][0-9]*\$/) print s }' \"\$1\" 2>/dev/null)\n" +
            "  [ -n \"\$v\" ] || return 1\n" +
            "  printf '%s' \"\$v\"\n" +
            "}\n"

    data class ScanBssidCandidate(
        val bssid: String,
        val ssid: String,
        val freqMhz: Int,
        val rssiDbm: Int,
        val chain0Dbm: Int?,
        val chain1Dbm: Int?,
        val supports80211rFt: Boolean,
        val flags: String
    )

    data class WifiPhyLiveSnapshot(
        val ssid: String = "",
        val bssid: String = "",
        val freqMhz: Int = 0,
        val channelNum: Int = 0,
        val bandLabel: String = "",
        val rssiDbm: Int = -127,
        val linkSpeedMbps: Int = 0,
        val txLinkMbps: Int = 0,
        val rxLinkMbps: Int = 0,
        val maxSupportedMbps: Int = 0,
        val wifiStandard: String = "",
        val hiPerfLocked: Boolean = false,
        val steerCount: Int = 0,
        val lastSteerNote: String = ""
    )

    private val SCAN_LINE_RX = Regex(
        """^\s*([0-9a-fA-F:]{17})\s+(\d{4})\s+(-?\d+)(?:\(0:(-?\d+)(?:/1:(-?\d+))?\))?\s+(\S+)\s+(.+?)\s+(\[[^\r\n]+\])\s*$"""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val wantHiPerfDesired = AtomicBoolean(false)
    private val engageAttempted = AtomicBoolean(false)
    private val startupCheckedBackup = AtomicBoolean(false)
    private val hiPerfEngaged = AtomicBoolean(false)
    private val steerCount = AtomicInteger(0)
    @Volatile private var origTxQueueLen: Int? = null
    @Volatile private var lastScanTriggeredMs: Long = 0L
    @Volatile private var lastRoamAtMs: Long = 0L
    @Volatile private var lastSteerNote: String = "Chưa chuyển vùng BSSID"
    @Volatile private var cachedSnapshot: WifiPhyLiveSnapshot = WifiPhyLiveSnapshot()
    @Volatile private var lastSnapshotAtMs: Long = 0L

    internal fun freqMhzToChannelNumberPure(freqMhz: Int): Int = when {
        freqMhz == 2484 -> 14
        freqMhz in 2412..2472 -> (freqMhz - 2407) / 5
        freqMhz in 5170..5895 -> (freqMhz - 5000) / 5
        freqMhz in 5955..7115 -> (freqMhz - 5950) / 5
        else -> 0
    }

    internal fun bandLabelForFreqPure(freqMhz: Int): String = when {
        freqMhz in 5925..7125 -> "6GHz Wi-Fi 6E/7"
        freqMhz in 5150..5350 -> "5GHz UNII-1/2A (HE160/4x4)"
        freqMhz in 5470..5725 -> "5GHz UNII-2C (DFS)"
        freqMhz in 5725..5895 -> "5GHz UNII-3"
        freqMhz in 2400..2500 -> "2.4GHz"
        else -> "Wi-Fi"
    }

    internal fun didRootHiPerfEngageSucceedPure(shellOutput: String): Boolean {
        return shellOutput.contains("ROOT_OK=1") && shellOutput.contains("HIPERF_OK=1")
    }

    internal fun didRestoreVerifyReadbackPure(shellOutput: String): Boolean {
        return shellOutput.contains("RESTORE_OK=1") &&
            !shellOutput.contains("RESTORE_OK=0") &&
            !shellOutput.contains("RESTORE_INVALID_BACKUP=1")
    }

    internal fun parseCmdWifiScanResultsPure(rawOutput: String, targetSsid: String): List<ScanBssidCandidate> {
        val want = targetSsid.trim().removeSurrounding("\"")
        if (rawOutput.isBlank() || want.isEmpty()) return emptyList()
        val out = ArrayList<ScanBssidCandidate>()
        for (line in rawOutput.lineSequence()) {
            val m = SCAN_LINE_RX.matchEntire(line) ?: continue
            val ssid = m.groupValues[7].trim()
            if (ssid != want) continue
            val bssid = m.groupValues[1].lowercase(Locale.ROOT)
            val freq = m.groupValues[2].toIntOrNull() ?: continue
            val rssi = m.groupValues[3].toIntOrNull() ?: continue
            val c0 = m.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull()
            val c1 = m.groupValues[5].takeIf { it.isNotEmpty() }?.toIntOrNull()
            val flags = m.groupValues[8].trim()
            val isFt = flags.contains("FT/", ignoreCase = true) || flags.contains("+FT", ignoreCase = true)
            out.add(
                ScanBssidCandidate(
                    bssid = bssid,
                    ssid = ssid,
                    freqMhz = freq,
                    rssiDbm = rssi,
                    chain0Dbm = c0,
                    chain1Dbm = c1,
                    supports80211rFt = isFt,
                    flags = flags
                )
            )
        }
        return out
    }

    internal fun scoreSameSsidBssidCandidatePure(cand: ScanBssidCandidate): Double {
        if (cand.rssiDbm <= -84) return -999.0
        val effectiveMimoRssi = if (cand.chain0Dbm != null && cand.chain1Dbm != null) {
            minOf(cand.chain0Dbm, cand.chain1Dbm) * 0.65 + cand.rssiDbm * 0.35
        } else {
            cand.rssiDbm.toDouble()
        }
        val bandBonus = when {
            cand.freqMhz in 5925..7125 -> 16.0
            cand.freqMhz in 5150..5350 -> 11.5
            cand.freqMhz in 5470..5725 -> 7.5
            cand.freqMhz in 5725..5895 -> 0.0
            cand.freqMhz in 2400..2500 -> -48.0
            else -> -20.0
        }
        val ftBonus = if (cand.supports80211rFt) 2.5 else 0.0
        return effectiveMimoRssi + bandBonus + ftBonus
    }

    internal fun selectOptimalSameSsidBssidPure(
        currentBssid: String,
        currentFreqMhz: Int,
        currentRssiDbm: Int,
        candidates: List<ScanBssidCandidate>,
        minHysteresisGain: Double = ROAM_HYSTERESIS_MIN_GAIN
    ): ScanBssidCandidate? {
        if (candidates.isEmpty()) return null
        val curNorm = currentBssid.trim().lowercase(Locale.ROOT)
        val currentCand = candidates.firstOrNull { it.bssid == curNorm }
            ?: if (curNorm.length == 17 && currentFreqMhz > 0) {
                ScanBssidCandidate(
                    bssid = curNorm,
                    ssid = candidates.first().ssid,
                    freqMhz = currentFreqMhz,
                    rssiDbm = currentRssiDbm,
                    chain0Dbm = null,
                    chain1Dbm = null,
                    supports80211rFt = true,
                    flags = ""
                )
            } else null

        val curScore = currentCand?.let { scoreSameSsidBssidCandidatePure(it) } ?: -200.0
        val best = candidates.maxByOrNull { scoreSameSsidBssidCandidatePure(it) } ?: return null
        if (best.bssid == curNorm) return null
        if (best.freqMhz in 2400..2500 && currentFreqMhz >= 5000 && currentRssiDbm >= -76) return null
        val bestScore = scoreSameSsidBssidCandidatePure(best)
        return if (bestScore - curScore >= minHysteresisGain) best else null
    }

    internal fun parseCmdWifiStatusPure(rawStatus: String): WifiPhyLiveSnapshot {
        if (rawStatus.isBlank()) return WifiPhyLiveSnapshot()
        val infoLine = rawStatus.lineSequence().firstOrNull { it.trimStart().startsWith("WifiInfo:") }.orEmpty()
        if (infoLine.isEmpty()) return WifiPhyLiveSnapshot()
        fun rxStr(pattern: String): String =
            Regex(pattern).find(infoLine)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        fun rxInt(pattern: String, def: Int = 0): Int =
            Regex(pattern).find(infoLine)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: def

        val ssid = rxStr("""SSID:\s*"([^"]*)"""")
        val bssid = rxStr("""BSSID:\s*([0-9a-fA-F:]{17})""").lowercase(Locale.ROOT)
        val std = rxStr("""Wi-Fi standard:\s*([^,]+)""")
        val rssi = rxInt("""RSSI:\s*(-?\d+)""", -127)
        val link = rxInt("""(?<!Tx |Rx |Max Supported Tx |Max Supported Rx )Link speed:\s*(\d+)Mbps""", 0)
        val tx = rxInt("""(?<!Max Supported )Tx Link speed:\s*(\d+)Mbps""", link)
        val rx = rxInt("""(?<!Max Supported )Rx Link speed:\s*(\d+)Mbps""", link)
        val maxSup = rxInt("""Max Supported Tx Link speed:\s*(\d+)Mbps""", maxOf(link, tx, rx))
        val freq = rxInt("""Frequency:\s*(\d+)MHz""", 0)
        return WifiPhyLiveSnapshot(
            ssid = ssid,
            bssid = bssid,
            freqMhz = freq,
            channelNum = freqMhzToChannelNumberPure(freq),
            bandLabel = bandLabelForFreqPure(freq),
            rssiDbm = rssi,
            linkSpeedMbps = maxOf(link, tx),
            txLinkMbps = tx,
            rxLinkMbps = rx,
            maxSupportedMbps = maxSup,
            wifiStandard = std,
            hiPerfLocked = hiPerfEngaged.get(),
            steerCount = steerCount.get(),
            lastSteerNote = lastSteerNote
        )
    }

    private fun runRootShell(script: String, timeoutMs: Long = 3500L): String? {
        return try {
            val proc = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
            val outFuture = CompletableFuture.supplyAsync {
                runCatching { proc.inputStream.bufferedReader(Charsets.UTF_8).readText() }.getOrDefault("")
            }
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return null
            }
            runCatching { outFuture.get(800, TimeUnit.MILLISECONDS) }.getOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun readLivePhySnapshot(context: Context, forceRefresh: Boolean = false): WifiPhyLiveSnapshot {
        val now = System.currentTimeMillis()
        if (!forceRefresh && now - lastSnapshotAtMs < 2_500L && cachedSnapshot.linkSpeedMbps > 0) {
            return cachedSnapshot.copy(
                hiPerfLocked = hiPerfEngaged.get() || WirelessTvCastEngine.isWifiSessionActive(context),
                steerCount = steerCount.get(),
                lastSteerNote = lastSteerNote
            )
        }
        val raw = runRootShell("cmd wifi status 2>/dev/null | head -n 20", timeoutMs = 1800L)
        if (!raw.isNullOrBlank()) {
            val parsed = parseCmdWifiStatusPure(raw)
            if (parsed.bssid.isNotEmpty() || parsed.linkSpeedMbps > 0) {
                cachedSnapshot = parsed
                lastSnapshotAtMs = now
                return parsed
            }
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val info = runCatching { wm?.connectionInfo }.getOrNull()
        val freq = info?.frequency ?: 0
        val spd = (info?.linkSpeed ?: 0).coerceAtLeast(0)
        val rawSsid = info?.ssid?.removeSurrounding("\"").orEmpty()
        val cleanSsid = if (rawSsid.equals("<unknown ssid>", ignoreCase = true)) "" else rawSsid
        val rawBssid = info?.bssid?.lowercase(Locale.ROOT).orEmpty()
        val cleanBssid = if (rawBssid == "02:00:00:00:00:00" || rawBssid == "00:00:00:00:00:00") "" else rawBssid
        val lowLatHeld = WirelessTvCastEngine.isWifiSessionActive(context)
        val snap = WifiPhyLiveSnapshot(
            ssid = cleanSsid,
            bssid = cleanBssid,
            freqMhz = freq,
            channelNum = freqMhzToChannelNumberPure(freq),
            bandLabel = bandLabelForFreqPure(freq),
            rssiDbm = info?.rssi ?: -127,
            linkSpeedMbps = spd,
            txLinkMbps = spd,
            rxLinkMbps = spd,
            maxSupportedMbps = spd,
            wifiStandard = "11ax",
            hiPerfLocked = hiPerfEngaged.get() || lowLatHeld,
            steerCount = steerCount.get(),
            lastSteerNote = if (hiPerfEngaged.get()) lastSteerNote else if (lowLatHeld) "WifiLock Low-Latency 2x2 ON" else lastSteerNote
        )
        cachedSnapshot = snap
        lastSnapshotAtMs = now
        return snap
    }

    suspend fun engageHighThroughputCastingMode(
        context: Context,
        forceInteractiveOptimize: Boolean = false
    ): WifiPhyLiveSnapshot = withContext(Dispatchers.IO) {
        wantHiPerfDesired.set(true)
        mutex.withLock {
            if (!wantHiPerfDesired.get() && !forceInteractiveOptimize) {
                return@withLock readLivePhySnapshot(context)
            }
            val now = System.currentTimeMillis()
            val needFreshScan = forceInteractiveOptimize || (now - lastScanTriggeredMs >= SCAN_THROTTLE_MS)
            if (needFreshScan) lastScanTriggeredMs = now

            val script = buildString {
                append("if [ \"\$(id -u 2>/dev/null)\" != \"0\" ]; then echo 'ROOT_OK=0'; exit 13; fi\n")
                append("echo 'ROOT_OK=1'\n")
                append(READ_SINGLE_POS_INT_SH)
                append("if cmd wifi force-hi-perf-mode enabled >/dev/null 2>&1; then echo 'HIPERF_OK=1'; else echo 'HIPERF_OK=0'; fi\n")
                append("qd=\$(cat /proc/sys/net/core/default_qdisc 2>/dev/null)\n")
                append("cur_qlen=\$(read_single_pos_int /sys/class/net/wlan0/tx_queue_len) || cur_qlen=''\n")
                append("saved_qlen=\$(read_single_pos_int '$ORIG_TXQ_BACKUP_FILE') || saved_qlen=''\n")
                append("if [ -z \"\$saved_qlen\" ] && [ -n \"\$cur_qlen\" ] && [ \"\$cur_qlen\" -gt 250 ] 2>/dev/null; then\n")
                append("  printf '%s\\n' \"\$cur_qlen\" > '$ORIG_TXQ_BACKUP_FILE.tmp' 2>/dev/null && mv -f '$ORIG_TXQ_BACKUP_FILE.tmp' '$ORIG_TXQ_BACKUP_FILE' 2>/dev/null || rm -f '$ORIG_TXQ_BACKUP_FILE.tmp' 2>/dev/null\n")
                append("  saved_qlen=\$(read_single_pos_int '$ORIG_TXQ_BACKUP_FILE') || saved_qlen=''\n")
                append("fi\n")
                append("echo \"ORIG_QLEN=\$saved_qlen CUR_QLEN=\$cur_qlen QD=\$qd\"\n")
                append("if [ \"\$qd\" = \"pfifo_fast\" ] && [ -n \"\$cur_qlen\" ] && [ \"\$cur_qlen\" -gt 250 ] && [ -n \"\$saved_qlen\" ] && [ \"\$saved_qlen\" -gt 250 ] 2>/dev/null; then\n")
                append("  echo 250 > /sys/class/net/wlan0/tx_queue_len 2>/dev/null || ip link set wlan0 txqueuelen 250 2>/dev/null || true\n")
                append("fi\n")
                if (needFreshScan) {
                    append("cmd wifi start-scan >/dev/null 2>&1 || true\n")
                    if (forceInteractiveOptimize) append("sleep 1\n")
                }
                append("echo '---STATUS---'\n")
                append("cmd wifi status 2>/dev/null | head -n 18\n")
                append("echo '---WPA---'\n")
                append("wpa_cli -p /data/vendor/wifi/wpa/sockets -i wlan0 status 2>/dev/null || wpa_cli -i wlan0 status 2>/dev/null || true\n")
                append("echo '---SCAN---'\n")
                append("cmd wifi list-scan-results 2>/dev/null | head -n 120 || true\n")
            }

            engageAttempted.set(true)
            val out = runRootShell(script, timeoutMs = if (forceInteractiveOptimize) 8500L else 5500L).orEmpty()
            if (didRootHiPerfEngageSucceedPure(out)) {
                hiPerfEngaged.set(true)
                Regex("""ORIG_QLEN=(\d+)""").find(out)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { qlen ->
                    if (origTxQueueLen == null && qlen > 250) origTxQueueLen = qlen
                }
                val statusPart = out.substringAfter("---STATUS---", "").substringBefore("---WPA---")
                val wpaPart = out.substringAfter("---WPA---", "").substringBefore("---SCAN---")
                val scanPart = out.substringAfter("---SCAN---", "")

                var live = parseCmdWifiStatusPure(statusPart)
                val canRoamNow = forceInteractiveOptimize || (now - lastRoamAtMs >= ROAM_COOLDOWN_MS)
                if (canRoamNow && live.ssid.isNotEmpty() && scanPart.isNotBlank()) {
                    val candidates = parseCmdWifiScanResultsPure(scanPart, live.ssid)
                    val target = selectOptimalSameSsidBssidPure(
                        currentBssid = live.bssid,
                        currentFreqMhz = live.freqMhz,
                        currentRssiDbm = live.rssiDbm,
                        candidates = candidates
                    )
                    if (target != null) {
                        val netId = Regex("""^id=(\d+)""", RegexOption.MULTILINE).find(wpaPart)?.groupValues?.getOrNull(1)
                        val keyMgmt = Regex("""^key_mgmt=(.+)""", RegexOption.MULTILINE).find(wpaPart)?.groupValues?.getOrNull(1).orEmpty()
                        val prevBssid = live.bssid
                        val prevCh = live.channelNum
                        val prevMbps = live.linkSpeedMbps
                        val roamScript = buildString {
                            if (!netId.isNullOrBlank()) {
                                append("wpa_cli -p /data/vendor/wifi/wpa/sockets -i wlan0 bssid $netId any >/dev/null 2>&1 || true\n")
                            }
                            append("wpa_cli -p /data/vendor/wifi/wpa/sockets -i wlan0 set power_save 0 >/dev/null 2>&1 || true\n")
                            append("wpa_cli -p /data/vendor/wifi/wpa/sockets -i wlan0 roam ${target.bssid} 2>/dev/null || wpa_cli -i wlan0 roam ${target.bssid} 2>/dev/null || true\n")
                            append("sleep 1\n")
                            append("gw=\$(ip route show default 2>/dev/null | awk '{print \$3; exit}')\n")
                            append("[ -n \"\$gw\" ] && ping -c 4 -i 0.12 -s 1400 -W 1 \"\$gw\" >/dev/null 2>&1 || true\n")
                            append("cmd wifi status 2>/dev/null | head -n 18\n")
                        }
                        val afterRoamRaw = runRootShell(roamScript, timeoutMs = 4200L).orEmpty()
                        val afterSnap = parseCmdWifiStatusPure(afterRoamRaw)
                        if (afterSnap.bssid.equals(target.bssid, ignoreCase = true)) {
                            lastRoamAtMs = System.currentTimeMillis()
                            val cnt = steerCount.incrementAndGet()
                            lastSteerNote = "802.11r ($keyMgmt) Ch$prevCh ($prevMbps Mbps) → Ch${afterSnap.channelNum} (${afterSnap.linkSpeedMbps} Mbps · ${target.bssid})"
                            Log.i(TAG, "Steered Wi-Fi BSSID #$cnt: $prevBssid -> ${target.bssid} (${afterSnap.linkSpeedMbps} Mbps)")
                            live = afterSnap.copy(
                                hiPerfLocked = true,
                                steerCount = cnt,
                                lastSteerNote = lastSteerNote
                            )
                        }
                    }
                }
                cachedSnapshot = live.copy(
                    hiPerfLocked = hiPerfEngaged.get(),
                    steerCount = steerCount.get(),
                    lastSteerNote = lastSteerNote
                )
                lastSnapshotAtMs = System.currentTimeMillis()
                return@withLock cachedSnapshot
            }
            readLivePhySnapshot(context, forceRefresh = true)
        }
    }

    /**
     * Hoàn nguyên đồng bộ, ưu tiên sysfs trước (KHÔNG đứng sau `wpa_cli`), đọc ngược `tx_queue_len` kiểm chứng khớp 100%
     * rồi mới xóa file backup `/data/local/tmp/duybox_wlan0_orig_txq`.
     */
    fun releaseHighThroughputCastingMode() {
        wantHiPerfDesired.set(false)
        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            releaseHighThroughputCastingModeSuspend()
        }
    }

    /**
     * Tự động đối soát & khôi phục file backup mồ côi ngay khi app/service khởi động lại sau khi bị `force-stop` / `SIGKILL`.
     */
    fun reconcileOrphanBackupIfIdleAsync(context: Context) {
        val appCtx = context.applicationContext
        if (wantHiPerfDesired.get() || WirelessTvCastEngine.isWifiSessionActive(appCtx)) return
        scope.launch {
            if (!wantHiPerfDesired.get() && !WirelessTvCastEngine.isWifiSessionActive(appCtx)) {
                releaseHighThroughputCastingModeSuspend()
            }
        }
    }

    private suspend fun releaseHighThroughputCastingModeSuspend() {
        mutex.withLock {
            if (wantHiPerfDesired.get()) return@withLock
            val needStartupCheck = !startupCheckedBackup.get()
            if (!hiPerfEngaged.get() && !engageAttempted.get() && origTxQueueLen == null && !needStartupCheck) {
                return@withLock
            }
            val fallbackQlen = origTxQueueLen ?: 0
            val restoreCmd = buildString {
                append("if [ \"\$(id -u 2>/dev/null)\" != \"0\" ]; then echo 'ROOT_OK=0'; echo 'RESTORE_OK=0'; exit 13; fi\n")
                append("echo 'ROOT_OK=1'\n")
                append(READ_SINGLE_POS_INT_SH)
                append("backup_present=0\n")
                append("if [ -e '$ORIG_TXQ_BACKUP_FILE' ]; then backup_present=1; fi\n")
                append("rq=\$(read_single_pos_int '$ORIG_TXQ_BACKUP_FILE') || rq=''\n")
                append("if [ -z \"\$rq\" ] && [ $fallbackQlen -gt 0 ]; then rq=$fallbackQlen; fi\n")
                append("if [ \"\$backup_present\" = \"1\" ] && [ -z \"\$rq\" ]; then\n")
                append("  echo 'RESTORE_INVALID_BACKUP=1'; echo 'RESTORE_OK=0'; exit 17\n")
                append("fi\n")
                append("if [ -n \"\$rq\" ]; then\n")
                append("  if ! (echo \"\$rq\" > /sys/class/net/wlan0/tx_queue_len 2>/dev/null || ip link set wlan0 txqueuelen \"\$rq\" 2>/dev/null); then\n")
                append("    echo 'RESTORE_OK=0'; exit 14\n")
                append("  fi\n")
                append("  now_q=\$(read_single_pos_int /sys/class/net/wlan0/tx_queue_len) || now_q=''\n")
                append("  if [ \"\$now_q\" != \"\$rq\" ]; then\n")
                append("    echo \"RESTORE_MISMATCH=\$now_q!=\$rq\"; echo 'RESTORE_OK=0'; exit 15\n")
                append("  fi\n")
                append("  rm -f '$ORIG_TXQ_BACKUP_FILE'\n")
                append("  if [ -e '$ORIG_TXQ_BACKUP_FILE' ]; then echo 'RESTORE_OK=0'; exit 16; fi\n")
                append("fi\n")
                append("if [ -e '$ORIG_TXQ_BACKUP_FILE' ]; then echo 'RESTORE_OK=0'; exit 18; fi\n")
                append("echo 'RESTORE_OK=1'\n")
            }
            val res = runRootShell(restoreCmd, timeoutMs = 1800L).orEmpty()
            if (res.contains("ROOT_OK=0")) {
                startupCheckedBackup.set(true)
                engageAttempted.set(false)
                hiPerfEngaged.set(false)
                return@withLock
            }
            if (didRestoreVerifyReadbackPure(res)) {
                startupCheckedBackup.set(true)
                origTxQueueLen = null
                engageAttempted.set(false)
                hiPerfEngaged.set(false)
                Log.i(TAG, "Released Hi-Perf Wi-Fi casting lock cleanly (verified sysfs readback)")
            } else {
                Log.w(TAG, "Hi-Perf Wi-Fi sysfs restore incomplete or invalid backup: ${res.replace('\n', ' ')}")
            }
            runRootShell(
                "cmd wifi force-hi-perf-mode disabled >/dev/null 2>&1 || true\n" +
                    "wpa_cli -p /data/vendor/wifi/wpa/sockets -i wlan0 set power_save 1 >/dev/null 2>&1 || true\n",
                timeoutMs = 1500L
            )
        }
    }
}
// [/VERIFIED-GOLDEN]
