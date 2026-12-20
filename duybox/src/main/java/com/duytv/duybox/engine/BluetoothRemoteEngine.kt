package com.duytv.duybox.engine

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Động Cơ Điều Khiển Trực Tiếp Bằng Remote Bluetooth / 2.4GHz USB-HID (Chuẩn NVIDIA SHIELD & Tivi SHARP):
 * - Tự động nhận diện mọi Remote Bluetooth, Chuột bay 2.4GHz, Bàn phím rời, Tay cầm D-Pad qua InputManager.
 * - Quản lý con trỏ Focus TV 10-Foot duy nhất (0 xung đột với FocusManager mặc định của Compose):
 *   di chuyển mượt qua 5 Tab, Kênh Truyền Hình, Kho Phim (Danh mục + Poster + Chọn tập), Ứng dụng, Hẹn giờ.
 * - Hỗ trợ đầy đủ phím D-Pad 4 hướng, OK/Enter (nhấn ngắn = Chọn / Chốt số kênh ngay; nhấn giữ >=520ms = Gọi "Lâm ơi"),
 *   Back, Menu/TV (Chiếu giao diện TV Box lên Tivi), CH+/CH-, Vol+/Vol-/Mute, Play/Pause, Phím số 0-9, 4 Phím màu Đỏ/Xanh/Vàng/Lam.
 */
// [VERIFIED-GOLDEN: bluetooth-remote-direct-control-engine | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
object BluetoothRemoteEngine {

    enum class DpadDir { UP, DOWN, LEFT, RIGHT }

    sealed class RemoteKeyIntent {
        data class Navigate(val dir: DpadDir) : RemoteKeyIntent()
        data object ConfirmShort : RemoteKeyIntent()
        data object VoiceTrigger : RemoteKeyIntent()
        data object Back : RemoteKeyIntent()
        data object ToggleTvProjectionMenu : RemoteKeyIntent()
        data class ChannelDigit(val digit: Int) : RemoteKeyIntent()
        data class MediaCommand(val command: String) : RemoteKeyIntent()
        data object ToggleMute : RemoteKeyIntent()
        data class QuickJumpTab(val tabIndex: Int) : RemoteKeyIntent()
        data object OpenTimers : RemoteKeyIntent()
        data object OpenDefaultYouTube : RemoteKeyIntent()
        data class TvPowerAction(val forceTurnOn: Boolean? = null) : RemoteKeyIntent()
    }

    data class TvCursorState(
        val zone: Int = ZONE_CONTENT, // 0 = Thanh Tab đỉnh, 1 = Hàng lọc/nhóm phụ, 2 = Lưới nội dung chính
        val topNavIndex: Int = 0,
        val filterIndex: Int = 0,
        val contentIndex: Int = 0,
        val cursorVisible: Boolean = false
    )

    const val ZONE_TOP_NAV = 0
    const val ZONE_FILTER_ROW = 1
    const val ZONE_CONTENT = 2
    // [VERIFIED-GOLDEN: adaptive-16tv-governor-empirical-calibration | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
    const val MAX_LOCKED_TV_ROOMS = 16

    data class MultiTvCapacityProfile(
        val tierLabel: String,
        val recommendedProxy4kTvs: Int,
        val recommendedProxyFhdTvs: Int,
        val recommendedDirectCastTvs: Int,
        val recommendedSemaphorePermits: Int,
        val thermalThrottleActive: Boolean,
        val recommendedProxy2kTvs: Int = (recommendedProxy4kTvs * 3) / 2,
        val recommendedProxy8kTvs: Int = (recommendedProxy4kTvs / 3).coerceAtLeast(1)
    )

    /**
     * Bộ điều tiết Đa Tivi Thích Ứng (Adaptive Multi-TV Governor) đã hiệu chuẩn theo số liệu đo tải nặng thực tế 60 phút
     * trên Z Flip5 (SD 8 Gen 2, Wi-Fi 6E 2401 Mbps: 216.5 Mbps payload / 421.25 Mbps airtime) & Z Flip3 (SD 888, Wi-Fi 6 1200 Mbps:
     * 116.2-186.3 Mbps payload) điều khiển đồng thời 3 Tivi vật lý (SHIELD TV + Tivi SHARP 4K + Xiaomi Mi Box) + 13 Node TV:
     * - Hạ trần Proxy an toàn khi nhiệt độ >= 42.0°C, trong khi chế độ Direct Cloud Offload (YouTube 4K/8K) tốn <0.25 Mbps gánh trọn 16 Tivi!
     */
    fun evaluateAdaptiveMultiTvProfile(
        totalRamMb: Int,
        cpuCores: Int,
        wifiLinkMbps: Int,
        batteryTempC: Float
    ): MultiTvCapacityProfile {
        val thermalThrottle = batteryTempC >= 42.0f
        val isFlagshipGen2OrHigher = totalRamMb >= 7000 && cpuCores >= 8 && wifiLinkMbps >= 1600
        val isHighTier = totalRamMb >= 5500 && cpuCores >= 8 && wifiLinkMbps >= 700
        return when {
            isFlagshipGen2OrHigher -> MultiTvCapacityProfile(
                tierLabel = "Flagship Ultra (Wi-Fi 6E / SD 8 Gen 2+)",
                recommendedProxy4kTvs = if (thermalThrottle) 5 else 8,
                recommendedProxyFhdTvs = if (thermalThrottle) 10 else 16,
                recommendedDirectCastTvs = 16,
                recommendedSemaphorePermits = if (thermalThrottle) 40 else 48,
                thermalThrottleActive = thermalThrottle,
                recommendedProxy2kTvs = if (thermalThrottle) 7 else 12,
                recommendedProxy8kTvs = if (thermalThrottle) 2 else 3
            )
            isHighTier -> MultiTvCapacityProfile(
                tierLabel = "High-Performance (Wi-Fi 6 / SD 888+)",
                recommendedProxy4kTvs = if (thermalThrottle) 3 else 5,
                recommendedProxyFhdTvs = if (thermalThrottle) 8 else 12,
                recommendedDirectCastTvs = 16,
                recommendedSemaphorePermits = if (thermalThrottle) 28 else 48,
                thermalThrottleActive = thermalThrottle,
                recommendedProxy2kTvs = if (thermalThrottle) 4 else 7,
                recommendedProxy8kTvs = if (thermalThrottle) 1 else 2
            )
            else -> MultiTvCapacityProfile(
                tierLabel = "Standard Android Box",
                recommendedProxy4kTvs = 2,
                recommendedProxyFhdTvs = 6,
                recommendedDirectCastTvs = 10,
                recommendedSemaphorePermits = 24,
                thermalThrottleActive = thermalThrottle,
                recommendedProxy2kTvs = 3,
                recommendedProxy8kTvs = 1
            )
        }
    }
    // [/VERIFIED-GOLDEN]

    private const val PREFS_MATRIX = "duybox_bt_remote_matrix_prefs"
    private const val KEY_LOCKED_ROOMS_JSON = "locked_tv_rooms_json"
    private const val KEY_REMOTE_BINDINGS_JSON = "remote_bindings_json"
    private const val KEY_CUSTOM_TV_ALIASES_JSON = "custom_tv_aliases_json"

    private val customAliasesByIp = ConcurrentHashMap<String, String>()
    private val lastConfirmedAwakeMsByIp = ConcurrentHashMap<String, Long>()

    /**
     * Phiên Tivi Độc Lập Trong Ma Trận Đa Phòng (1 Điện Thoại TV Box -> 2, 3, 4 Tivi Chạy Song Song Độc Lập!):
     * Mỗi Tivi có trạng thái khóa phiên riêng, Remote Bluetooth khóa riêng và Con trỏ / Bộ bấm số kênh 0-9 riêng.
     */
    data class LockedTvRoom(
        val tvIp: String,
        val tvName: String,
        val lockedRemoteName: String = "",
        val lockedRemoteDescriptors: Set<String> = emptySet(),
        val vendorProductSiblingKey: String = ""
    )

    data class PendingRemoteLearnTarget(
        val tvIp: String,
        val tvName: String,
        val expiresAtMs: Long
    )

    private val _lockedRoomsFlow = MutableStateFlow<List<LockedTvRoom>>(emptyList())
    val lockedRoomsFlow: StateFlow<List<LockedTvRoom>> = _lockedRoomsFlow.asStateFlow()

    private val _pendingLearnFlow = MutableStateFlow<PendingRemoteLearnTarget?>(null)
    val pendingLearnFlow: StateFlow<PendingRemoteLearnTarget?> = _pendingLearnFlow.asStateFlow()

    private val perTvCursorMap = ConcurrentHashMap<String, TvCursorState>()
    private val perTvDigitBufferMap = ConcurrentHashMap<String, String>()
    @Volatile private var matrixInitialized = false

    fun ensureMatrixLoaded(context: Context) {
        if (matrixInitialized) return
        matrixInitialized = true
        loadMatrixFromPrefs(context.applicationContext)
    }

