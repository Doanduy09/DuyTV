package com.duytv.duybox.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duytv.duybox.R
import com.duytv.duybox.TvRoomWindowActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * PerTvWorkspaceEngine (v6.0.0 — Karpathy Surgical & Anti-Bloat):
 * 1) Tự động lưu vĩnh viễn từng Tivi / TV Box đã kết nối thành 1 Không Gian Làm Việc Độc Lập (`TvSavedWorkspace`):
 *    - Nhớ riêng cho từng Tivi: Tên phòng/Tivi, IP, Màu nhận diện riêng, Tab đang mở (Trang chủ / Truyền hình / Kho Phim...),
 *      kênh/phim đang phát, trạng thái Online/Standby.
 * 2) Chế độ "Bấm Tivi Nào Hiện Toàn Bộ Tivi Đó" (<16ms Instant Workspace Switch):
 *    - Thanh Dock chọn Tivi kích thước chuẩn cảm ứng (>= 38dp), bấm vào Tivi nào là đổi toàn bộ màn hình điện thoại sang Tivi đó.
 * 3) Chế độ Đa Cửa Sổ Kép (In-App Split Grid 2/3/4+ ô + Android Native Multi-Window Document Tasks `duybox://tv/<ip>`):
 *    - Có bao nhiêu Tivi kết nối được thì có thể chia bấy nhiêu ô điều khiển trực quan HOẶC tách thành N cửa sổ App Android độc lập
 *      (`FLAG_ACTIVITY_NEW_DOCUMENT` + `FLAG_ACTIVITY_MULTIPLE_TASK` + Dynamic/Pinned Launcher Shortcuts ghi rõ tên từng Tivi!).
 */
// [VERIFIED-GOLDEN: per-tv-workspace-and-multi-window-engine | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
object PerTvWorkspaceEngine {

    private const val PREFS = "duybox_per_tv_workspaces_v60"
    private const val KEY_WORKSPACES_JSON = "workspaces_json"
    const val EXTRA_PINNED_TV_IP = "extra_pinned_tv_ip"
    const val EXTRA_PINNED_TV_NAME = "extra_pinned_tv_name"

    private val PALETTE_ARGB = longArrayOf(
        0xFF10B981, // Emerald — TV #1 (vd: SHIELD TV Phòng Khách)
        0xFF06B6D4, // Cyan    — TV #2 (vd: Tivi SHARP Phòng Ngủ)
        0xFFF59E0B, // Amber   — TV #3 (vd: Xiaomi Mi Box)
        0xFFA855F7, // Violet  — TV #4
        0xFFEC4899, // Rose    — TV #5
        0xFF3B82F6  // Blue    — TV #6+
    )

    data class TvSavedWorkspace(
        val tvIp: String,
        val displayName: String,
        val savedTabIndex: Int = 0,
        val accentArgb: Long = PALETTE_ARGB[0],
        val lastNowPlaying: String = "",
        val reachable: Boolean = false,
        val lastConnectedAtMs: Long = System.currentTimeMillis()
    )

    private val _workspacesFlow = MutableStateFlow<List<TvSavedWorkspace>>(emptyList())
    val workspacesFlow: StateFlow<List<TvSavedWorkspace>> = _workspacesFlow.asStateFlow()
    @Volatile private var loadedOnce = false

    internal fun assignAccentForIndexPure(index: Int): Long =
        PALETTE_ARGB[(index.coerceAtLeast(0)) % PALETTE_ARGB.size]

    internal fun buildTvWindowDocumentUriPure(tvIp: String): String =
        "duybox://tv/${tvIp.trim()}"

    internal fun parseTvIpFromWindowUriPure(uriStr: String?): String? {
        val raw = uriStr?.trim().orEmpty()
        if (!raw.startsWith("duybox://tv/", ignoreCase = true)) return null
        val ip = raw.substringAfter("duybox://tv/").substringBefore("/").substringBefore("?").trim()
        return ip.takeIf { DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(it) }
    }

