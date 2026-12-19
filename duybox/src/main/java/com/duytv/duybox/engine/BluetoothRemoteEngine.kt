package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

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

    private val _connectedRemotesFlow = MutableStateFlow<List<String>>(emptyList())
    val connectedRemotesFlow: StateFlow<List<String>> = _connectedRemotesFlow.asStateFlow()

    private val _cursorFlow = MutableStateFlow(TvCursorState())
    val cursorFlow: StateFlow<TvCursorState> = _cursorFlow.asStateFlow()

    @Volatile private var listenerRegistered = false
    @Volatile private var okDownTimestampMs = 0L
    @Volatile private var okLongPressConsumed = false
    @Volatile private var lastVolumeDispatchMs = 0L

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
            "gpio-keys", "qpnp_pon", "pmic", "headset", "jack", "sec_touchscreen",
            "fts_ts", "synaptics", "goodix", "NVTCapacitive", "hall", "grip", "fingerprint", "uinput-fpc"
        )
        if (internalNoise.any { nameLower.contains(it.lowercase(Locale.ROOT)) }) return false

        val src = dev.sources
        val hasDpad = (src and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD
        val hasGamepad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        val hasKeyboard = (src and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
        val isExternalFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) dev.isExternal else true

        val looksLikeBtRemoteName = listOf("remote", "ble", "bluetooth", "shield", "aquos", "sharp", "tv", "air mouse", "g10", "g20", "hid", "gamepad", "controller")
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

        // 1. Phím Âm lượng & Mute (throttle 100ms khi giữ lì phím để không làm nghẽn socket CastV2 :8009)
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!interceptVolumeKeys) return null
            if (event.action == KeyEvent.ACTION_DOWN && nowMs - lastVolumeDispatchMs >= 100L) {
                lastVolumeDispatchMs = nowMs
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

        // 2. Phím OK / ENTER: Nhấn ngắn = Chọn / Chốt kênh; Nhấn giữ >= 520ms = Mở Mic gọi "Lâm ơi" (chuẩn Remote Bluetooth không có nút Mic riêng)
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        okDownTimestampMs = nowMs
                        okLongPressConsumed = false
                    } else if (!okLongPressConsumed && (event.isLongPress || nowMs - okDownTimestampMs >= 520L)) {
                        okLongPressConsumed = true
                        return RemoteKeyIntent.VoiceTrigger
                    }
                    return RemoteKeyIntent.MediaCommand("")
                }
                KeyEvent.ACTION_UP -> {
                    val wasLong = okLongPressConsumed
                    okLongPressConsumed = false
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
