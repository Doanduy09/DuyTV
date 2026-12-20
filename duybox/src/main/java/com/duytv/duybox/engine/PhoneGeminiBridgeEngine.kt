package com.duytv.duybox.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Cầu Nối Hợp Tác Trí Tuệ AI & Google Gemini Trên Điện Thoại (PhoneGeminiBridgeEngine v4.2.0):
 * 1) Phát hiện & liên kết trực tiếp với ứng dụng Google Gemini cài sẵn trên mọi điện thoại Android
 *    (`com.google.android.apps.bard`), Lớp phủ Gemini Live nổi (`com.samsung.android.intent.action.AI_ASSIST` /
 *    `GeminiGatewayActivity` / `RobinEntryPointActivity` / `ProcessTextGatewayActivity`), AICore Gemini Nano,
 *    và các trợ lý AI khác trên máy — hoạt động 100% NGAY LẬP TỨC mà không bắt buộc nhập API Key!
 * 2) Chống xung đột Micro bán song công (Half-Duplex): tự nhả `AudioRecord` / `SpeechRecognizer` & dừng TTS
 *    trước 150ms khi gọi Gemini Live nổi để Gemini bắt giọng nói mượt 100%.
 * 3) Cầu nối ngược `Google Gemini App -> Chia sẻ (Share) -> 📺 Chiếu lên Tivi (DuyBox)`: tự bóc tách tên phim,
 *    kênh truyền hình hoặc chủ đề YouTube từ câu trả lời của Gemini để mở 1 chạm lên Tivi.
 * 4) Bộ não Gemini 2.5 Flash / LAN Gemini Pool tích hợp sẵn (tương thích schema đa hành động của DuyTV)
 *    khi người dùng dán khóa Gemini miễn phí hoặc địa chỉ LAN AI Pool.
 */
// [VERIFIED-GOLDEN: phone-gemini-copilot-bridge-v420 | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
object PhoneGeminiBridgeEngine {
    private const val TAG = "PhoneGeminiBridge"
    private const val PREFS = "duybox_gemini_ai_prefs"
    private const val KEY_GEMINI_API_KEY = "gemini_direct_api_key"
    private const val KEY_LAN_AI_URL = "lan_ai_pool_url"
    private const val KEY_LAN_AI_MODEL = "lan_ai_model_name"
    private const val LOCAL_OLLAMA_CHAT_URL = "http://127.0.0.1:11434/v1/chat/completions"
    private const val MEMORY_TTL_MS = 180_000L
    private const val MAX_HISTORY_TURNS = 5

    const val PKG_GOOGLE_GEMINI = "com.google.android.apps.bard"
    const val PKG_GOOGLE_APP = "com.google.android.googlequicksearchbox"
    const val PKG_AICORE_NANO = "com.google.android.aicore"
    const val ACTION_SAMSUNG_AI_ASSIST = "com.samsung.android.intent.action.AI_ASSIST"
    private const val CLS_ROBIN_ENTRYPOINT =
        "com.google.android.apps.search.assistant.surfaces.voice.robin.launcher.RobinEntryPointActivity"
    private const val CLS_ROBIN_PROCESS_TEXT =
        "com.google.android.apps.search.assistant.surfaces.voice.robin.launcher.ProcessTextGatewayActivity"

    data class PhoneAiCapabilities(
        val hasGeminiApp: Boolean,
        val hasFloatingGeminiAssist: Boolean,
        val hasRobinProcessText: Boolean,
        val hasAiCoreNano: Boolean,
        val hasDirectOrLanBrain: Boolean,
        val companionAiLabels: List<String>
    ) {
        fun summaryBadge(): String = buildList {
            if (hasFloatingGeminiAssist) add("✨ Gemini Live Nổi")
            else if (hasGeminiApp) add("✨ Google Gemini App")
            if (hasDirectOrLanBrain) add("🧠 Gemini 2.5 Brain")
            if (hasAiCoreNano) add("⚡ Gemini Nano")
            if (isEmpty()) add("⚡ DuyAI Ngữ Cảnh")
        }.joinToString(" · ")
    }

    enum class SuggestionKind { TV_CHANNEL, MOVIE, YOUTUBE_SEARCH }

    data class GeminiCastSuggestion(
        val kind: SuggestionKind,
        val title: String,
        val commandOrQuery: String
    )

    data class GeminiSubAction(
        val action: String,
        val query: String = "",
        val target: String = ""
    )

    data class GeminiBrainDecision(
        val action: String,
        val query: String = "",
        val target: String = "",
        val ttsReply: String = "",
        val subActions: List<GeminiSubAction> = emptyList()
    )

    data class CognitiveConciergeOutcome(
        val card: DuyBoxTvPresentationEngine.TvAiConciergeCard,
        val spokenReply: String,
        val uiBanner: String
    )

    private val aiHttpClient = OkHttpClient.Builder()
        .dns(ZeroAppTvCasterEngine.smartPublicDns)
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(6500, TimeUnit.MILLISECONDS)
        .callTimeout(7500, TimeUnit.MILLISECONDS)
        .build()