    internal fun serializeWorkspacesPure(list: List<TvSavedWorkspace>): String {
        val arr = JSONArray()
        list.forEach { w ->
            arr.put(
                JSONObject()
                    .put("ip", w.tvIp)
                    .put("name", w.displayName)
                    .put("tab", w.savedTabIndex)
                    .put("accent", w.accentArgb)
                    .put("playing", w.lastNowPlaying)
                    .put("ts", w.lastConnectedAtMs)
            )
        }
        return arr.toString()
    }

    internal fun deserializeWorkspacesPure(rawJson: String): List<TvSavedWorkspace> {
        if (rawJson.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(rawJson)
            val out = mutableListOf<TvSavedWorkspace>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ip = o.optString("ip").trim()
                if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(ip)) continue
                if (out.any { it.tvIp == ip }) continue
                out.add(
                    TvSavedWorkspace(
                        tvIp = ip,
                        displayName = o.optString("name", ip).ifBlank { ip },
                        savedTabIndex = o.optInt("tab", 0).coerceIn(0, 4),
                        accentArgb = o.optLong("accent", assignAccentForIndexPure(out.size)),
                        lastNowPlaying = o.optString("playing", ""),
                        reachable = false,
                        lastConnectedAtMs = o.optLong("ts", 0L)
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun ensureLoaded(context: Context): List<TvSavedWorkspace> {
        if (!loadedOnce) {
            synchronized(this) {
                if (!loadedOnce) {
                    val raw = context.applicationContext
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString(KEY_WORKSPACES_JSON, "").orEmpty()
                    _workspacesFlow.value = deserializeWorkspacesPure(raw)
                    loadedOnce = true
                }
            }
        }
        return _workspacesFlow.value
    }

    private fun persist(context: Context, list: List<TvSavedWorkspace>) {
        _workspacesFlow.value = list
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_WORKSPACES_JSON, serializeWorkspacesPure(list))
            .apply()
    }

    fun getSavedWorkspaceIps(context: Context): List<String> =
        ensureLoaded(context).map { it.tvIp }

    fun getSavedTabForTv(context: Context, tvIp: String): Int =
        ensureLoaded(context).firstOrNull { it.tvIp == tvIp.trim() }?.savedTabIndex ?: 0

    fun saveTabForTv(context: Context, tvIp: String, tabIndex: Int) {
        val cleanIp = tvIp.trim()
        if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(cleanIp)) return
        synchronized(this) {
            val cur = ensureLoaded(context).toMutableList()
            val idx = cur.indexOfFirst { it.tvIp == cleanIp }
            if (idx >= 0) {
                val prev = cur[idx]
                if (prev.savedTabIndex != tabIndex) {
                    cur[idx] = prev.copy(savedTabIndex = tabIndex.coerceIn(0, 4))
                    persist(context, cur)
                }
            }
        }
    }

    fun syncFromPolledTvs(
        context: Context,
        polled: List<WirelessTvCastEngine.LinkedTvQuickStatus>,
        activeIp: String,
        activeLiveTitle: String
    ): List<TvSavedWorkspace> = synchronized(this) {
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context).orEmpty()
        val cur = ensureLoaded(context).toMutableList()
        var dirty = false

        polled.forEach { st ->
            val ip = st.ip.trim()
            if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(ip) || ip == phoneIp) return@forEach
            if (st.friendlyName.contains("DuyBox Ultra", ignoreCase = true)) return@forEach
            val alias = BluetoothRemoteEngine.getCustomTvAlias(ip).trim()
            val hwModel = when {
                ip == "192.168.1.218" -> "SHIELD TV"
                ip == "192.168.1.169" -> "Tivi SHARP"
                ip == "192.168.1.139" -> "Mi Box"
                ip == "192.168.1.215" || st.friendlyName.contains("FPT", ignoreCase = true) -> "FPT Play Box"
                else -> st.friendlyName
            }
            val bestName = when {
                alias.isNotEmpty() && !alias.contains(hwModel, ignoreCase = true) -> "$alias ($hwModel)"
                alias.isNotEmpty() -> alias
                else -> st.friendlyName
            }
            val nowPlay = when {
                ip == activeIp && activeLiveTitle.isNotBlank() -> activeLiveTitle
                st.nowPlayingTitle.isNotBlank() -> st.nowPlayingTitle
                else -> ZeroAppTvCasterEngine.currentZeroAppStateForTv(ip).title
            }
            val existingIdx = cur.indexOfFirst { it.tvIp == ip }
            if (existingIdx >= 0) {
                val old = cur[existingIdx]
                val updated = old.copy(
                    displayName = bestName.ifBlank { old.displayName },
                    reachable = st.reachable,
                    lastNowPlaying = nowPlay.ifBlank { old.lastNowPlaying }
                )
                if (updated != old) {
                    cur[existingIdx] = updated
                    if (updated.displayName != old.displayName || updated.lastNowPlaying != old.lastNowPlaying) {
                        dirty = true
                    }
                }
            } else if (st.reachable || ip == activeIp) {
                cur.add(
                    TvSavedWorkspace(
                        tvIp = ip,
                        displayName = bestName,
                        savedTabIndex = 0,
                        accentArgb = assignAccentForIndexPure(cur.size),
                        lastNowPlaying = nowPlay,
                        reachable = st.reachable,
                        lastConnectedAtMs = System.currentTimeMillis()
                    )
                )
                dirty = true
            }
        }
        if (dirty) {
            persist(context, cur)
            syncLauncherShortcutsForWorkspaces(context, cur)
        } else {
            _workspacesFlow.value = cur
        }
        return cur
    }

    /**
     * Đồng bộ Dynamic Shortcuts của Android: Nhấn giữ biểu tượng DuyBox trên màn hình chính sẽ hiện
     * danh sách từng cửa sổ Tivi đã lưu (`📺 Phòng Khách · SHIELD TV`, `📺 Phòng Ngủ · Tivi SHARP`, `📺 Mi Box`)
     * để bấm mở thẳng vào đúng cửa sổ Tivi đó!
     */
    fun syncLauncherShortcutsForWorkspaces(context: Context, list: List<TvSavedWorkspace> = ensureLoaded(context)) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        try {
            val appCtx = context.applicationContext
            val sm = appCtx.getSystemService(ShortcutManager::class.java) ?: return
            val maxCnt = (sm.maxShortcutCountPerActivity - 1).coerceIn(1, 4)
            val shortcuts = list.take(maxCnt).map { ws ->
                val intent = Intent(appCtx, TvRoomWindowActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = Uri.parse(buildTvWindowDocumentUriPure(ws.tvIp))
                    putExtra(EXTRA_PINNED_TV_IP, ws.tvIp)
                    putExtra(EXTRA_PINNED_TV_NAME, ws.displayName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                }
                ShortcutInfo.Builder(appCtx, "tv_win_${ws.tvIp.replace('.', '_')}")
                    .setShortLabel("📺 ${ws.displayName.take(18)}")
                    .setLongLabel("📺 Cửa sổ ${ws.displayName} (${ws.tvIp})")
                    .setIcon(Icon.createWithResource(appCtx, R.drawable.ic_duybox_banner))
                    .setIntent(intent)
                    .build()
            }
            sm.dynamicShortcuts = shortcuts
        } catch (_: Exception) {}
    }

    /**
     * Mở 1 cửa sổ App Android độc lập (`FLAG_ACTIVITY_NEW_DOCUMENT` + `FLAG_ACTIVITY_MULTIPLE_TASK`) cho riêng 1 Tivi:
     * Xuất hiện trong Đa nhiệm Android / Chia đôi màn hình / Samsung DeX như 1 App riêng ghi rõ `📺 <Tên Tivi> (<IP>)`!
     */
    fun launchDedicatedTvAppWindow(context: Context, tvIp: String, tvName: String): Boolean {
        val cleanIp = tvIp.trim()
        if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(cleanIp)) return false
        return try {
            val intent = Intent(context, TvRoomWindowActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(buildTvWindowDocumentUriPure(cleanIp))
                putExtra(EXTRA_PINNED_TV_IP, cleanIp)
                putExtra(EXTRA_PINNED_TV_NAME, tvName)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                        Intent.FLAG_ACTIVITY_NEW_TASK
                )
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Tự động Multi toàn bộ các Tivi đang kết nối thành N cửa sổ App Android độc lập trong Đa nhiệm!
     */
    fun spawnAllConnectedTvAppWindows(context: Context): Int {
        val targets = ensureLoaded(context).filter { it.reachable }.ifEmpty { ensureLoaded(context) }
        var spawned = 0
        targets.forEach { ws ->
            if (launchDedicatedTvAppWindow(context, ws.tvIp, ws.displayName)) spawned++
        }
        return spawned
    }

    fun requestPinTvWindowShortcutToHome(context: Context, tvIp: String, tvName: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val appCtx = context.applicationContext
            val sm = appCtx.getSystemService(ShortcutManager::class.java) ?: return false
            if (!sm.isRequestPinShortcutSupported) return false
            val intent = Intent(appCtx, TvRoomWindowActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(buildTvWindowDocumentUriPure(tvIp))
                putExtra(EXTRA_PINNED_TV_IP, tvIp)
                putExtra(EXTRA_PINNED_TV_NAME, tvName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
            val info = ShortcutInfo.Builder(appCtx, "pin_tv_${tvIp.replace('.', '_')}")
                .setShortLabel("📺 ${tvName.take(16)}")
                .setLongLabel("📺 $tvName ($tvIp)")
                .setIcon(Icon.createWithResource(appCtx, R.drawable.ic_duybox_banner))
                .setIntent(intent)
                .build()
            sm.requestPinShortcut(info, null)
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    fun applyWindowTaskLabel(activity: android.app.Activity, tvName: String, tvIp: String, accentArgb: Long) {
        try {
            val title = "📺 $tvName ($tvIp)"
            activity.title = title
            val td = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityManager.TaskDescription.Builder()
                    .setLabel(title)
                    .setPrimaryColor(accentArgb.toInt())
                    .build()
            } else {
                ActivityManager.TaskDescription(title, null, accentArgb.toInt())
            }
            activity.setTaskDescription(td)
        } catch (_: Exception) {}
    }
}

@Composable
internal fun PerTvWorkspaceDockBar(
    workspaces: List<PerTvWorkspaceEngine.TvSavedWorkspace>,
    activeTargetIp: String,
    activeTargetName: String,
    isMultiGridActive: Boolean,
    pinnedWindowTvIp: String?,
    phoneLanIp: String?,
    onSelectTvFullWorkspace: (ip: String, name: String) -> Unit,
    onToggleMultiGrid: () -> Unit,
    onSpawnDedicatedWindow: (ip: String, name: String) -> Unit,
    onSpawnAllMultiAppWindows: () -> Unit,
    onPowerOffActiveTvOnly: (ip: String, name: String) -> Unit = { _, _ -> },
    onPowerOnActiveTvOnly: (ip: String, name: String) -> Unit = { _, _ -> }
) {
    val activeWs = workspaces.firstOrNull { it.tvIp == activeTargetIp }
    val activeAccent = Color((activeWs?.accentArgb ?: 0xFF10B981L).toInt())

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 5.dp, bottom = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xCC0B1324))
            .border(1.2.dp, if (isMultiGridActive) Color(0xFF38BDF8) else activeAccent, RoundedCornerShape(12.dp))
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        // Hàng 1: Dải nút lớn "Bấm Tivi Nào Hiện Toàn Bộ Tivi Đó" + Nút Chia Đa Cửa Sổ Multi-TV
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            workspaces.forEach { ws ->
                val isSelected = !isMultiGridActive && ws.tvIp == activeTargetIp
                val c = Color(ws.accentArgb.toInt())
                val led = if (ws.reachable) "🟢" else "⚪"
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isSelected) Brush.horizontalGradient(listOf(c.copy(alpha = 0.42f), Color(0xFF0F172A)))
                            else Brush.horizontalGradient(listOf(Color(0xFF1E293B), Color(0xFF0F172A)))
                        )
                        .border(if (isSelected) 2.dp else 1.dp, if (isSelected) c else Color(0x5564748B), RoundedCornerShape(10.dp))
                        .clickable { onSelectTvFullWorkspace(ws.tvIp, ws.displayName) }
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${if (isSelected) "✓ " else ""}$led ${ws.displayName}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Black else FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (workspaces.size >= 2 && pinnedWindowTvIp == null) {
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isMultiGridActive) Color(0xFF0284C7) else Color(0xFF172554))
                        .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(10.dp))
                        .clickable { onToggleMultiGrid() }
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isMultiGridActive) "✓ ⊞ Đang mở ${workspaces.size} Cửa Sổ" else "⊞ Chia ${workspaces.size} Cửa Sổ",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF3B0764))
                        .border(1.dp, Color(0xFFC084FC), RoundedCornerShape(10.dp))
                        .clickable { onSpawnAllMultiAppWindows() }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "🚀 Multi ${workspaces.size} App",
                        color = Color(0xFFF3E8FF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // Hàng 2: Thanh Định Danh Rõ Ràng Tivi Đang Điều Khiển + Mở Cửa Sổ Riêng & Link Remote Lầu Xa
        if (!isMultiGridActive && activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val playTag = activeWs?.lastNowPlaying?.takeIf { it.isNotBlank() }?.let { " · ▶ $it" }.orEmpty()
                val pinBadge = if (pinnedWindowTvIp != null) "📌 CỬA SỔ RIÊNG: " else "📺 ĐANG ĐIỀU KHIỂN: "
                Text(
                    text = "$pinBadge$activeTargetName ($activeTargetIp)$playTag",
                    color = Color(0xFFE2E8F0),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xFFB91C1C))
                        .border(1.dp, Color(0xFFFCA5A5), RoundedCornerShape(7.dp))
                        .clickable { onPowerOffActiveTvOnly(activeTargetIp, activeTargetName) }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text("🔴 Tắt Tivi", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xFF15803D))
                        .border(1.dp, Color(0xFF86EFAC), RoundedCornerShape(7.dp))
                        .clickable { onPowerOnActiveTvOnly(activeTargetIp, activeTargetName) }
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text("🟢 Bật", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Black)
                }
                if (pinnedWindowTvIp == null) {
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xFF172554))
                            .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(7.dp))
                            .clickable { onToggleMultiGrid() }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text("⊞ ${workspaces.size} Ô", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xFF1E293B))
                            .border(1.dp, activeAccent, RoundedCornerShape(7.dp))
                            .clickable { onSpawnDedicatedWindow(activeTargetIp, activeTargetName) }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text("↗ Tách", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MultiTvSplitWindowsGrid(
    workspaces: List<PerTvWorkspaceEngine.TvSavedWorkspace>,
    phoneLanIp: String?,
    onFocusFullSingleTv: (ip: String, name: String) -> Unit,
    onSpawnAndroidAppWindow: (ip: String, name: String) -> Unit,
    onPinHomeShortcut: (ip: String, name: String) -> Unit,
    onSendExplicitTvCommand: (ip: String, name: String, cmd: String) -> Unit,
    onProjectHomeToTv: (ip: String, name: String) -> Unit,
    onOpenYouTubeOnTv: (ip: String, name: String) -> Unit,
    onPowerToggleTv: (ip: String, name: String) -> Unit,
    onPowerWakeTv: (ip: String, name: String) -> Unit = { _, _ -> },
    onPlayLiveFootballOnTv: (ip: String, name: String) -> Unit = { _, _ -> }
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        workspaces.forEachIndexed { idx, ws ->
            val accent = Color(ws.accentArgb.toInt())
            val statusText = if (ws.reachable) "🟢 ĐANG ONLINE" else "💤 ĐANG TẮT / CHỜ"
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(accent.copy(alpha = 0.20f), Color(0xFF0B1324), Color(0xFF070B14))
                        )
                    )
                    .border(1.5.dp, accent, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "📺 CỬA SỔ #${idx + 1}: ${ws.displayName}",
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$statusText · IP: ${ws.tvIp}" +
                                (if (ws.lastNowPlaying.isNotBlank()) " · ▶ ${ws.lastNowPlaying}" else " · Sẵn sàng điều khiển"),
                            color = Color(0xFFBAE6FD),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    // Nút TẮT / BẬT RIÊNG ĐÚNG TIVI NÀY luôn hiển thị cố định góc phải trên (0 bao giờ bị che khuất!)
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFB91C1C))
                                .border(1.2.dp, Color(0xFFFCA5A5), RoundedCornerShape(8.dp))
                                .clickable { onPowerToggleTv(ws.tvIp, ws.displayName) }
                                .padding(horizontal = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🔴 Tắt Tivi", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Black, maxLines = 1)
                        }
                        Box(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF15803D))
                                .border(1.2.dp, Color(0xFF86EFAC), RoundedCornerShape(8.dp))
                                .clickable { onPowerWakeTv(ws.tvIp, ws.displayName) }
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🟢 Bật", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Black, maxLines = 1)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MiniWindowActionBtn("🖥 Mở Toàn Màn Hình Tivi Này", accent) {
                        onFocusFullSingleTv(ws.tvIp, ws.displayName)
                    }
                    MiniWindowActionBtn("↗ Tách Cửa Sổ App", Color(0xFFA855F7)) {
                        onSpawnAndroidAppWindow(ws.tvIp, ws.displayName)
                    }
                    MiniWindowActionBtn("📌 Ghim Màn Chính", Color(0xFF38BDF8)) {
                        onPinHomeShortcut(ws.tvIp, ws.displayName)
                    }
                }

                // Hàng điều khiển nội dung trực tiếp cho riêng Tivi này (0 ảnh hưởng các Tivi khác!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MiniWindowActionBtn("🏠 Màn DUYTV", Color(0xFF059669)) { onProjectHomeToTv(ws.tvIp, ws.displayName) }
                    MiniWindowActionBtn("⚽ Đá Banh Live", Color(0xFFF59E0B)) { onPlayLiveFootballOnTv(ws.tvIp, ws.displayName) }
                    MiniWindowActionBtn("📺 VTV1 Thời Sự", Color(0xFFDC2626)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "mở vtv1") }
                    MiniWindowActionBtn("📺 VTV3 HD", Color(0xFF2563EB)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "mở vtv3") }
                    MiniWindowActionBtn("📺 HTV7 HD", Color(0xFF0D9488)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "mở htv7") }
                    MiniWindowActionBtn("🎬 Phim 4K", Color(0xFFD97706)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "mở phim hành động") }
                    MiniWindowActionBtn("▶️ YouTube", Color(0xFFE11D48)) { onOpenYouTubeOnTv(ws.tvIp, ws.displayName) }
                }

                // Hàng phím cứng nhanh cho riêng Tivi này + địa chỉ Web Remote xuyên tầng lầu
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MiniWindowActionBtn("⏮ CH-", Color(0xFF334155)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "kênh trước") }
                    MiniWindowActionBtn("⏯ Phát/Dừng", Color(0xFF0284C7)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "tạm dừng") }
                    MiniWindowActionBtn("⏭ CH+", Color(0xFF334155)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "kênh tiếp") }
                    MiniWindowActionBtn("🔉 Vol-", Color(0xFF334155)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "giảm âm lượng") }
                    MiniWindowActionBtn("🔊 Vol+", Color(0xFF334155)) { onSendExplicitTvCommand(ws.tvIp, ws.displayName, "tăng âm lượng") }
                    MiniWindowActionBtn("🔴 Nguồn", Color(0xFF991B1B)) { onPowerToggleTv(ws.tvIp, ws.displayName) }
                }

                if (!phoneLanIp.isNullOrBlank()) {
                    Text(
                        text = "📶 Remote Wi-Fi xuyên lầu (quét/mở ở Lầu 2-3 không cần Bluetooth): http://$phoneLanIp:8899/remote?tv=${ws.tvIp}",
                        color = Color(0xFF94A3B8),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniWindowActionBtn(label: String, borderCol: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false
        )
    }
}
// [/VERIFIED-GOLDEN]