    private fun loadMatrixFromPrefs(appCtx: Context) {
        try {
            val prefs = appCtx.getSharedPreferences(PREFS_MATRIX, Context.MODE_PRIVATE)
            val aliasJson = JSONObject(prefs.getString(KEY_CUSTOM_TV_ALIASES_JSON, "{}").orEmpty())
            val aliasKeys = aliasJson.keys()
            while (aliasKeys.hasNext()) {
                val k = aliasKeys.next().trim()
                val v = aliasJson.optString(k, "").trim()
                if (k.isNotEmpty() && v.isNotEmpty()) customAliasesByIp[k] = v
            }
            val arr = JSONArray(prefs.getString(KEY_LOCKED_ROOMS_JSON, "[]").orEmpty())
            val rooms = mutableListOf<LockedTvRoom>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ip = o.optString("ip").trim()
                if (ip.isEmpty() || ip == WirelessTvCastEngine.LOCAL_HOST_IP || !WirelessTvCastEngine.isValidIpv4OrLocal(ip)) continue
                val descs = mutableSetOf<String>()
                val dArr = o.optJSONArray("descriptors")
                if (dArr != null) {
                    for (j in 0 until dArr.length()) {
                        dArr.optString(j)?.trim()?.takeIf { it.isNotEmpty() }?.let { descs.add(it) }
                    }
                }
                rooms.add(
                    LockedTvRoom(
                        tvIp = ip,
                        tvName = WirelessTvCastEngine.friendlyTvName(ip, o.optString("name", ip)),
                        lockedRemoteName = o.optString("remoteName", ""),
                        lockedRemoteDescriptors = descs,
                        vendorProductSiblingKey = o.optString("vpKey", "")
                    )
                )
            }
            _lockedRoomsFlow.value = rooms
        } catch (_: Exception) {}
    }

    private fun saveMatrixToPrefs(appCtx: Context) {
        try {
            val arr = JSONArray()
            for (r in _lockedRoomsFlow.value) {
                arr.put(
                    JSONObject()
                        .put("ip", r.tvIp)
                        .put("name", r.tvName)
                        .put("remoteName", r.lockedRemoteName)
                        .put("vpKey", r.vendorProductSiblingKey)
                        .put("descriptors", JSONArray(r.lockedRemoteDescriptors.toList()))
                )
            }
            val aliasObj = JSONObject()
            for ((k, v) in customAliasesByIp) {
                if (k.isNotBlank() && v.isNotBlank()) aliasObj.put(k, v)
            }
            appCtx.getSharedPreferences(PREFS_MATRIX, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LOCKED_ROOMS_JSON, arr.toString())
                .putString(KEY_CUSTOM_TV_ALIASES_JSON, aliasObj.toString())
                .apply()
        } catch (_: Exception) {}
    }

    fun getCustomTvAlias(tvIp: String): String =
        customAliasesByIp[tvIp.trim()].orEmpty()

    fun setCustomTvAlias(context: Context, tvIp: String, aliasRaw: String): String {
        val cleanIp = tvIp.trim()
        val cleanAlias = aliasRaw.trim().replace(Regex("""\s+"""), " ")
        if (cleanIp.isEmpty() || cleanIp == WirelessTvCastEngine.LOCAL_HOST_IP) return ""
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        if (cleanAlias.isEmpty()) {
            customAliasesByIp.remove(cleanIp)
        } else {
            customAliasesByIp[cleanIp] = cleanAlias
        }
        val cur = _lockedRoomsFlow.value.toMutableList()
        val idx = cur.indexOfFirst { it.tvIp == cleanIp }
        val resolvedName = cleanAlias.ifBlank { WirelessTvCastEngine.friendlyTvName(cleanIp, cleanIp) }
        if (idx >= 0) {
            cur[idx] = cur[idx].copy(tvName = resolvedName)
        } else if (cur.size < MAX_LOCKED_TV_ROOMS && WirelessTvCastEngine.isValidIpv4OrLocal(cleanIp)) {
            cur.add(LockedTvRoom(tvIp = cleanIp, tvName = resolvedName))
        }
        _lockedRoomsFlow.value = cur
        saveMatrixToPrefs(appCtx)
        return resolvedName
    }

    fun bindRemoteDescriptorDirect(
        context: Context,
        targetTvIp: String,
        targetTvName: String,
        remoteName: String,
        descriptor: String,
        vpKey: String = ""
    ): String {
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        val cleanIp = targetTvIp.trim()
        val effectiveName = getCustomTvAlias(cleanIp).ifBlank { targetTvName.ifBlank { WirelessTvCastEngine.friendlyTvName(cleanIp, cleanIp) } }
        val allDescs = mutableSetOf(descriptor.trim())
        var resolvedVp = vpKey.ifBlank { buildVendorProductKey(0, 0, remoteName) }
        val normTargetName = remoteName.trim().lowercase(Locale.ROOT)
        if (normTargetName.length >= 3) {
            runCatching {
                for (id in InputDevice.getDeviceIds()) {
                    val dev = InputDevice.getDevice(id) ?: continue
                    val dn = dev.name?.trim().orEmpty()
                    if (isExternalRemoteOrController(dev) && dn.lowercase(Locale.ROOT).startsWith(normTargetName)) {
                        dev.descriptor?.trim()?.takeIf { it.isNotEmpty() }?.let { allDescs.add(it) }
                        resolvedVp = buildVendorProductKey(dev.vendorId, dev.productId, dn)
                    }
                }
            }
        }
        _lockedRoomsFlow.value = bindDescriptorSetToTvPure(
            existingRooms = _lockedRoomsFlow.value,
            targetTvIp = cleanIp,
            targetTvName = effectiveName,
            remoteName = remoteName.trim().ifBlank { "Remote BT" },
            descriptorsToBind = allDescs,
            vpKey = resolvedVp
        )
        perTvCursorMap.putIfAbsent(cleanIp, TvCursorState(cursorVisible = true))
        saveMatrixToPrefs(appCtx)
        return "🔒 Đã khóa \"${remoteName.trim()}\" ➔ $effectiveName ($cleanIp)"
    }

    fun findTvRoomBySpokenName(context: Context, rawToken: String): LockedTvRoom? {
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        val rooms = _lockedRoomsFlow.value
        Regex("""(\d{1,3}(?:\.\d{1,3}){3})""").find(rawToken)?.groupValues?.getOrNull(1)?.let { rawIp ->
            return rooms.firstOrNull { it.tvIp == rawIp }
                ?: LockedTvRoom(rawIp, getCustomTvAlias(rawIp).ifBlank { "Tivi ($rawIp)" })
        }
        val folded = DuyAiBrainEngine.foldVietnamese(rawToken.trim())
            .replace(Regex("""^(?:tivi|tv|may|man\s+hinh|box)\s+"""), "")
            .trim()
        if (folded.isEmpty()) return null

        // 1. Ưu tiên khớp chính xác hoặc chứa tên Tivi người dùng đã đặt (Phòng Khách, Phòng Ngủ, Phòng Ăn, Phòng Làm Việc...)
        for ((ip, alias) in customAliasesByIp) {
            val fa = DuyAiBrainEngine.foldVietnamese(alias)
                .replace(Regex("""^(?:tivi|tv)\s+"""), "")
                .trim()
            val faWords = fa.split(" ").filter { it.isNotEmpty() }
            if (fa.isNotEmpty() && (folded == fa || folded.contains(fa) || (folded.length >= 3 && folded != "phong" && folded in faWords))) {
                return rooms.firstOrNull { it.tvIp == ip } ?: LockedTvRoom(ip, alias)
            }
        }
        for (r in rooms) {
            val fn = DuyAiBrainEngine.foldVietnamese(r.tvName)
                .replace(Regex("""^(?:tivi|tv)\s+"""), "")
                .trim()
            if (fn.isNotEmpty() && (folded == fn || folded.contains(fn))) return r
        }

        // 2. Khớp tên phần cứng & số thứ tự Tivi 1..6
        return when {
            folded.contains("sharp") || folded.contains("aquos") ->
                rooms.firstOrNull { it.tvIp == "192.168.1.169" }
                    ?: LockedTvRoom("192.168.1.169", getCustomTvAlias("192.168.1.169").ifBlank { "Tivi SHARP" })
            folded.contains("shield") ->
                rooms.firstOrNull { it.tvIp == "192.168.1.218" }
                    ?: LockedTvRoom("192.168.1.218", getCustomTvAlias("192.168.1.218").ifBlank { "SHIELD TV" })
            Regex("""^(?:so\s*)?(1[0-6]|[1-9])$""").find(folded) != null -> {
                val n = Regex("""(1[0-6]|[1-9])""").find(folded)!!.groupValues[1].toInt()
                rooms.getOrNull(n - 1)
            }
            Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""").matches(folded) ->
                rooms.firstOrNull { it.tvIp == folded }
                    ?: LockedTvRoom(folded, getCustomTvAlias(folded).ifBlank { "Tivi ($folded)" })
            else -> null
        }
    }

    fun noteTvConfirmedAwake(tvIp: String) {
        if (tvIp.isNotBlank()) lastConfirmedAwakeMsByIp[tvIp.trim()] = System.currentTimeMillis()
    }

    suspend fun ensureTargetTvAwakeOnRemotePress(
        context: Context,
        targetTvIp: String,
        targetTvName: String,
        isExplicitWakeKey: Boolean = false
    ): Boolean {
        val cleanIp = targetTvIp.trim()
        if (cleanIp.isEmpty() || cleanIp == WirelessTvCastEngine.LOCAL_HOST_IP) return false
        val now = System.currentTimeMillis()
        val lastAwake = lastConfirmedAwakeMsByIp[cleanIp] ?: 0L
        if (!isExplicitWakeKey && now - lastAwake < 45_000L) return false

        val status = kotlinx.coroutines.withTimeoutOrNull(1400L) {
            GoogleCastV2Client.queryLiveStatusViaCastV2(cleanIp)
        }
        lastConfirmedAwakeMsByIp[cleanIp] = now
        val needsWake = isExplicitWakeKey || (status != null && status.isStandBy)
        if (needsWake) {
            CecAndTvControlBridge.powerTv(
                context = context.applicationContext,
                turnOn = true,
                explicitTargetIp = cleanIp,
                explicitTargetName = targetTvName
            )
            return true
        }
        return false
    }

    private val hidWatcherScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var rootedHidWatcherJob: Job? = null
    @Volatile private var rootedHidProcess: Process? = null

    internal data class ExternalHidNode(
        val eventPath: String,
        val name: String,
        val vendorId: Int,
        val productId: Int,
        val uniq: String
    )

    private val INTERNAL_BOARD_INPUT_NOISE = listOf(
        "gpio-keys", "gpio_keys", "qpnp_pon", "pmic", "headset", "jack", "sec_touch",
        "fts_ts", "synaptics", "goodix", "nvtc", "hall", "grip", "fingerprint",
        "uinput-fpc", "s2mpb", "max77", "spmi", "vibrator", "haptics"
    )

    private val EXTERNAL_REMOTE_KEYWORDS = listOf(
        "remote", "ble", "bluetooth", "shield", "aquos", "sharp", "tv",
        "air mouse", "g10", "g20", "hid", "gamepad", "controller", "duybox",
        "mouse", "btmouse", "f20"
    )

    internal fun parseProcBusInputExternalRemotes(procDevicesText: String): Map<String, ExternalHidNode> {
        if (procDevicesText.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, ExternalHidNode>()
        val blocks = procDevicesText.split(Regex("""\r?\n\r?\n+"""))
        for (block in blocks) {
            if (block.isBlank()) continue
            var busHex = ""
            var vendor = 0
            var product = 0
            var name = ""
            var uniq = ""
            val eventNodes = mutableListOf<String>()
            for (rawLine in block.lineSequence()) {
                val line = rawLine.trim()
                when {
                    line.startsWith("I:") -> {
                        Regex("""Bus=([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)?.let { busHex = it.lowercase(Locale.ROOT) }
                        Regex("""Vendor=([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull(16)?.let { vendor = it }
                        Regex("""Product=([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull(16)?.let { product = it }
                    }
                    line.startsWith("N:") -> {
                        name = line.substringAfter("Name=", "").trim().trim('"')
                    }
                    line.startsWith("U:") -> {
                        uniq = line.substringAfter("Uniq=", "").trim().trim('"')
                    }
                    line.startsWith("H:") -> {
                        val handlers = line.substringAfter("Handlers=", "")
                        Regex("""\bevent\d+\b""").findAll(handlers).forEach { m ->
                            eventNodes.add("/dev/input/${m.value}")
                        }
                    }
                }
            }
            if (eventNodes.isEmpty() || name.isBlank()) continue
            val nameLower = name.lowercase(Locale.ROOT)
            if (INTERNAL_BOARD_INPUT_NOISE.any { nameLower.contains(it) }) continue
            val isBtOrUsbBus = busHex == "0005" || busHex == "0003"
            val hasRemoteName = EXTERNAL_REMOTE_KEYWORDS.any { nameLower.contains(it) }
            if (isBtOrUsbBus || hasRemoteName) {
                for (ep in eventNodes) {
                    out[ep] = ExternalHidNode(
                        eventPath = ep,
                        name = name,
                        vendorId = vendor,
                        productId = product,
                        uniq = uniq
                    )
                }
            }
        }
        return out
    }

    internal fun mapLinuxEvKeyNameToAndroidKeyCode(linuxKeyName: String): Int = when (linuxKeyName.trim().uppercase(Locale.ROOT)) {
        "KEY_POWER", "KEY_POWER2" -> KeyEvent.KEYCODE_TV_POWER
        "KEY_WAKEUP" -> KeyEvent.KEYCODE_WAKEUP
        "KEY_SLEEP", "KEY_SUSPEND" -> KeyEvent.KEYCODE_SLEEP
        "KEY_UP" -> KeyEvent.KEYCODE_DPAD_UP
        "KEY_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
        "KEY_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
        "KEY_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "KEY_ENTER", "KEY_KPENTER", "KEY_OK", "BTN_SELECT", "BTN_SOUTH", "BTN_A" -> KeyEvent.KEYCODE_DPAD_CENTER
        "KEY_BACK", "KEY_ESC", "BTN_EAST", "BTN_B" -> KeyEvent.KEYCODE_BACK
        "KEY_HOMEPAGE", "KEY_HOME" -> KeyEvent.KEYCODE_HOME
        "KEY_MENU", "KEY_PROPS", "KEY_PROGRAM", "KEY_PVR" -> KeyEvent.KEYCODE_MENU
        "KEY_VOLUMEUP" -> KeyEvent.KEYCODE_VOLUME_UP
        "KEY_VOLUMEDOWN" -> KeyEvent.KEYCODE_VOLUME_DOWN
        "KEY_MUTE" -> KeyEvent.KEYCODE_VOLUME_MUTE
        "KEY_CHANNELUP", "KEY_PAGEUP", "KEY_NEXTSONG" -> KeyEvent.KEYCODE_CHANNEL_UP
        "KEY_CHANNELDOWN", "KEY_PAGEDOWN", "KEY_PREVIOUSSONG" -> KeyEvent.KEYCODE_CHANNEL_DOWN
        "KEY_PLAYPAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        "KEY_PLAY" -> KeyEvent.KEYCODE_MEDIA_PLAY
        "KEY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PAUSE
        "KEY_STOP", "KEY_STOPCD" -> KeyEvent.KEYCODE_MEDIA_STOP
        "KEY_SEARCH", "KEY_VOICECOMMAND", "KEY_ASSISTANT" -> KeyEvent.KEYCODE_VOICE_ASSIST
        "KEY_RED", "KEY_F1" -> KeyEvent.KEYCODE_PROG_RED
        "KEY_GREEN", "KEY_F2" -> KeyEvent.KEYCODE_PROG_GREEN
        "KEY_YELLOW", "KEY_F3" -> KeyEvent.KEYCODE_PROG_YELLOW
        "KEY_BLUE", "KEY_F4" -> KeyEvent.KEYCODE_PROG_BLUE
        "KEY_0", "KEY_KP0" -> KeyEvent.KEYCODE_0
        "KEY_1", "KEY_KP1" -> KeyEvent.KEYCODE_1
        "KEY_2", "KEY_KP2" -> KeyEvent.KEYCODE_2
        "KEY_3", "KEY_KP3" -> KeyEvent.KEYCODE_3
        "KEY_4", "KEY_KP4" -> KeyEvent.KEYCODE_4
        "KEY_5", "KEY_KP5" -> KeyEvent.KEYCODE_5
        "KEY_6", "KEY_KP6" -> KeyEvent.KEYCODE_6
        "KEY_7", "KEY_KP7" -> KeyEvent.KEYCODE_7
        "KEY_8", "KEY_KP8" -> KeyEvent.KEYCODE_8
        "KEY_9", "KEY_KP9" -> KeyEvent.KEYCODE_9
        else -> KeyEvent.KEYCODE_UNKNOWN
    }

    suspend fun dispatchScreenOffExternalKey(
        context: Context,
        keyCode: Int,
        descriptor: String,
        vpKey: String,
        remoteName: String = "Bluetooth HID Remote"
    ): String {
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        val cleanDesc = descriptor.trim()
        val effectiveVp = vpKey.trim().ifBlank { buildVendorProductKey(0, 0, remoteName) }

        val pending = _pendingLearnFlow.value
        if (pending != null && System.currentTimeMillis() <= pending.expiresAtMs && cleanDesc.isNotEmpty()) {
            _lockedRoomsFlow.value = bindDescriptorSetToTvPure(
                existingRooms = _lockedRoomsFlow.value,
                targetTvIp = pending.tvIp,
                targetTvName = pending.tvName,
                remoteName = remoteName,
                descriptorsToBind = setOf(cleanDesc),
                vpKey = effectiveVp
            )
            _pendingLearnFlow.value = null
            saveMatrixToPrefs(appCtx)
            return "🔒 Đã khóa cứng \"$remoteName\" ➔ ${pending.tvName} (${pending.tvIp})!"
        }

        if (DuyBoxPhoneMeshEngine.tryForwardBtKeyViaMesh(appCtx, keyCode, cleanDesc, effectiveVp, remoteName)) {
            val meshCfg = DuyBoxPhoneMeshEngine.readConfig(appCtx)
            Log.i("BtRemoteMesh", "Mesh forwarded screen-off BT key=$keyCode from '${meshCfg.floorLabel}' -> Master ${meshCfg.masterHubIp} (tv=${meshCfg.assignedFloorTvIp})")
            return "🛜 Mesh (${meshCfg.floorLabel}): Đã chuyển phím Remote BT ➔ Trạm Chủ ${meshCfg.masterHubIp}!"
        }
        DuyBoxPhoneMeshEngine.noteLocalMasterKeyDispatched(cleanDesc.ifEmpty { effectiveVp }, keyCode)

        val meshAssignedTv = DuyBoxPhoneMeshEngine.readConfig(appCtx).assignedFloorTvIp.takeIf { it.isNotBlank() }
        val primaryIp = meshAssignedTv ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val resolvedTvIp = resolveLockedTvIpPure(
            rooms = _lockedRoomsFlow.value,
            descriptor = cleanDesc,
            vpKey = effectiveVp,
            fallbackPrimaryTvIp = primaryIp
        )
        if (resolvedTvIp.isBlank() || resolvedTvIp == WirelessTvCastEngine.LOCAL_HOST_IP) return ""

        val translated = if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            RemoteKeyIntent.ConfirmShort
        } else {
            val interceptVol = !VoiceAntiNoiseBridge.isTtsCurrentlyActive()
            translateKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode), interceptVolumeKeys = interceptVol)
        } ?: return ""

        if (translated is RemoteKeyIntent.MediaCommand && translated.command.isBlank()) return ""

        val roomName = _lockedRoomsFlow.value.firstOrNull { it.tvIp == resolvedTvIp }?.tvName
            ?: WirelessTvCastEngine.friendlyTvName(resolvedTvIp, resolvedTvIp)
        VoiceAntiNoiseBridge.wakePhoneScreenBrieflyOnVoiceWake(appCtx)
        if (translated !is RemoteKeyIntent.TvPowerAction) {
            ensureTargetTvAwakeOnRemotePress(
                context = appCtx,
                targetTvIp = resolvedTvIp,
                targetTvName = roomName,
                isExplicitWakeKey = (keyCode == KeyEvent.KEYCODE_HOME)
            )
        }
        Log.i("BtRemoteScreenOff", "Screen-off BT key=$keyCode remote='$remoteName' desc='$cleanDesc' -> $roomName ($resolvedTvIp) intent=$translated")
        return DuyBoxTvPresentationEngine.handleSecondaryRoomRemoteIntent(
            context = appCtx,
            roomTvIp = resolvedTvIp,
            roomTvName = roomName,
            intent = translated
        )
    }

    private fun resolveDescriptorForHidNode(node: ExternalHidNode): Pair<String, String> {
        val vpKey = buildVendorProductKey(node.vendorId, node.productId, node.name)
        runCatching {
            for (id in InputDevice.getDeviceIds()) {
                val dev = InputDevice.getDevice(id) ?: continue
                if (dev.name?.trim().equals(node.name, ignoreCase = true)) {
                    val d = dev.descriptor?.trim().orEmpty()
                    if (d.isNotEmpty()) return d to buildVendorProductKey(dev.vendorId, dev.productId, dev.name.orEmpty())
                }
            }
        }
        val fallbackDesc = node.uniq.ifBlank { "hid:${node.name.lowercase(Locale.ROOT)}" }
        return fallbackDesc to vpKey
    }

    private fun readProcBusInputDevicesRootOrDirect(): String {
        runCatching {
            val f = java.io.File("/proc/bus/input/devices")
            if (f.canRead()) {
                val t = f.readText()
                if (t.isNotBlank()) return t
            }
        }
        return runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat /proc/bus/input/devices"))
            val txt = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor()
            txt
        }.getOrDefault("")
    }

    /**
     * Trực gác HID cấp nhân Linux (`/dev/input/event*` qua `su -c getevent -ql`) cho điện thoại TV Box đã root:
     * Khắc phục giới hạn AOSP `PhoneWindowManager` nuốt phím D-Pad & `KEY_POWER` của Remote Bluetooth khi màn hình
     * vật lý của điện thoại TẮT ĐEN HOÀN TOÀN (`Display Power: state=OFF`).
     * Chỉ xử lý khi `!powerManager.isInteractive` để 0% trùng lặp với `MainActivity` / `AccessibilityService` lúc màn hình sáng!
     */
    @Volatile private var lastMouseClickAtMs: Long = 0L
    @Volatile private var consumingMouseClickGesture: Boolean = false
    @Volatile private var lastForegroundUiMouseConsumeAtMs: Long = 0L

    internal fun mapLinuxMouseButtonToActionPure(linuxKey: String): String? =
        when (linuxKey.trim().uppercase(Locale.ROOT)) {
            "BTN_MOUSE", "BTN_LEFT" -> "LEFT"
            "BTN_RIGHT", "BTN_SIDE", "BTN_BACK", "BTN_EXTRA" -> "RIGHT"
            "BTN_MIDDLE", "BTN_TASK" -> "MIDDLE"
            else -> null
        }

    internal fun shouldHidWatcherCaptureInput(context: Context): Boolean {
        if (DuyBoxTvPresentationEngine.oledBlackoutRemoteModeFlow.value) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isInteractive == false) return true
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isKeyguardLocked == true) return true
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val mainDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (mainDisplay != null && mainDisplay.state != Display.STATE_ON) return true
        // Samsung Galaxy Z Flip5/3 when folded: displayId 0 becomes cover screen (ON) while inner displayId 1 is OFF
        if (dm?.displays?.any { it.displayId <= 1 && (it.flags and Display.FLAG_SECURE) != 0 && it.state != Display.STATE_ON } == true) return true
        return false
    }

    internal fun parseSignedHexEvRelValuePure(hexOrDec: String): Int {
        val clean = hexOrDec.trim().removePrefix("0x").removePrefix("0X")
        if (clean.isEmpty()) return 0
        return try {
            clean.toLong(16).toInt()
        } catch (_: Exception) {
            clean.toIntOrNull() ?: 0
        }
    }

    /**
     * Chuyển tiếp Chuột Máy Tính gắn ngoài (Bluetooth Mouse như `F20-BTmouse-1 Mouse` hoặc Chuột USB OTG)
     * điều khiển trực tiếp Màn Hình Phản Chiếu 1920x1080 trên Tivi (0 ảnh hưởng cảm ứng ngón tay trên màn hình điện thoại!):
     * - Di chuột -> di chuyển con trỏ 1920x1080 & sáng viền ô Kênh / Đá Banh / Kho Phim / YouTube trên Tivi.
     * - Chuột Trái -> Mở mục đang trỏ trên Tivi.
     * - Chuột Phải -> Phím BACK thông minh (đang phát video thì mở lại Màn Hình Chính DUYTV 1080p lên Tivi!).
     * - Con lăn chuột -> Lên/Xuống kệ hoặc Chuyển kênh CH+/CH-.
     */
    fun interceptExternalMouseForProjectedTv(
        activity: android.app.Activity,
        event: android.view.MotionEvent,
        pinnedTvIp: String? = null
    ): Boolean {
        val isMouseSource = (event.source and InputDevice.SOURCE_MOUSE) != 0 ||
            (event.source and InputDevice.SOURCE_MOUSE_RELATIVE) != 0 ||
            (event.pointerCount > 0 && event.getToolType(0) == android.view.MotionEvent.TOOL_TYPE_MOUSE)
        if (!isMouseSource) return false
        val devSources = event.device?.sources ?: 0
        if ((devSources and InputDevice.SOURCE_TOUCHSCREEN) != 0 &&
            (devSources and InputDevice.SOURCE_MOUSE) == 0 &&
            (event.source and InputDevice.SOURCE_MOUSE) == 0
        ) return false

        ensureMatrixLoaded(activity)
        val primaryIp = pinnedTvIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(activity)
        val desc = event.device?.descriptor?.trim().orEmpty()
        val vpKey = event.device?.let { buildVendorProductKey(it.vendorId, it.productId, it.name.orEmpty()) }.orEmpty()
        val targetIp = resolveLockedTvIpPure(
            rooms = _lockedRoomsFlow.value,
            descriptor = desc,
            vpKey = vpKey,
            fallbackPrimaryTvIp = primaryIp
        )
        if (targetIp.isBlank() || targetIp == WirelessTvCastEngine.LOCAL_HOST_IP) return false

        val isProjectedOnTv = DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(targetIp) ||
            DuyBoxTvPresentationEngine.isPresentationMountedFlow.value
        val isOledBlack = DuyBoxTvPresentationEngine.oledBlackoutRemoteModeFlow.value
        val winW = (activity.window?.decorView?.width?.takeIf { it > 0 } ?: 1080).toFloat()
        val winH = (activity.window?.decorView?.height?.takeIf { it > 0 } ?: 2400).toFloat()
        val normX = (event.x / winW).coerceIn(0f, 1f)
        val normY = (event.y / winH).coerceIn(0f, 1f)
        val isCompactCoverDisplay = winW <= 820f && winH <= 820f
        val isExplicitlyLockedRoom = _lockedRoomsFlow.value.any { r ->
            r.tvIp == targetIp && (
                (desc.isNotBlank() && desc in r.lockedRemoteDescriptors) ||
                    (vpKey.isNotBlank() && r.vendorProductSiblingKey.isNotBlank() &&
                        vpKey.endsWith(r.vendorProductSiblingKey.substringAfterLast(":")))
                )
        }
        val shouldRouteToTv = isOledBlack || isCompactCoverDisplay || isExplicitlyLockedRoom ||
            isProjectedOnTv || activity is com.duytv.duybox.TvRoomWindowActivity
        if (!shouldRouteToTv) return false

        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_SCROLL -> {
                val vScroll = event.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL)
                if (kotlin.math.abs(vScroll) >= 0.05f && (isProjectedOnTv || isOledBlack || isCompactCoverDisplay || isExplicitlyLockedRoom || WirelessTvCastEngine.isWifiSessionActive(activity))) {
                    lastForegroundUiMouseConsumeAtMs = System.currentTimeMillis()
                    DuyBoxTvPresentationEngine.onExternalMouseScrollAsync(activity, vScroll, targetIp)
                    return true
                }
            }
            android.view.MotionEvent.ACTION_HOVER_MOVE, android.view.MotionEvent.ACTION_MOVE -> {
                if (isProjectedOnTv || isOledBlack) {
                    lastForegroundUiMouseConsumeAtMs = System.currentTimeMillis()
                    DuyBoxTvPresentationEngine.onExternalMouseHoverNormalized(activity, normX, normY, targetIp, pushToCastV2OnSettle = true)
                    if (consumingMouseClickGesture || isOledBlack || isCompactCoverDisplay) return true
                }
            }
            android.view.MotionEvent.ACTION_BUTTON_PRESS, android.view.MotionEvent.ACTION_DOWN -> {
                val btn = if (event.actionMasked == android.view.MotionEvent.ACTION_BUTTON_PRESS) event.actionButton else event.buttonState
                val isRight = (btn and android.view.MotionEvent.BUTTON_SECONDARY) != 0 ||
                    (btn and android.view.MotionEvent.BUTTON_BACK) != 0
                val isMiddle = (btn and android.view.MotionEvent.BUTTON_TERTIARY) != 0
                val isLeft = !isRight && !isMiddle && (btn == 0 || (btn and android.view.MotionEvent.BUTTON_PRIMARY) != 0)
                val now = System.currentTimeMillis()

                if (isRight || isMiddle) {
                    if (now - lastMouseClickAtMs >= 160L) {
                        lastMouseClickAtMs = now
                        lastForegroundUiMouseConsumeAtMs = now
                        DuyBoxTvPresentationEngine.onExternalMouseClickAsync(
                            context = activity,
                            button = if (isRight) "RIGHT" else "MIDDLE",
                            normX = normX,
                            normY = normY,
                            explicitTargetIp = targetIp
                        )
                    }
                    consumingMouseClickGesture = true
                    return true
                }
                if (isLeft && (isOledBlack || isCompactCoverDisplay || isExplicitlyLockedRoom || activity is com.duytv.duybox.TvRoomWindowActivity)) {
                    if (now - lastMouseClickAtMs >= 160L) {
                        lastMouseClickAtMs = now
                        lastForegroundUiMouseConsumeAtMs = now
                        DuyBoxTvPresentationEngine.onExternalMouseClickAsync(
                            context = activity,
                            button = "LEFT",
                            normX = normX,
                            normY = normY,
                            explicitTargetIp = targetIp
                        )
                    }
                    consumingMouseClickGesture = true
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_BUTTON_RELEASE,
            android.view.MotionEvent.ACTION_CANCEL -> {
                if (consumingMouseClickGesture) {
                    // Giải phóng ngay cả khi trình điều khiển Chuột Bluetooth chỉ phát ACTION_BUTTON_RELEASE (không phát ACTION_UP khi nhả Chuột Phải/Giữa!)
                    if (event.actionMasked != android.view.MotionEvent.ACTION_BUTTON_RELEASE || event.buttonState == 0) {
                        consumingMouseClickGesture = false
                    }
                    return true
                }
            }
        }
        return false
    }

    fun syncRootedScreenOffHidWatcher(context: Context) {
        if (rootedHidWatcherJob?.isActive == true) return
        val appCtx = context.applicationContext
        rootedHidWatcherJob = hidWatcherScope.launch {
            var knownNodes = parseProcBusInputExternalRemotes(readProcBusInputDevicesRootOrDirect())
            val negativeInternalNodes = ConcurrentHashMap.newKeySet<String>()
            var lastNodeRefreshMs = System.currentTimeMillis()
            val getEventLineRx = Regex("""^\s*(/dev/input/event\d+):\s+EV_KEY\s+([A-Z0-9_]+)\s+DOWN\s*$""")
            val getRelLineRx = Regex("""^\s*(/dev/input/event\d+):\s+EV_REL\s+(REL_X|REL_Y|REL_WHEEL)\s+([0-9a-fA-F]+)\s*$""")
            val proc = try {
                Runtime.getRuntime().exec(arrayOf("su", "-c", "getevent -ql"))
            } catch (_: Exception) {
                return@launch
            }
            rootedHidProcess = proc
            try {
                var pendingDx = 0f
                var pendingDy = 0f
                var lastRelFlushMs = 0L
                var trailingRelFlushJob: kotlinx.coroutines.Job? = null
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (raw in lines) {
                        if (!isActive) break
                        if (!shouldHidWatcherCaptureInput(appCtx) ||
                            System.currentTimeMillis() - lastForegroundUiMouseConsumeAtMs < 280L
                        ) continue
                        val trimmed = raw.trim()
                        val relMatch = getRelLineRx.find(trimmed)
                        if (relMatch != null) {
                            val devPath = relMatch.groupValues[1]
                            if (negativeInternalNodes.contains(devPath)) continue
                            val axis = relMatch.groupValues[2]
                            val signedVal = parseSignedHexEvRelValuePure(relMatch.groupValues[3])
                            var node = knownNodes[devPath]
                            val now = System.currentTimeMillis()
                            if (node == null && now - lastNodeRefreshMs >= 4000L) {
                                lastNodeRefreshMs = now
                                knownNodes = parseProcBusInputExternalRemotes(readProcBusInputDevicesRootOrDirect())
                                node = knownNodes[devPath]
                                if (node == null) negativeInternalNodes.add(devPath)
                            }
                            if (node == null) continue
                            val (desc, vpKey) = resolveDescriptorForHidNode(node)
                            val targetIp = resolveLockedTvIpPure(
                                rooms = _lockedRoomsFlow.value,
                                descriptor = desc,
                                vpKey = vpKey,
                                fallbackPrimaryTvIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
                            )
                            if (axis == "REL_WHEEL") {
                                DuyBoxTvPresentationEngine.onExternalMouseScrollAsync(appCtx, signedVal.toFloat(), targetIp)
                            } else {
                                if (axis == "REL_X") pendingDx += signedVal.toFloat() else pendingDy += signedVal.toFloat()
                                if (now - lastRelFlushMs >= 40L) {
                                    trailingRelFlushJob?.cancel()
                                    val sendX = pendingDx; val sendY = pendingDy
                                    pendingDx = 0f; pendingDy = 0f; lastRelFlushMs = now
                                    DuyBoxTvPresentationEngine.onExternalMouseRelativeDelta(appCtx, sendX, sendY, targetIp)
                                } else {
                                    trailingRelFlushJob?.cancel()
                                    trailingRelFlushJob = hidWatcherScope.launch {
                                        kotlinx.coroutines.delay(50L)
                                        val tailX = pendingDx; val tailY = pendingDy
                                        if (tailX != 0f || tailY != 0f) {
                                            pendingDx = 0f; pendingDy = 0f; lastRelFlushMs = System.currentTimeMillis()
                                            DuyBoxTvPresentationEngine.onExternalMouseRelativeDelta(appCtx, tailX, tailY, targetIp)
                                        }
                                    }
                                }
                            }
                            continue
                        }

                        val m = getEventLineRx.find(trimmed) ?: continue
                        val devPath = m.groupValues[1]
                        if (negativeInternalNodes.contains(devPath)) continue
                        val linuxKey = m.groupValues[2]
                        var node = knownNodes[devPath]
                        val now = System.currentTimeMillis()
                        if (node == null && now - lastNodeRefreshMs >= 4000L) {
                            lastNodeRefreshMs = now
                            knownNodes = parseProcBusInputExternalRemotes(readProcBusInputDevicesRootOrDirect())
                            node = knownNodes[devPath]
                            if (node == null) negativeInternalNodes.add(devPath)
                        }
                        if (node == null) continue
                        val (desc, vpKey) = resolveDescriptorForHidNode(node)
                        val mouseBtn = mapLinuxMouseButtonToActionPure(linuxKey)
                        if (mouseBtn != null) {
                            val targetIp = resolveLockedTvIpPure(
                                rooms = _lockedRoomsFlow.value,
                                descriptor = desc,
                                vpKey = vpKey,
                                fallbackPrimaryTvIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
                            )
                            Log.i("BtRemoteHidMouse", "HID mouse $linuxKey -> $mouseBtn remote='${node.name}' -> $targetIp")
                            DuyBoxTvPresentationEngine.onExternalMouseClickAsync(appCtx, mouseBtn, null, null, targetIp)
                            continue
                        }
                        val androidKey = mapLinuxEvKeyNameToAndroidKeyCode(linuxKey)
                        if (androidKey == KeyEvent.KEYCODE_UNKNOWN) continue
                        hidWatcherScope.launch {
                            dispatchScreenOffExternalKey(
                                context = appCtx,
                                keyCode = androidKey,
                                descriptor = desc,
                                vpKey = vpKey,
                                remoteName = node.name
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { proc.destroy() }
                if (rootedHidProcess === proc) rootedHidProcess = null
            }
        }
    }

    fun stopRootedScreenOffHidWatcher() {
        rootedHidWatcherJob?.cancel()
        rootedHidWatcherJob = null
        runCatching { rootedHidProcess?.destroy() }
        rootedHidProcess = null
    }

    fun tryAutoEnableAccessibilityKeyFilter(context: Context): Boolean {
        val appCtx = context.applicationContext
        val svcComponent = "${appCtx.packageName}/com.duytv.duybox.DuyBoxBtRemoteAccessibilityService"
        val cr = appCtx.contentResolver
        val alreadyEnabled = runCatching {
            Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().contains(svcComponent)
        }.getOrDefault(false)
        if (alreadyEnabled) return true
        val directOk = try {
            val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val updated = if (cur.isBlank() || cur == "null") svcComponent else "$cur:$svcComponent"
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated)
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (_: Exception) {
            false
        }
        if (directOk) return true
        // Fallback tự kích hoạt qua root (`su -c`) trên máy TV Box đã root (vd: Samsung Z Flip3 Magisk)
        hidWatcherScope.launch {
            runCatching {
                val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                    ?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                if (!cur.contains(svcComponent)) {
                    val updated = if (cur.isEmpty()) svcComponent else "$cur:$svcComponent"
                    Runtime.getRuntime().exec(
                        arrayOf(
                            "su", "-c",
                            "settings put secure enabled_accessibility_services '$updated'; settings put secure accessibility_enabled 1"
                        )
                    ).waitFor()
                }
            }
        }
        return false
    }

    fun lockOrAddTvRoom(context: Context, tvIp: String, tvName: String) {
        val cleanIp = tvIp.trim()
        if (cleanIp.isEmpty() || cleanIp == WirelessTvCastEngine.LOCAL_HOST_IP || !WirelessTvCastEngine.isValidIpv4OrLocal(cleanIp)) return
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        val friendly = WirelessTvCastEngine.friendlyTvName(cleanIp, tvName)
        val cur = _lockedRoomsFlow.value.toMutableList()
        val idx = cur.indexOfFirst { it.tvIp == cleanIp }
        if (idx >= 0) {
            cur[idx] = cur[idx].copy(tvName = friendly)
        } else if (cur.size < MAX_LOCKED_TV_ROOMS) {
            cur.add(LockedTvRoom(tvIp = cleanIp, tvName = friendly))
        }
        _lockedRoomsFlow.value = cur
        perTvCursorMap.putIfAbsent(cleanIp, TvCursorState(cursorVisible = true))
        saveMatrixToPrefs(appCtx)
    }

    fun unlockAndRemoveTvRoom(context: Context, tvIp: String) {
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        _lockedRoomsFlow.value = _lockedRoomsFlow.value.filterNot { it.tvIp == tvIp.trim() }
        perTvCursorMap.remove(tvIp.trim())
        perTvDigitBufferMap.remove(tvIp.trim())
        if (_pendingLearnFlow.value?.tvIp == tvIp.trim()) _pendingLearnFlow.value = null
        saveMatrixToPrefs(appCtx)
    }

    fun armLearnRemoteForTv(context: Context, tvIp: String, tvName: String) {
        lockOrAddTvRoom(context, tvIp, tvName)
        _pendingLearnFlow.value = PendingRemoteLearnTarget(
            tvIp = tvIp.trim(),
            tvName = WirelessTvCastEngine.friendlyTvName(tvIp, tvName),
            expiresAtMs = System.currentTimeMillis() + 20_000L
        )
    }

    fun cancelLearnRemote() {
        _pendingLearnFlow.value = null
    }

    fun unbindRemoteFromTv(context: Context, tvIp: String) {
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        _lockedRoomsFlow.value = _lockedRoomsFlow.value.map { r ->
            if (r.tvIp == tvIp.trim()) r.copy(lockedRemoteName = "", lockedRemoteDescriptors = emptySet(), vendorProductSiblingKey = "")
            else r
        }
        saveMatrixToPrefs(appCtx)
    }

    internal fun buildVendorProductKey(vendorId: Int, productId: Int, rawName: String): String {
        val cleanPrefix = rawName.trim().lowercase(Locale.ROOT)
            .substringBefore(" consumer")
            .substringBefore(" keyboard")
            .substringBefore(" mouse")
            .take(18)
        return if (vendorId == 0 && productId == 0) cleanPrefix else "$vendorId:$productId:$cleanPrefix"
    }

    /**
     * Khóa cứng Remote Bluetooth (bao gồm tất cả HID sub-interface Keyboard + Consumer Control của cùng 1 chiếc Remote)
     * vào đúng 1 Tivi cụ thể, đồng thời tự gỡ descriptor đó khỏi Tivi khác để đảm bảo 1 Remote = 1 Tivi độc lập tuyệt đối!
     */
    internal fun bindDescriptorSetToTvPure(
        existingRooms: List<LockedTvRoom>,
        targetTvIp: String,
        targetTvName: String,
        remoteName: String,
        descriptorsToBind: Set<String>,
        vpKey: String
    ): List<LockedTvRoom> {
        val cleanIp = targetTvIp.trim()
        val cleaned = existingRooms.map { r ->
            if (r.tvIp == cleanIp) r
            else {
                val remDesc = r.lockedRemoteDescriptors - descriptorsToBind
                val sameVpOnly = remDesc.isEmpty() && r.vendorProductSiblingKey == vpKey
                if (remDesc.size != r.lockedRemoteDescriptors.size || sameVpOnly) {
                    r.copy(
                        lockedRemoteDescriptors = remDesc,
                        lockedRemoteName = if (remDesc.isEmpty()) "" else r.lockedRemoteName,
                        vendorProductSiblingKey = if (remDesc.isEmpty()) "" else r.vendorProductSiblingKey
                    )
                } else r
            }
        }.toMutableList()
        val idx = cleaned.indexOfFirst { it.tvIp == cleanIp }
        val updatedRoom = if (idx >= 0) {
            val prev = cleaned[idx]
            prev.copy(
                tvName = targetTvName.ifBlank { prev.tvName },
                lockedRemoteName = remoteName,
                lockedRemoteDescriptors = prev.lockedRemoteDescriptors + descriptorsToBind,
                vendorProductSiblingKey = vpKey
            )
        } else {
            LockedTvRoom(
                tvIp = cleanIp,
                tvName = targetTvName.ifBlank { cleanIp },
                lockedRemoteName = remoteName,
                lockedRemoteDescriptors = descriptorsToBind,
                vendorProductSiblingKey = vpKey
            )
        }
        if (idx >= 0) cleaned[idx] = updatedRoom else cleaned.add(updatedRoom)
        return cleaned
    }

    internal fun resolveLockedTvIpPure(
        rooms: List<LockedTvRoom>,
        descriptor: String,
        vpKey: String,
        fallbackPrimaryTvIp: String
    ): String {
        if (descriptor.isNotBlank()) {
            rooms.firstOrNull { descriptor in it.lockedRemoteDescriptors }?.let { return it.tvIp }
        }
        // Chỉ khớp theo vpKey nếu chỉ có DUY NHẤT 1 phòng đang giữ vpKey đó (chống trùng 2 Remote cùng hãng VID:PID!)
        if (vpKey.isNotBlank()) {
            val vpMatches = rooms.filter { it.vendorProductSiblingKey == vpKey }
            if (vpMatches.size == 1) return vpMatches.first().tvIp
            val vpSuffix = vpKey.substringAfterLast(":").trim()
            if (vpSuffix.length >= 4) {
                val suffixMatches = rooms.filter { it.vendorProductSiblingKey.substringAfterLast(":").trim() == vpSuffix }
                if (suffixMatches.size == 1) return suffixMatches.first().tvIp
            }
        }
        return fallbackPrimaryTvIp
    }

    /**
     * Xử lý học khóa Remote hoặc tra cứu Tivi đích cho `KeyEvent` từ Remote Bluetooth:
     * - Nếu đang mở chế độ "🔒 Bấm phím bất kỳ trên Remote để khóa vào Tivi X": tự thu thập cả các sub-interface HID anh em
     *   (Keyboard + Consumer Control cùng VID:PID đang kết nối) và khóa vào Tivi X, trả về `Pair(learnedBanner, tvIp)`.
     * - Bình thường: trả về `Pair(null, targetTvIp)` để định tuyến lệnh thẳng tới đúng Tivi của Remote đó!
     */
    fun interceptLearnOrResolveTargetTv(
        context: Context,
        event: KeyEvent,
        fallbackPrimaryTvIp: String
    ): Pair<String?, String> {
        val appCtx = context.applicationContext
        ensureMatrixLoaded(appCtx)
        val dev = event.device
        val descriptor = dev?.descriptor?.trim().orEmpty()
        val devName = dev?.name?.trim().orEmpty().ifBlank { "Remote Bluetooth" }
        val vpKey = if (dev != null) buildVendorProductKey(dev.vendorId, dev.productId, devName) else ""

        val pending = _pendingLearnFlow.value
        if (pending != null) {
            if (System.currentTimeMillis() > pending.expiresAtMs) {
                _pendingLearnFlow.value = null
            } else if (descriptor.isNotBlank() && dev != null && isExternalRemoteOrController(dev)) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    // Gom luôn các HID sub-interface cùng chiếc Remote (nếu chỉ có 1 chiếc cùng VID:PID chưa khóa)
                    val siblingDescs = mutableSetOf(descriptor)
                    runCatching {
                        val sameVidPidDevs = InputDevice.getDeviceIds().toList().mapNotNull { id -> InputDevice.getDevice(id) }
                            .filter { d -> isExternalRemoteOrController(d) && buildVendorProductKey(d.vendorId, d.productId, d.name.orEmpty()) == vpKey }
                        if (sameVidPidDevs.size <= 3) {
                            sameVidPidDevs.mapNotNull { d -> d.descriptor?.trim()?.takeIf { s -> s.isNotEmpty() } }
                                .forEach { s -> siblingDescs.add(s) }
                        }
                    }
                    _lockedRoomsFlow.value = bindDescriptorSetToTvPure(
                        existingRooms = _lockedRoomsFlow.value,
                        targetTvIp = pending.tvIp,
                        targetTvName = pending.tvName,
                        remoteName = devName,
                        descriptorsToBind = siblingDescs,
                        vpKey = vpKey
                    )
                    _pendingLearnFlow.value = null
                    saveMatrixToPrefs(appCtx)
                    return "🔒 Đã khóa cứng \"$devName\" ➔ ${pending.tvName} (${pending.tvIp})!" to pending.tvIp
                }
                return "" to pending.tvIp
            }
        }

        val resolvedIp = resolveLockedTvIpPure(
            rooms = _lockedRoomsFlow.value,
            descriptor = descriptor,
            vpKey = vpKey,
            fallbackPrimaryTvIp = fallbackPrimaryTvIp
        )
        return null to resolvedIp
    }

    fun getCursorForTv(tvIp: String): TvCursorState =
        perTvCursorMap[tvIp.trim()] ?: _cursorFlow.value

    fun stepCursorForTv(
        tvIp: String,
        isPrimaryTv: Boolean,
        dir: DpadDir,
        topNavCount: Int,
        filterCount: Int,
        contentCount: Int,
        gridColumns: Int
    ): TvCursorState {
        val cleanIp = tvIp.trim()
        val cur = perTvCursorMap[cleanIp] ?: _cursorFlow.value
        val next = computeNextCursor(cur, dir, topNavCount, filterCount, contentCount, gridColumns)
        perTvCursorMap[cleanIp] = next
        if (isPrimaryTv) {
            _cursorFlow.value = next
        }
        return next
    }

    fun appendDigitForTv(tvIp: String, digit: Int): String {
        val clean = tvIp.trim()
        val cur = perTvDigitBufferMap[clean].orEmpty()
        val next = if (cur.length < 3) cur + digit.toString() else cur
        perTvDigitBufferMap[clean] = next
        return next
    }

    fun consumeDigitBufferForTv(tvIp: String): Int {
        val clean = tvIp.trim()
        val raw = perTvDigitBufferMap.remove(clean).orEmpty()
        return raw.toIntOrNull() ?: 0
    }

    private val _connectedRemotesFlow = MutableStateFlow<List<String>>(emptyList())
    val connectedRemotesFlow: StateFlow<List<String>> = _connectedRemotesFlow.asStateFlow()

    private val _cursorFlow = MutableStateFlow(TvCursorState())
    val cursorFlow: StateFlow<TvCursorState> = _cursorFlow.asStateFlow()

    @Volatile private var listenerRegistered = false
    private val okDownTimestampByDev = ConcurrentHashMap<Int, Long>()
    private val okLongPressConsumedByDev = ConcurrentHashMap<Int, Boolean>()
    private val lastVolumeDispatchByDev = ConcurrentHashMap<Int, Long>()

    fun ensureInputMonitor(context: Context) {
        refreshConnectedRemotes(context)
        if (listenerRegistered) return
        val im = context.applicationContext.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return
        try {
            im.registerInputDeviceListener(object : InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(deviceId: Int) = refreshConnectedRemotes(context)
                override fun onInputDeviceRemoved(deviceId: Int) = refreshConnectedRemotes(context)
                override fun onInputDeviceChanged(deviceId: Int) = refreshConnectedRemotes(context)
            }, Handler(Looper.getMainLooper()))
            listenerRegistered = true
        } catch (_: Exception) {}
    }

    fun refreshConnectedRemotes(context: Context) {
        try {
            val names = mutableListOf<String>()
            for (id in InputDevice.getDeviceIds()) {
                val dev = InputDevice.getDevice(id) ?: continue
                if (isExternalRemoteOrController(dev)) {
                    val label = dev.name?.trim().orEmpty().ifBlank { "Bluetooth Remote #$id" }
                    if (!names.contains(label)) names.add(label)
                }
            }
            _connectedRemotesFlow.value = names
            if (names.isNotEmpty() && !_cursorFlow.value.cursorVisible) {
                _cursorFlow.value = _cursorFlow.value.copy(cursorVisible = true)
            }
        } catch (_: Exception) {}
    }

    internal fun isExternalRemoteOrController(dev: InputDevice): Boolean {
        if (dev.isVirtual) return false
        val nameLower = dev.name?.lowercase(Locale.ROOT).orEmpty()
        // Loại trừ các cảm biến/nút nguồn nội bộ của bo mạch điện thoại
        val internalNoise = listOf(
            "gpio-keys", "gpio_keys", "qpnp_pon", "pmic", "headset", "jack", "sec_touch",
            "fts_ts", "synaptics", "goodix", "NVTCapacitive", "hall", "grip", "fingerprint", "uinput-fpc"
        )
        if (internalNoise.any { nameLower.contains(it.lowercase(Locale.ROOT)) }) return false

        val src = dev.sources
        val hasDpad = (src and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD
        val hasGamepad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        val hasKeyboard = (src and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
        val isExternalFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) dev.isExternal else true

        val looksLikeBtRemoteName = listOf("remote", "ble", "bluetooth", "shield", "aquos", "sharp", "tv", "air mouse", "g10", "g20", "hid", "gamepad", "controller", "mouse", "btmouse", "f20")
            .any { nameLower.contains(it) }

        return (isExternalFlag && (hasDpad || hasGamepad || (hasKeyboard && dev.keyboardType != InputDevice.KEYBOARD_TYPE_NONE))) ||
            (looksLikeBtRemoteName && (hasDpad || hasKeyboard || hasGamepad))
    }

    fun openBluetoothPairingSettings(context: Context): String {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            "🎮 Đang mở Cài đặt Bluetooth — hãy ghép đôi Remote Bluetooth để điều khiển trực tiếp!"
        } catch (_: Exception) {
            "⚠️ Không mở được trang Bluetooth trên thiết bị này"
        }
    }

    fun revealCursorAndSync(
        zone: Int = _cursorFlow.value.zone,
        topNavIndex: Int = _cursorFlow.value.topNavIndex,
        filterIndex: Int = _cursorFlow.value.filterIndex,
        contentIndex: Int = _cursorFlow.value.contentIndex,
        visible: Boolean = _cursorFlow.value.cursorVisible
    ) {
        _cursorFlow.value = TvCursorState(
            zone = zone,
            topNavIndex = topNavIndex.coerceAtLeast(0),
            filterIndex = filterIndex.coerceAtLeast(0),
            contentIndex = contentIndex.coerceAtLeast(0),
            cursorVisible = visible
        )
    }

    /**
     * Tính bước di chuyển D-Pad 2 chiều chuẩn Google TV / NVIDIA SHIELD:
     * - ZONE_TOP_NAV (0): Trái/Phải đổi Tab & nút đỉnh; Xuống vào Hàng lọc (nếu có) hoặc Lưới nội dung.
     * - ZONE_FILTER_ROW (1): Trái/Phải đổi danh mục (VTV/HTV/Phim Chiếu Rạp/Phim Lẻ/Phim Bộ); Lên về Tab đỉnh; Xuống vào Lưới.
     * - ZONE_CONTENT (2): Trái/Phải ±1, Lên/Xuống ±columns; từ hàng đầu bấm Lên sẽ về Hàng lọc hoặc Tab đỉnh.
     */
    fun computeNextCursor(
        current: TvCursorState,
        dir: DpadDir,
        topNavCount: Int,
        filterCount: Int,
        contentCount: Int,
        gridColumns: Int
    ): TvCursorState {
        val cols = gridColumns.coerceAtLeast(1)
        val safeTopMax = (topNavCount - 1).coerceAtLeast(0)
        val safeFilterMax = (filterCount - 1).coerceAtLeast(0)
        val safeContentMax = (contentCount - 1).coerceAtLeast(0)
        val base = current.copy(
            topNavIndex = current.topNavIndex.coerceIn(0, safeTopMax),
            filterIndex = current.filterIndex.coerceIn(0, safeFilterMax),
            contentIndex = current.contentIndex.coerceIn(0, safeContentMax),
            cursorVisible = true
        )

        return when (base.zone) {
            ZONE_TOP_NAV -> when (dir) {
                DpadDir.LEFT -> base.copy(topNavIndex = (base.topNavIndex - 1).coerceAtLeast(0))
                DpadDir.RIGHT -> base.copy(topNavIndex = (base.topNavIndex + 1).coerceAtMost(safeTopMax))
                DpadDir.UP -> base
                DpadDir.DOWN -> when {
                    filterCount > 0 -> base.copy(zone = ZONE_FILTER_ROW)
                    contentCount > 0 -> base.copy(zone = ZONE_CONTENT)
                    else -> base
                }
            }
            ZONE_FILTER_ROW -> when (dir) {
                DpadDir.LEFT -> base.copy(filterIndex = (base.filterIndex - 1).coerceAtLeast(0))
                DpadDir.RIGHT -> base.copy(filterIndex = (base.filterIndex + 1).coerceAtMost(safeFilterMax))
                DpadDir.UP -> base.copy(zone = ZONE_TOP_NAV)
                DpadDir.DOWN -> if (contentCount > 0) base.copy(zone = ZONE_CONTENT, contentIndex = 0) else base
            }
            else -> when (dir) {
                DpadDir.LEFT -> {
                    if (base.contentIndex > 0) base.copy(contentIndex = base.contentIndex - 1) else base
                }
                DpadDir.RIGHT -> {
                    if (base.contentIndex < safeContentMax) base.copy(contentIndex = base.contentIndex + 1) else base
                }
                DpadDir.UP -> {
                    val prevRow = base.contentIndex - cols
                    when {
                        prevRow >= 0 -> base.copy(contentIndex = prevRow)
                        filterCount > 0 -> base.copy(zone = ZONE_FILTER_ROW)
                        else -> base.copy(zone = ZONE_TOP_NAV)
                    }
                }
                DpadDir.DOWN -> {
                    if (contentCount <= 0) base
                    else {
                        val nextRow = base.contentIndex + cols
                        if (nextRow <= safeContentMax) base.copy(contentIndex = nextRow)
                        else base.copy(contentIndex = safeContentMax)
                    }
                }
            }
        }
    }

    fun stepCursor(
        dir: DpadDir,
        topNavCount: Int,
        filterCount: Int,
        contentCount: Int,
        gridColumns: Int
    ): TvCursorState {
        val next = computeNextCursor(
            current = _cursorFlow.value,
            dir = dir,
            topNavCount = topNavCount,
            filterCount = filterCount,
            contentCount = contentCount,
            gridColumns = gridColumns
        )
        _cursorFlow.value = next
        return next
    }

    /**
     * Phân tích KeyEvent phần cứng từ Remote Bluetooth / Bàn phím HID thành hành động TV Box chuẩn xác.
     * Trả về null nếu sự kiện nên nhường cho hệ thống/TextField (ví dụ đang gõ chữ vào ô tìm kiếm).
     */
    fun translateKeyEvent(
        event: KeyEvent,
        nowMs: Long = System.currentTimeMillis(),
        interceptVolumeKeys: Boolean = true
    ): RemoteKeyIntent? {
        val code = event.keyCode

        val devKey = event.deviceId

        // 1. Phím Âm lượng & Mute (throttle 100ms theo từng Remote để 4 phòng không khóa lẫn nhau!)
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!interceptVolumeKeys) return null
            val lastVolMs = lastVolumeDispatchByDev[devKey] ?: 0L
            if (event.action == KeyEvent.ACTION_DOWN && nowMs - lastVolMs >= 100L) {
                lastVolumeDispatchByDev[devKey] = nowMs
                return RemoteKeyIntent.MediaCommand(
                    if (code == KeyEvent.KEYCODE_VOLUME_UP) "tăng âm lượng" else "giảm âm lượng"
                )
            }
            return RemoteKeyIntent.MediaCommand("") // Đánh dấu đã nuốt phím để không nhảy thanh âm lượng loa điện thoại
        }
        if (code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_MUTE) {
            return if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                RemoteKeyIntent.ToggleMute
            } else {
                RemoteKeyIntent.MediaCommand("")
            }
        }

        // 2. Phím OK / ENTER: Nhấn ngắn = Chọn / Chốt kênh; Nhấn giữ >= 520ms = Mở Mic gọi "Lâm ơi" (tách độc lập theo từng Remote Bluetooth!)
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    val wasConsumed = okLongPressConsumedByDev[devKey] == true
                    val downAt = okDownTimestampByDev[devKey] ?: nowMs
                    if (event.repeatCount == 0) {
                        okDownTimestampByDev[devKey] = nowMs
                        okLongPressConsumedByDev[devKey] = false
                    } else if (!wasConsumed && (event.isLongPress || nowMs - downAt >= 520L)) {
                        okLongPressConsumedByDev[devKey] = true
                        return RemoteKeyIntent.VoiceTrigger
                    }
                    return RemoteKeyIntent.MediaCommand("")
                }
                KeyEvent.ACTION_UP -> {
                    val wasLong = okLongPressConsumedByDev.remove(devKey) == true
                    okDownTimestampByDev.remove(devKey)
                    return if (!wasLong) RemoteKeyIntent.ConfirmShort else RemoteKeyIntent.MediaCommand("")
                }
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return null

        // 3. D-Pad 4 hướng (cho phép giữ lì tự cuộn mượt với bước repeat chẵn)
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (event.repeatCount == 0 || event.repeatCount % 2 == 0) return RemoteKeyIntent.Navigate(DpadDir.UP) else return RemoteKeyIntent.MediaCommand("")
            KeyEvent.KEYCODE_DPAD_DOWN -> if (event.repeatCount == 0 || event.repeatCount % 2 == 0) return RemoteKeyIntent.Navigate(DpadDir.DOWN) else return RemoteKeyIntent.MediaCommand("")
            KeyEvent.KEYCODE_DPAD_LEFT -> if (event.repeatCount == 0 || event.repeatCount % 2 == 0) return RemoteKeyIntent.Navigate(DpadDir.LEFT) else return RemoteKeyIntent.MediaCommand("")
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (event.repeatCount == 0 || event.repeatCount % 2 == 0) return RemoteKeyIntent.Navigate(DpadDir.RIGHT) else return RemoteKeyIntent.MediaCommand("")
        }

        if (event.repeatCount > 0) return null

        // 4. Các phím chức năng chuyên dụng của Remote TV / SHIELD / SHARP
        when (code) {
            KeyEvent.KEYCODE_WAKEUP ->
                return RemoteKeyIntent.TvPowerAction(forceTurnOn = true)
            KeyEvent.KEYCODE_SLEEP ->
                return RemoteKeyIntent.TvPowerAction(forceTurnOn = false)
            KeyEvent.KEYCODE_POWER ->
                if (event.device == null || isExternalRemoteOrController(event.device)) {
                    return RemoteKeyIntent.TvPowerAction(forceTurnOn = null)
                }
            KeyEvent.KEYCODE_TV_POWER, KeyEvent.KEYCODE_AVR_POWER, KeyEvent.KEYCODE_STB_POWER ->
                return RemoteKeyIntent.TvPowerAction(forceTurnOn = null)
            KeyEvent.KEYCODE_HOME ->
                return RemoteKeyIntent.QuickJumpTab(0)
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B ->
                return RemoteKeyIntent.Back
            KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_BOOKMARK ->
                return RemoteKeyIntent.VoiceTrigger
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_TV, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_BUTTON_Y ->
                return RemoteKeyIntent.ToggleTvProjectionMenu
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT ->
                return RemoteKeyIntent.MediaCommand("kênh tiếp")
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS ->
                return RemoteKeyIntent.MediaCommand("kênh trước")
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE ->
                return RemoteKeyIntent.MediaCommand("phát dừng")
            KeyEvent.KEYCODE_MEDIA_STOP ->
                return RemoteKeyIntent.MediaCommand("tạm dừng")
            // 4 phím màu chuẩn Tivi SHARP / Sony / LG / Box Android
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_F1 ->
                return RemoteKeyIntent.QuickJumpTab(1) // 📡 Truyền hình
            KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_F2 ->
                return RemoteKeyIntent.QuickJumpTab(2) // 🎬 Kho Phim
            KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_F3 ->
                return RemoteKeyIntent.OpenDefaultYouTube // ▶️ App YouTube mặc định
            KeyEvent.KEYCODE_PROG_BLUE, KeyEvent.KEYCODE_F4 ->
                return RemoteKeyIntent.OpenTimers // ⏰ Hẹn giờ bật / tắt
        }

        // 5. Phím số 0–9 bấm chọn kênh trực tiếp như Tivi SHARP
        val digit = when (code) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> 0
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> 1
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> 2
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> 3
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> 4
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> 5
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> 6
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> 7
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> 8
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> 9
            else -> -1
        }
        if (digit in 0..9) return RemoteKeyIntent.ChannelDigit(digit)

        return null
    }
}

/**
 * Viền Focus Neon 3dp chuẩn NVIDIA SHIELD / Google TV 10-Foot:
 * Chỉ sáng rực rõ nét khi đang điều khiển bằng Remote Bluetooth / D-Pad để giao diện cảm ứng thường vẫn thanh thoát.
 */
fun Modifier.tvRemoteFocusRing(
    isFocused: Boolean,
    shape: Shape = RoundedCornerShape(14.dp)
): Modifier = if (isFocused) {
    this
        .scale(1.025f)
        .border(3.dp, Color(0xFF00E5FF), shape)
} else {
    this
}
// [/VERIFIED-GOLDEN]