    private val fastLocalAiProbeClient = OkHttpClient.Builder()
        .connectTimeout(420, TimeUnit.MILLISECONDS)
        .readTimeout(750, TimeUnit.MILLISECONDS)
        .callTimeout(1100, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var cachedLocalOllamaModel: String = ""
    @Volatile private var cachedLocalOllamaCheckedMs: Long = 0L

    private val historyLock = Any()
    private val conversationHistory = ArrayDeque<Pair<String, String>>()
    @Volatile private var lastTurnMs: Long = 0L

    private val _pendingGeminiSuggestions = MutableStateFlow<List<GeminiCastSuggestion>>(emptyList())
    val pendingGeminiSuggestions: StateFlow<List<GeminiCastSuggestion>> = _pendingGeminiSuggestions.asStateFlow()

    fun publishSharedSuggestions(items: List<GeminiCastSuggestion>) {
        _pendingGeminiSuggestions.value = items
    }

    fun clearSharedSuggestions() {
        _pendingGeminiSuggestions.value = emptyList()
    }

    fun getGeminiApiKey(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()

    fun getLanAiUrl(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAN_AI_URL, "").orEmpty().trim()

    fun getLanAiModel(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAN_AI_MODEL, "").orEmpty().trim()

    fun hasDirectOrLanBrainConfigured(context: Context): Boolean =
        getGeminiApiKey(context).isNotEmpty() || getLanAiUrl(context).isNotEmpty() || cachedLocalOllamaModel.isNotEmpty()

    fun saveAiBrainConfig(context: Context, lanUrlRaw: String, apiKeyRaw: String, modelRaw: String = "") {
        val cleanLan = normalizeLanAiUrl(lanUrlRaw)
        val cleanKey = apiKeyRaw.trim()
        val cleanModel = modelRaw.trim()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAN_AI_URL, cleanLan)
            .putString(KEY_GEMINI_API_KEY, cleanKey)
            .apply {
                if (cleanModel.isNotEmpty()) putString(KEY_LAN_AI_MODEL, cleanModel)
            }
            .apply()
    }

    /**
     * Tự động phát hiện mô hình AI cục bộ cài thêm trên điện thoại (Termux Ollama / llama-server `127.0.0.1:11434`)
     * hoặc trên máy tính/Router cùng mạng LAN (`:11434` / `:8100`).
     */
    internal fun parseOllamaTagsFirstModel(tagsJson: String): String {
        if (tagsJson.isBlank()) return ""
        return try {
            val arr = JSONObject(tagsJson).optJSONArray("models") ?: return ""
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)?.optString("name").orEmpty().trim()
                if (name.isNotEmpty()) return name
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun probeOllamaFirstModelAtBase(chatUrlOrBase: String): String {
        val base = chatUrlOrBase.trim()
            .substringBefore("/v1/chat/completions")
            .substringBefore("/api/chat")
            .trimEnd('/')
        if (!base.startsWith("http://", true) && !base.startsWith("https://", true)) return ""
        return try {
            val req = Request.Builder().url("$base/api/tags").get().build()
            fastLocalAiProbeClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) ""
                else parseOllamaTagsFirstModel(res.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun autoProbeAndConfigureLocalOrLanAi(context: Context): String = withContext(Dispatchers.IO) {
        val localModel = probeOllamaFirstModelAtBase("http://127.0.0.1:11434")
        if (localModel.isNotEmpty()) {
            cachedLocalOllamaModel = localModel
            cachedLocalOllamaCheckedMs = System.currentTimeMillis()
            saveAiBrainConfig(context, LOCAL_OLLAMA_CHAT_URL, getGeminiApiKey(context), localModel)
            return@withContext "⚡ Đã kết nối AI cục bộ ngay trên điện thoại (Ollama: $localModel @ 127.0.0.1:11434)!"
        }
        val configuredLan = getLanAiUrl(context)
        if (configuredLan.isNotEmpty()) {
            val lanModel = probeOllamaFirstModelAtBase(configuredLan)
            if (lanModel.isNotEmpty()) {
                saveAiBrainConfig(context, configuredLan, getGeminiApiKey(context), lanModel)
                return@withContext "⚡ Đã kết nối AI nội bộ LAN ($lanModel @ $configuredLan)!"
            }
        }
        val caps = detectInstalledPhoneAi(context)
        "✨ Máy đã sẵn sàng ${caps.companionAiLabels.joinToString(", ").ifBlank { "DuyAI Ngữ Cảnh" }}! (Có thể cài thêm Termux Ollama 127.0.0.1:11434 hoặc nhập LAN AI URL)."
    }

    fun normalizeLanAiUrl(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        var url = if (!t.startsWith("http://", true) && !t.startsWith("https://", true)) {
            "http://$t"
        } else {
            t
        }
        if (!url.contains("/v1/chat/completions", ignoreCase = true)) {
            url = url.trimEnd('/') + "/v1/chat/completions"
        }
        return url
    }

    fun detectInstalledPhoneAi(context: Context): PhoneAiCapabilities {
        val pm = context.applicationContext.packageManager
        fun hasPkg(pkg: String): Boolean = try {
            pm.getPackageInfo(pkg, 0) != null
        } catch (_: Exception) {
            false
        }
        val hasGemini = hasPkg(PKG_GOOGLE_GEMINI)
        val hasAiCore = hasPkg(PKG_AICORE_NANO)
        val hasFloating = try {
            Intent(ACTION_SAMSUNG_AI_ASSIST).resolveActivity(pm) != null ||
                Intent(Intent.ACTION_MAIN).setComponent(ComponentName(PKG_GOOGLE_APP, CLS_ROBIN_ENTRYPOINT)).resolveActivity(pm) != null
        } catch (_: Exception) {
            false
        }
        val hasProcessText = try {
            Intent(Intent.ACTION_PROCESS_TEXT).apply {
                type = "text/plain"
                component = ComponentName(PKG_GOOGLE_APP, CLS_ROBIN_PROCESS_TEXT)
            }.resolveActivity(pm) != null
        } catch (_: Exception) {
            false
        }
        val companions = buildList {
            if (hasGemini) add("Google Gemini")
            if (hasFloating) add("Gemini Live Overlay")
            if (hasAiCore) add("Gemini Nano (AICore)")
            if (hasPkg("com.google.android.as")) add("Android System Intelligence NLU")
            if (hasPkg("com.samsung.android.scs")) add("Samsung Core Galaxy AI")
            if (hasPkg("com.samsung.android.bixby.agent")) add("Galaxy AI / Bixby")
            if (hasPkg("com.samsung.android.app.routines")) add("Modes & Routines")
            if (hasPkg("com.openai.chatgpt")) add("ChatGPT")
            if (hasPkg("ai.perplexity.app.android")) add("Perplexity")
            if (hasPkg("com.microsoft.copilot")) add("Copilot")
            if (hasPkg("com.termux")) add("Termux Local AI")
            if (cachedLocalOllamaModel.isNotEmpty()) add("Ollama ($cachedLocalOllamaModel)")
        }
        return PhoneAiCapabilities(
            hasGeminiApp = hasGemini,
            hasFloatingGeminiAssist = hasFloating,
            hasRobinProcessText = hasProcessText,
            hasAiCoreNano = hasAiCore,
            hasDirectOrLanBrain = hasDirectOrLanBrainConfigured(context),
            companionAiLabels = companions
        )
    }

    /**
     * Bật Lớp Phủ Google Gemini Live Nổi ngay trên màn hình điện thoại:
     * Tự động nhả Micro của DuyBox trước 150ms để Gemini Live thu âm mượt 100% không xung đột!
     */
    suspend fun launchFloatingPhoneGeminiLive(context: Context): Pair<Boolean, String> {
        VoiceAntiNoiseBridge.prepareForExternalPhoneAiHandoff()
        delay(150L)
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager

        val candidates = listOf(
            Intent(ACTION_SAMSUNG_AI_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to
                "✨ Đã bật Google Gemini Live nổi trực tiếp trên màn hình!",
            Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName(PKG_GOOGLE_APP, CLS_ROBIN_ENTRYPOINT))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to
                "✨ Đã mở Trợ lý Google Gemini trên điện thoại!",
            pm.getLaunchIntentForPackage(PKG_GOOGLE_GEMINI)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to
                "✨ Đã mở ứng dụng Google Gemini trên điện thoại!",
            Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to
                "🎙️ Đã gọi Trợ lý AI Giọng nói của điện thoại!",
            Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to
                "✨ Đã gọi Trợ lý AI mặc định của điện thoại!"
        )

        for ((intent, msg) in candidates) {
            if (intent == null) continue
            try {
                if (intent.resolveActivity(pm) != null) {
                    context.startActivity(intent)
                    return true to msg
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gemini launch candidate failed: ${e.message}")
            }
        }
        return false to "⚠️ Chưa tìm thấy ứng dụng Gemini trên máy — anh có thể cài Google Gemini từ Play Store."
    }

    internal fun buildContextualGeminiPrompt(
        userQuestion: String,
        targetTvName: String,
        nowPlayingTitle: String = "",
        liveSportsSummary: String = ""
    ): String {
        val cleanQ = userQuestion.trim()
        val ctxParts = mutableListOf<String>()
        if (targetTvName.isNotBlank() && targetTvName != "Máy này") {
            ctxParts.add("Tivi đang kết nối: $targetTvName")
        }
        if (nowPlayingTitle.isNotBlank()) {
            ctxParts.add("Đang phát: $nowPlayingTitle")
        }
        if (liveSportsSummary.isNotBlank()) {
            ctxParts.add("Trận trực tiếp: $liveSportsSummary")
        }
        return if (ctxParts.isEmpty()) {
            "$cleanQ\n(Trả lời ngắn gọn tiếng Việt; tên phim hoặc kênh TV hãy đặt trong dấu **Tên** để chiếu nhanh lên Tivi DuyBox)"
        } else {
            "$cleanQ\n[Ngữ cảnh DuyBox TV: ${ctxParts.joinToString(" · ")}. Hãy đặt tên phim/kênh gợi ý trong **Tên** để bấm Chia sẻ → Chiếu lên Tivi DuyBox 1 chạm]"
        }
    }

    /**
     * Chuyển câu hỏi mở sang ứng dụng Google Gemini cài sẵn trên điện thoại kèm ngữ cảnh Tivi hiện tại:
     * Ưu tiên bảng nổi `ACTION_PROCESS_TEXT` (`EXTRA_PROCESS_TEXT_READONLY = true`) -> fallback `ACTION_SEND` vào `com.google.android.apps.bard`.
     */
    suspend fun handoffQuestionToPhoneGemini(
        context: Context,
        userQuestion: String,
        targetTvName: String = WirelessTvCastEngine.getActiveTargetName(context),
        nowPlayingTitle: String = ""
    ): Pair<Boolean, String> {
        val cleanQ = userQuestion.trim()
        if (cleanQ.isEmpty()) return launchFloatingPhoneGeminiLive(context)

        VoiceAntiNoiseBridge.prepareForExternalPhoneAiHandoff()
        delay(150L)

        val liveSnap = DuyTvLiveSyncEngine.peekCachedHub()
        val topMatches = liveSnap.liveMatches.take(3).joinToString(", ") { "${it.homeTeam} vs ${it.awayTeam}" }
        val prompt = buildContextualGeminiPrompt(cleanQ, targetTvName, nowPlayingTitle, topMatches)
        val pm = context.packageManager

        // Sao chép dự phòng câu hỏi kèm ngữ cảnh vào Clipboard để dù phiên bản app Gemini đổi giao thức vẫn dán 1 chạm được ngay!
        runCatching {
            val cb = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cb?.setPrimaryClip(ClipData.newPlainText("DuyBox Gemini Prompt", prompt))
        }

        // 1. Ưu tiên bảng nổi Gemini ProcessTextGatewayActivity (bắt buộc kèm EXTRA_PROCESS_TEXT_READONLY = true)
        try {
            val floatingIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
                type = "text/plain"
                component = ComponentName(PKG_GOOGLE_APP, CLS_ROBIN_PROCESS_TEXT)
                putExtra(Intent.EXTRA_PROCESS_TEXT, prompt)
                putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            if (floatingIntent.resolveActivity(pm) != null) {
                context.startActivity(floatingIntent)
                return true to "✨ Đã gửi câu hỏi sang bảng nổi Gemini: \"$cleanQ\""
            }
        } catch (e: Exception) {
            Log.d(TAG, "ProcessText Gemini fallback to Bard ACTION_SEND: ${e.message}")
        }

        // 2. Mở thẳng ứng dụng Google Gemini cài sẵn trên máy (com.google.android.apps.bard) điền sẵn câu hỏi
        try {
            val bardShare = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                setPackage(PKG_GOOGLE_GEMINI)
                putExtra(Intent.EXTRA_TEXT, prompt)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (bardShare.resolveActivity(pm) != null) {
                context.startActivity(bardShare)
                return true to "✨ Đã chuyển sang Google Gemini trên máy: \"$cleanQ\""
            }
        } catch (e: Exception) {
            Log.w(TAG, "Bard ACTION_SEND failed: ${e.message}")
        }

        // 3. Fallback trình duyệt web Gemini nếu máy chưa cài app
        return try {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://gemini.google.com/app")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
            true to "🌐 Đã mở Gemini Web cho câu hỏi: \"$cleanQ\""
        } catch (_: Exception) {
            false to "⚠️ Không mở được Gemini trên thiết bị này."
        }
    }

    // ==================== BỘ GIẢI MÃ GỢI Ý SHARE TỪ APP GEMINI -> TIVI ====================

    private val IGNORED_HIGHLIGHT_TOKENS = setOf(
        "gemini", "google gemini", "youtube", "duytv", "duybox", "chia sẻ", "chiếu lên tivi",
        "tivi", "shield tv", "tivi sharp", "thể loại", "nội dung", "điểm nhấn", "tóm tắt",
        "lưu ý", "kết luận", "gợi ý", "danh sách", "phim hay", "trực tiếp"
    )

    private val REGEX_BOLD_OR_QUOTED = Regex("""(?:\*\*([^*\n]{2,52})\*\*|[“"]([^”"\n]{2,52})[”"])""")
    private val REGEX_TV_CHANNEL_CODE = Regex("""(?i)\b(VTV[1-9]|HTV[1-9]|THVL[1-4]|SCTV(?:1\d|2[0-2]|[1-9])|QPVN|ANTV)\b""")

    /**
     * Phân tích văn bản chia sẻ từ ứng dụng Google Gemini (`Share -> 📺 Chiếu lên Tivi DuyBox`):
     * Trích xuất thông minh tối đa 5 kênh truyền hình hoặc tên phim/chủ đề được Gemini nhấn mạnh (`**Tên**` / `“Tên”`).
     */
    fun parseSharedGeminiResponse(rawText: String?): List<GeminiCastSuggestion> {
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, GeminiCastSuggestion>()

        // 1. Bắt mã kênh truyền hình cụ thể được Gemini nhắc tới
        for (m in REGEX_TV_CHANNEL_CODE.findAll(text)) {
            val ch = m.groupValues[1].uppercase(Locale.ROOT)
            val key = "ch_$ch"
            if (!out.containsKey(key) && out.size < 5) {
                out[key] = GeminiCastSuggestion(
                    kind = SuggestionKind.TV_CHANNEL,
                    title = "📺 Mở kênh $ch",
                    commandOrQuery = "mở kênh ${ch.lowercase(Locale.ROOT)}"
                )
            }
        }

        // 2. Bắt các tựa phim / chương trình được Gemini in đậm **...** hoặc đặt trong ngoặc kép “...”
        val mentionsYouTube = text.contains("youtube", ignoreCase = true) ||
            text.contains("karaoke", ignoreCase = true) ||
            text.contains("nhạc", ignoreCase = true)
        for (m in REGEX_BOLD_OR_QUOTED.findAll(text)) {
            val candidate = (m.groupValues[1].ifBlank { m.groupValues[2] })
                .trim()
                .trim(':', '-', '•', '.', ',')
                .trim()
            if (candidate.length !in 2..50) continue
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in IGNORED_HIGHLIGHT_TOKENS) continue
            if (REGEX_TV_CHANNEL_CODE.matches(candidate)) continue
            val key = "item_$lower"
            if (!out.containsKey(key) && out.size < 5) {
                out[key] = if (mentionsYouTube && !lower.startsWith("phim ")) {
                    GeminiCastSuggestion(
                        kind = SuggestionKind.YOUTUBE_SEARCH,
                        title = "▶️ Phát YouTube: $candidate",
                        commandOrQuery = candidate
                    )
                } else {
                    val cleanTitle = candidate.replaceFirst(Regex("""(?i)^phim\s+"""), "").trim()
                    GeminiCastSuggestion(
                        kind = SuggestionKind.MOVIE,
                        title = "🎬 Mở phim: $cleanTitle",
                        commandOrQuery = "mở phim $cleanTitle"
                    )
                }
            }
        }

        // 3. Nếu văn bản ngắn 1 dòng (người dùng bôi đen 1 tên phim trong Gemini rồi bấm Chia sẻ)
        if (out.isEmpty() && !text.contains('\n') && text.length in 2..55) {
            val cleanSingle = text.trim('"', '“', '”', '*', '.', ' ')
            if (cleanSingle.isNotEmpty()) {
                out["single"] = GeminiCastSuggestion(
                    kind = SuggestionKind.MOVIE,
                    title = "🎬 Mở trên Tivi: $cleanSingle",
                    commandOrQuery = "mở phim $cleanSingle"
                )
            }
        }

        return out.values.toList()
    }

    fun buildTvCardFromSharedGeminiText(
        sharedText: String,
        sharedSubject: String?,
        suggestions: List<GeminiCastSuggestion>,
        targetTvName: String
    ): DuyBoxTvPresentationEngine.TvAiConciergeCard {
        val cleanBody = sharedText
            .replace(Regex("""[*#_`]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val firstSug = suggestions.firstOrNull()
        val highlights = suggestions.take(2).map { it.title }
        return DuyBoxTvPresentationEngine.TvAiConciergeCard(
            badge = "✨ GEMINI TRÊN MÁY → ${targetTvName.uppercase(Locale.ROOT)}",
            question = sharedSubject?.trim()?.takeIf { it.isNotBlank() } ?: "Chia sẻ trực tiếp từ Google Gemini trên Điện Thoại",
            answerBody = cleanBody.take(340),
            bulletHighlights = highlights,
            actionLabel = firstSug?.title?.removePrefix("🎬 ")?.removePrefix("📺 ")?.removePrefix("▶️ ").orEmpty(),
            actionCommand = firstSug?.commandOrQuery.orEmpty()
        )
    }

    /**
     * Trợ Lý Trí Tuệ Phòng Khách 0-Key (Cognitive TV AI Concierge):
     * - Hoạt động 100% kể cả khi TẮT MÀN HÌNH ĐIỆN THOẠI (0-nit Dozing) và KHÔNG CẦN NHẬP API KEY!
     * - Kết hợp RAG thời gian thực trên Kho Phim 4K (OPhim/KKPhim), Lịch Bóng Đá 22+ trận, YouTube FHD–12K,
     *   Thời Tiết Open-Meteo, Lịch Âm Can Chi & trạng thái Google Gemini cài sẵn trên máy, chiếu thẳng Thẻ AI 2.5K lên Tivi!
     */
    suspend fun synthesizeCognitiveTvConcierge(
        context: Context,
        userQuestion: String,
        targetTvIp: String = WirelessTvCastEngine.getActiveTargetIp(context),
        targetTvName: String = WirelessTvCastEngine.getActiveTargetName(context),
        nowPlayingTitle: String = ""
    ): CognitiveConciergeOutcome = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val cleanQ = userQuestion.trim().ifBlank { "Gợi ý giải trí thông minh trên $targetTvName" }
        val f = DuyAiBrainEngine.foldVietnamese(cleanQ)
        val caps = detectInstalledPhoneAi(appCtx)
        val badge = if (caps.hasGeminiApp) {
            "✨ DUYAI × GEMINI CO-PILOT · ${targetTvName.uppercase(Locale.ROOT)}"
        } else {
            "✨ DUYAI TV CONCIERGE · ${targetTvName.uppercase(Locale.ROOT)}"
        }

        // 1. Hỏi về Thời tiết + Lịch Âm Dương / Báo cáo ngày mới
        if (f.contains("thoi tiet") || f.contains("am lich") || f.contains("bao cao") || f.contains("tet") || f.contains("ngay may")) {
            val w = DuyBoxSuperIntelligenceEngine.peekOrRefreshAmbientWeather()
            val (_, lunarSpoken) = DuyBoxSuperIntelligenceEngine.buildVietnameseClockAndLunarSummary()
            val matches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
            val matchNote = if (matches.isNotEmpty()) {
                val m0 = matches.first()
                "Tâm điểm thể thao hôm nay: ${m0.homeTeam} vs ${m0.awayTeam} (${if (m0.isLive) "ĐANG LIVE" else m0.kickoffTime})."
            } else {
                "Kho phim 4K và 48 kênh truyền hình HD đã sẵn sàng phát tức thì."
            }
            val body = "Thời tiết ${w.cityVi} hiện tại ${w.tempC} (${w.conditionVi}, cảm giác ${w.feelsC}). ${lunarSpoken.removePrefix("Dạ, ").removeSuffix(" ạ.")}. $matchNote"
            val card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                badge = badge,
                question = cleanQ,
                answerBody = body,
                bulletHighlights = listOf(
                    "🌤️ ${w.cityVi}: ${w.tempC} · ${w.conditionVi} (Cảm giác ${w.feelsC})",
                    "📺 Đang kết nối: $targetTvName · Hỗ trợ chuột Spatial & giọng nói 'Lâm ơi' 24/7"
                ),
                actionLabel = "Xem Thời Sự VTV1 HD",
                actionCommand = "mở kênh vtv1"
            )
            val spoken = "Dạ, tại ${w.cityVi} hiện ${w.tempC}, ${w.conditionVi.lowercase(Locale.ROOT)}. $lunarSpoken"
            recordTurn(cleanQ, spoken)
            return@withContext CognitiveConciergeOutcome(card, spoken, "✨ AI Concierge: $body")
        }

        // 2. Hỏi về Lịch Bóng Đá / Thể Thao Trực Tiếp
        if (f.contains("bong da") || f.contains("da banh") || f.contains("tran dau") || f.contains("ngoai hang") || f.contains("cup c1")) {
            val hub = if (DuyTvLiveSyncEngine.peekCachedHub().liveMatches.isEmpty()) {
                runCatching { DuyTvLiveSyncEngine.fetchLiveHub(appCtx, forceRefresh = true) }.getOrElse { DuyTvLiveSyncEngine.peekCachedHub() }
            } else {
                DuyTvLiveSyncEngine.peekCachedHub()
            }
            val list = hub.liveMatches
            if (list.isNotEmpty()) {
                val liveCount = list.count { it.isLive }
                val top3 = list.take(3)
                val first = top3.first()
                val body = if (liveCount > 0) {
                    "Hiện đang có $liveCount trận cầu phát trực tiếp trên tổng số ${list.size} trận hôm nay! Nổi bật nhất là ${first.homeTeam} gặp ${first.awayTeam} (${first.commentator.ifBlank { "Kho Gà TV" }})."
                } else {
                    "Lịch bóng đá hôm nay có ${list.size} trận cầu hấp dẫn. Sớm nhất là ${first.homeTeam} gặp ${first.awayTeam} lúc ${first.kickoffTime} (${first.commentator.ifBlank { "Kho Gà TV" }})."
                }
                val highlights = top3.take(2).map { m ->
                    "${if (m.isLive) "🔴 LIVE" else "⏰ ${m.kickoffTime}"}: ${m.homeTeam} vs ${m.awayTeam} (${m.commentator.ifBlank { "FHD 60fps" }})"
                }
                val card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                    badge = badge,
                    question = cleanQ,
                    answerBody = body,
                    bulletHighlights = highlights,
                    actionLabel = "Xem ngay: ${first.homeTeam} vs ${first.awayTeam}",
                    actionCommand = "xem trận đang đá"
                )
                val spoken = "Dạ, hôm nay có ${list.size} trận bóng đá, tâm điểm là ${first.homeTeam} gặp ${first.awayTeam}. Anh bấm OK hoặc Chuột Trái để xem ngay ạ."
                recordTurn(cleanQ, spoken)
                return@withContext CognitiveConciergeOutcome(card, spoken, "✨ AI Bóng Đá: $body")
            }
        }

        // 3. Hỏi về YouTube / Nhạc / Karaoke / Video 4K-8K-12K
        if (f.contains("youtube") || f.contains("nhac") || f.contains("bolero") || f.contains("karaoke") || f.contains("8k") || f.contains("12k")) {
            val searchKey = when {
                f.contains("12k") -> "Dolby Vision 12K HDR 60fps"
                f.contains("8k") -> "8K HDR 60fps Scenic Relaxation"
                f.contains("bolero") -> "Liên khúc nhạc vàng Bolero hay nhất"
                f.contains("karaoke") -> cleanQ
                else -> cleanQ.replace(Regex("""(?i)gợi ý|hỏi gemini|tìm|mở|cho anh"""), "").trim().ifBlank { "Nhạc nhẹ thư giãn 4K" }
            }
            val hits = runCatching { YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(searchKey) }.getOrDefault(emptyList())
            val top = hits.firstOrNull()
            val cmd = when {
                f.contains("12k") -> "mở youtube 12k"
                f.contains("8k") -> "mở youtube 8k"
                top != null -> "mở youtube ${top.title.take(36)}"
                else -> "mở youtube 4k"
            }
            val titlePicked = top?.title ?: "Tuyển tập YouTube 4K · 8K HDR 60fps"
            val body = "Em đã chọn sẵn nội dung YouTube chất lượng cao phù hợp nhất cho $targetTvName: \"$titlePicked\". Hỗ trợ truyền thẳng YouTube Lounge 4K/8K 0 quảng cáo chèn ngang."
            val card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                badge = badge,
                question = cleanQ,
                answerBody = body,
                bulletHighlights = hits.take(2).map { "▶️ ${it.title.take(58)}" }
                    .ifEmpty { listOf("▶️ Phát trực tiếp qua YouTube TV 4K · 8K HDR trên $targetTvName") },
                actionLabel = "Phát YouTube: ${titlePicked.take(32)}",
                actionCommand = cmd
            )
            val spoken = "Dạ, em gợi ý trên YouTube mục ${titlePicked.take(42)}. Anh bấm OK hoặc Chuột Trái để phát lên $targetTvName ngay ạ."
            recordTurn(cleanQ, spoken)
            return@withContext CognitiveConciergeOutcome(card, spoken, "✨ AI YouTube: $titlePicked")
        }

        // 4. Mặc định & Hỏi gợi ý Phim 4K / Hành động / Kinh dị / Hài / Tình cảm / Chiếu rạp
        val cat = when {
            f.contains("chieu rap") || f.contains("bom tan") -> DuyBoxMovieCatalogEngine.MovieCategory.THEATER
            f.contains("phim bo") || f.contains("dai tap") || f.contains("han quoc") || f.contains("co trang") -> DuyBoxMovieCatalogEngine.MovieCategory.SERIES
            f.contains("hoat hinh") || f.contains("thieu nhi") || f.contains("gia dinh") -> DuyBoxMovieCatalogEngine.MovieCategory.ANIME
            f.contains("phim le") || f.contains("hanh dong") || f.contains("kinh di") || f.contains("vien tuong") -> DuyBoxMovieCatalogEngine.MovieCategory.SINGLE
            else -> DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW
        }
        val keyword = cleanQ
            .replace(Regex("""(?i)hỏi gemini|gemini ơi|lâm ơi|gợi ý|tìm|phim nào|tối nay|xem gì|hay nhất|mới nhất|cho anh|đi em"""), "")
            .trim()
        val movies = runCatching {
            if (keyword.length >= 4 && !f.contains("hanh dong") && !f.contains("chieu rap") && !f.contains("phim hay")) {
                DuyBoxMovieCatalogEngine.searchMovies(keyword).ifEmpty {
                    DuyBoxMovieCatalogEngine.fetchMoviesByCategory(cat)
                }
            } else {
                DuyBoxMovieCatalogEngine.fetchMoviesByCategory(cat)
            }
        }.getOrDefault(emptyList())

        if (movies.isNotEmpty()) {
            val top3 = movies.take(3)
            val first = top3.first()
            val names = top3.joinToString(", ") { "${it.title} (${it.episodeBadge.ifBlank { "FHD/4K" }})" }
            val body = "Dựa trên kho phim 4K mới nhất hôm nay, em đề xuất cho anh trên $targetTvName: $names. Tất cả đều hỗ trợ tua mượt qua Router Relay / Zero-Block!"
            val highlights = top3.take(2).map { m ->
                "🎬 ${m.title} · ${if (m.year > 1900) "${m.year} · " else ""}${m.episodeBadge.ifBlank { "FHD · 4K" }}"
            }
            val card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                badge = badge,
                question = cleanQ,
                answerBody = body,
                bulletHighlights = highlights,
                actionLabel = "Mở phim: ${first.title.take(30)}",
                actionCommand = "mở phim ${first.title}"
            )
            val spoken = "Dạ, em gợi ý bộ phim ${first.title} đang rất hay trên kho phim 4K. Anh bấm OK hoặc Chuột Trái trên $targetTvName để thưởng thức ngay ạ."
            recordTurn(cleanQ, spoken)
            return@withContext CognitiveConciergeOutcome(card, spoken, "✨ AI Phim 4K: ${first.title}")
        }

        val fallbackBody = "Trợ lý ${caps.summaryBadge()} đang trực chiến 24/7 cho $targetTvName${if (nowPlayingTitle.isNotBlank()) " (đang mở: $nowPlayingTitle)" else ""}. Anh có thể hỏi Phim 4K, Lịch Bóng Đá, Thời Tiết, Âm Lịch hoặc chia sẻ trực tiếp từ app Google Gemini trên máy lên Tivi!"
        val fallbackCard = DuyBoxTvPresentationEngine.TvAiConciergeCard(
            badge = badge,
            question = cleanQ,
            answerBody = fallbackBody,
            bulletHighlights = listOf(
                "🎙️ Tắt màn hình ĐT vẫn gọi 'Lâm ơi' điều khiển & đánh thức từng Tivi",
                "✨ Chia sẻ 1 chạm từ app Google Gemini trên máy -> Chiếu thẳng lên Tivi"
            ),
            actionLabel = "Mở Kho Phim 4K Mới Nhất",
            actionCommand = "vào kho phim"
        )
        val spoken = "Dạ, trợ lý AI phòng khách trên $targetTvName luôn sẵn sàng hỗ trợ anh chọn phim 4K, bóng đá trực tiếp, thời tiết và lịch âm dương 24 trên 7 ạ."
        CognitiveConciergeOutcome(fallbackCard, spoken, "✨ $fallbackBody")
    }

    // ==================== BỘ NÃO GEMINI 2.5 FLASH / LAN AI POOL TRỰC TIẾP TRONG DUYBOX ====================

    private fun snapshotHistory(): List<Pair<String, String>> = synchronized(historyLock) {
        val now = System.currentTimeMillis()
        if (now - lastTurnMs > MEMORY_TTL_MS) {
            conversationHistory.clear()
            return emptyList()
        }
        conversationHistory.toList()
    }

    private fun recordTurn(userText: String, assistantReply: String) = synchronized(historyLock) {
        if (userText.isBlank() || assistantReply.isBlank()) return
        lastTurnMs = System.currentTimeMillis()
        if (conversationHistory.size >= MAX_HISTORY_TURNS) conversationHistory.removeFirst()
        conversationHistory.addLast(userText.trim() to assistantReply.trim())
    }

    private fun buildBrainSystemPrompt(
        targetTvName: String,
        nowPlayingTitle: String,
        liveMatchesSummary: String,
        knownTvRoomsSummary: String = ""
    ): String {
        return """
            BẠN LÀ TRỢ LÝ TRÍ TUỆ DUYAI X GEMINI TRÊN ĐIỆN THOẠI ĐIỀU KHIỂN TIVI '$targetTvName' CỦA ANH DUY.
            Các Tivi trong nhà có thể kết nối/điều khiển: ${knownTvRoomsSummary.ifBlank { targetTvName }}.
            Đang phát trên Tivi: '${nowPlayingTitle.ifBlank { "Trang chủ" }}'.
            Lịch bóng đá trực tiếp: ${liveMatchesSummary.ifBlank { "Chưa có dữ liệu" }}.
            BẮT BUỘC TRẢ VỀ DUY NHẤT 1 JSON HỢP LỆ THEO SCHEMA:
            {"action":"play_tv|play_movie|search_youtube|play_football|connect_tv|power_tv|set_volume_percent|adjust_volume|playback_control|system_action|chat","query":"...","target":"...","tts_reply":"1 câu tiếng Việt ngắn gọn thân mật xưng em với anh","actions":[{"action":"...","query":"...","target":"..."}]}
            Quy tắc:
            - Mở kênh TV -> action="play_tv", query="VTV1" / "THVL1" / "SCTV9"...
            - Mở/gợi ý phim -> action="play_movie", query="tên phim cụ thể"
            - Nhạc/karaoke/YouTube -> action="search_youtube", query="từ khóa"
            - Xem trận bóng đá trực tiếp -> action="play_football", query="tên đội hoặc trống"
            - Mở & kết nối sang Tivi cụ thể -> action="connect_tv", target="tên Tivi/Phòng (vd: Phòng Khách, Phòng Ngủ)"
            - Bật/tắt nguồn Tivi -> action="power_tv", target="on|off", query="tên Tivi/Phòng (hoặc trống = Tivi hiện tại)"
            - Chỉnh âm lượng cụ thể -> action="set_volume_percent", target="0..100"
            - Tăng/giảm âm lượng -> action="adjust_volume", target="up|down"
            - Tạm dừng/tiếp tục/tập tiếp/tua -> action="playback_control", query="tạm dừng|tiếp tục|tập tiếp|tua tới 30 giây"
            - Về trang chủ/quay lại/tắt tivi -> action="system_action", target="home|back|power"
            - Hỏi đáp kiến thức/thời tiết/trò chuyện -> action="chat", tts_reply="câu trả lời thông minh ngắn gọn dễ nghe qua giọng đọc"
        """.trimIndent()
    }

    internal fun extractFirstJsonObject(raw: String): String {
        val s = raw.trim()
        val first = s.indexOf('{')
        val last = s.lastIndexOf('}')
        if (first >= 0 && last > first) return s.substring(first, last + 1)
        return s.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    }

    fun parseGeminiBrainJson(rawContent: String): GeminiBrainDecision? {
        val trimmed = rawContent.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val obj = JSONObject(extractFirstJsonObject(trimmed))
            val subs = mutableListOf<GeminiSubAction>()
            val arr = obj.optJSONArray("actions")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val act = item.optString("action").trim()
                    if (act.isNotEmpty()) {
                        subs.add(
                            GeminiSubAction(
                                action = act,
                                query = item.optString("query").trim(),
                                target = item.optString("target").trim()
                            )
                        )
                    }
                }
            }
            GeminiBrainDecision(
                action = obj.optString("action", if (subs.isNotEmpty()) "multi" else "chat").trim(),
                query = obj.optString("query").trim(),
                target = obj.optString("target").trim(),
                ttsReply = obj.optString("tts_reply").trim(),
                subActions = subs
            )
        } catch (_: Exception) {
            if (trimmed.startsWith("{")) null
            else GeminiBrainDecision(action = "chat", ttsReply = trimmed)
        }
    }

    suspend fun queryGeminiBrain(
        context: Context,
        userQuestion: String,
        targetTvName: String = WirelessTvCastEngine.getActiveTargetName(context),
        nowPlayingTitle: String = ""
    ): GeminiBrainDecision? = withContext(Dispatchers.IO) {
        val cleanQ = userQuestion.trim()
        if (cleanQ.isEmpty()) return@withContext null
        val apiKey = getGeminiApiKey(context)
        val lanUrl = getLanAiUrl(context)
        val now = System.currentTimeMillis()
        if (apiKey.isEmpty() && lanUrl.isEmpty() && now - cachedLocalOllamaCheckedMs >= 60_000L) {
            cachedLocalOllamaCheckedMs = now
            cachedLocalOllamaModel = probeOllamaFirstModelAtBase("http://127.0.0.1:11434")
        }
        val effectiveLanUrl = lanUrl.ifEmpty {
            if (cachedLocalOllamaModel.isNotEmpty()) LOCAL_OLLAMA_CHAT_URL else ""
        }
        if (apiKey.isEmpty() && effectiveLanUrl.isEmpty()) return@withContext null

        val snap = DuyTvLiveSyncEngine.peekCachedHub()
        val liveSummary = snap.liveMatches.take(5).joinToString("; ") {
            "${it.homeTeam} vs ${it.awayTeam} (${it.statusLabel})"
        }
        val roomsSummary = BluetoothRemoteEngine.lockedRoomsFlow.value
            .joinToString(", ") { "${it.tvName} (${it.tvIp})" }
        val sysPrompt = buildBrainSystemPrompt(targetTvName, nowPlayingTitle, liveSummary, roomsSummary)
        val history = snapshotHistory()

        if (apiKey.isNotEmpty()) {
            queryDirectGemini25Flash(cleanQ, sysPrompt, history, apiKey)?.let { res ->
                recordTurn(cleanQ, res.ttsReply.ifBlank { res.action })
                return@withContext res
            }
        }
        if (effectiveLanUrl.isNotEmpty()) {
            val preferredModel = getLanAiModel(context).ifBlank {
                if (effectiveLanUrl.contains(":11434")) {
                    cachedLocalOllamaModel.ifBlank { probeOllamaFirstModelAtBase(effectiveLanUrl) }.ifBlank { "qwen2.5:3b" }
                } else {
                    "gemini-2.5-flash"
                }
            }
            queryLanGeminiPool(cleanQ, sysPrompt, history, effectiveLanUrl, preferredModel)?.let { res ->
                recordTurn(cleanQ, res.ttsReply.ifBlank { res.action })
                return@withContext res
            }
        }
        null
    }

    private fun queryDirectGemini25Flash(
        userInput: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        apiKey: String
    ): GeminiBrainDecision? {
        return try {
            val contents = JSONArray()
            for ((u, a) in history) {
                contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", u))))
                contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", a))))
            }
            contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userInput))))

            val bodyJson = JSONObject()
                .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                .put("contents", contents)
                .put("generationConfig", JSONObject().put("temperature", 0.2).put("response_mime_type", "application/json"))

            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent")
                .header("x-goog-api-key", apiKey)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            aiHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                val root = JSONObject(res.body?.string().orEmpty())
                val text = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text").orEmpty()
                parseGeminiBrainJson(text)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Direct Gemini 2.5 Flash error: ${e.message}")
            null
        }
    }

    private fun queryLanGeminiPool(
        userInput: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        lanUrl: String,
        modelName: String = "gemini-2.5-flash"
    ): GeminiBrainDecision? {
        return try {
            val msgs = JSONArray()
            msgs.put(JSONObject().put("role", "system").put("content", systemPrompt))
            for ((u, a) in history) {
                msgs.put(JSONObject().put("role", "user").put("content", u))
                msgs.put(JSONObject().put("role", "assistant").put("content", a))
            }
            msgs.put(JSONObject().put("role", "user").put("content", userInput))

            val bodyJson = JSONObject()
                .put("model", modelName.ifBlank { "gemini-2.5-flash" })
                .put("messages", msgs)
                .put("temperature", 0.15)
                .put("stream", false)
                .put("response_format", JSONObject().put("type", "json_object"))

            val req = Request.Builder()
                .url(lanUrl)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            aiHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                val root = JSONObject(res.body?.string().orEmpty())
                val content = root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content").orEmpty()
                parseGeminiBrainJson(content)
            }
        } catch (e: Exception) {
            Log.d(TAG, "LAN Gemini Pool fallback: ${e.message}")
            null
        }
    }
}
// [/VERIFIED-GOLDEN]
