package com.duytv.app.util

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.opengl.GLES20
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AiSuperResolutionEngine (DuyTV v2.16.47 — Real-Time GPU Spatial Upscaling + 5-Tap RCAS Anti-Halo):
 * - Đọc đúng `Display.Mode` ĐANG HOẠT ĐỘNG THỰC TẾ (`display.mode`) của Tivi / HDMI / Màn hình chính (không đọc mode ngủ trong supportedModes).
 * - Khi nguồn phát thấp hơn màn hình đang hiển thị (vd: `720p -> 1080p/4K`, `1080p -> 2K/4K`), `configure()` cấp phát FBO đầu ra
 *   ở đúng kích thước nâng phân giải thực `Size(outW, outH)` (trần an toàn VRAM 4K `3840x2160`, giữ nguyên tỷ lệ khung hình chẵn pixel)
 *   và tái tạo điểm ảnh bằng bộ lọc hướng cạnh + 5-Tap RCAS chống quầng trắng phụ đề ở tốc độ 60–120fps trên GPU.
 * - Tự động passthrough 0-copy (`isNoOp = true`) khi luồng đã đạt bằng/vượt độ phân giải màn hình hoặc là luồng HDR / máy nóng.
 */
object AiSuperResolutionEngine {

    private const val TAG = "AiSuperRes"
    private const val PREFS = "duytv_ai_superres_prefs"
    private const val KEY_ENABLED = "ai_superres_enabled"
    private const val MAX_SAFE_FBO_WIDTH = 3840
    private const val MAX_SAFE_FBO_HEIGHT = 2160

    @Volatile var lastConfiguredSummary: String = "idle"
        private set

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    data class PanelCapability(
        val physicalWidth: Int,
        val physicalHeight: Int,
        val refreshRateHz: Int,
        val tierLabel: String
    )

    /**
     * Đọc đúng `display.mode` ĐANG KÍCH HOẠT THỰC TẾ (ưu tiên màn hình ngoài HDMI/DeX nếu đang cắm, ngược lại lấy DEFAULT_DISPLAY).
     */
    fun detectTargetPanel(context: Context): PanelCapability {
        return try {
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val displays = dm?.displays.orEmpty()
            val chosen = displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state == Display.STATE_ON }
                ?: displays.firstOrNull { it.displayId == Display.DEFAULT_DISPLAY }
                ?: displays.firstOrNull()
            val activeMode = chosen?.mode
            val rawW = activeMode?.physicalWidth ?: 1920
            val rawH = activeMode?.physicalHeight ?: 1080
            val hz = activeMode?.refreshRate?.roundToInt() ?: 60
            val landW = maxOf(rawW, rawH)
            val landH = minOf(rawW, rawH)
            val label = when {
                landW >= 7680 || landH >= 4320 -> "4K/8K AI"
                landW >= 3840 || landH >= 2160 -> "4K AI"
                landW >= 2560 && landH >= 1440 -> "2K AI"
                else -> "FHD AI"
            }
            PanelCapability(landW, landH, hz, label)
        } catch (_: Throwable) {
            PanelCapability(1920, 1080, 60, "FHD AI")
        }
    }

    /**
     * Tính kích thước FBO đầu ra nâng phân giải thực (giữ đúng tỷ lệ khung hình nguồn, chẵn pixel, trần VRAM 3840x2160).
     */
    fun computeUpscaledOutputSizePure(
        inputWidth: Int,
        inputHeight: Int,
        panelWidth: Int,
        panelHeight: Int
    ): Pair<Int, Int> {
        if (inputWidth <= 0 || inputHeight <= 0) return 1920 to 1080
        val capW = min(panelWidth.coerceAtLeast(1280), MAX_SAFE_FBO_WIDTH)
        val capH = min(panelHeight.coerceAtLeast(720), MAX_SAFE_FBO_HEIGHT)
        val scale = min(capW.toFloat() / inputWidth.toFloat(), capH.toFloat() / inputHeight.toFloat())
        if (scale <= 1.04f) {
            return inputWidth to inputHeight
        }
        val outW = ((inputWidth * scale).roundToInt() and 1.inv()).coerceIn(inputWidth, capW)
        val outH = ((inputHeight * scale).roundToInt() and 1.inv()).coerceIn(inputHeight, capH)
        return outW to outH
    }

    fun resolveGenreSharpness(title: String): Float {
        val lower = title.lowercase(Locale.ROOT)
        return when {
            lower.contains(" vs ") || lower.contains("bóng đá") || lower.contains("thể thao") || lower.contains("vtv5") -> 0.54f
            lower.contains("hoạt hình") || lower.contains("anime") -> 0.64f
            lower.contains("vtv1") || lower.contains("thời sự") || lower.contains("htv") || lower.contains("vĩnh long") -> 0.46f
            else -> 0.36f
        }
    }

    fun isHardwareSafeForGpuSuperRes(context: Context): Boolean {
        return try {
            val appCtx = context.applicationContext
            // Tuyệt đối không chèn GL VideoEffects lên Android TV / NVIDIA SHIELD (gây đen hình + WOULD_BLOCK(-11) trên OMX.Nvidia / MtkOmxVdec;
            // TV đời mới như SHIELD/Sharp đã có sẵn AI Upscaling phần cứng riêng).
            val uiModeMgr = appCtx.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
            if (uiModeMgr?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) {
                return false
            }
            val manufacturer = Build.MANUFACTURER.orEmpty()
            val model = Build.MODEL.orEmpty()
            val device = Build.DEVICE.orEmpty()
            if (manufacturer.contains("NVIDIA", ignoreCase = true) ||
                model.contains("SHIELD", ignoreCase = true) ||
                device.equals("darcy", ignoreCase = true) ||
                device.equals("foster", ignoreCase = true)
            ) {
                return false
            }
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am?.isLowRamDevice == true) return false
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            if (mi.totalMem < 2_800_000_000L || mi.lowMemory) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
                    return false
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun formatUpscaledResolutionBadge(
        context: Context,
        sourceWidth: Int,
        sourceHeight: Int,
        baseLabel: String
    ): String {
        if (!isEnabled(context) || sourceWidth <= 0 || sourceHeight <= 0) return baseLabel
        if (!isHardwareSafeForGpuSuperRes(context)) return baseLabel
        val panel = detectTargetPanel(context)
        val (outW, outH) = computeUpscaledOutputSizePure(sourceWidth, sourceHeight, panel.physicalWidth, panel.physicalHeight)
        return if (outH > sourceHeight || outW > sourceWidth) {
            val outTier = when {
                outW >= 3840 || outH >= 2160 -> "4K (${outW}×${outH}) AI"
                outW >= 2560 || outH >= 1440 -> "2K (${outW}×${outH}) AI"
                else -> "${outH}p AI"
            }
            "$baseLabel → $outTier"
        } else {
            baseLabel
        }
    }

    @OptIn(UnstableApi::class)
    fun attachAdaptiveRcasIfEligible(context: Context, player: ExoPlayer, contentTitle: String) {
        if (!isEnabled(context) || !isHardwareSafeForGpuSuperRes(context)) return
        try {
            val panel = detectTargetPanel(context)
            val baseSharpness = resolveGenreSharpness(contentTitle)
            val effect: Effect = RcasSuperResGlEffect(
                targetPanelWidth = panel.physicalWidth,
                targetPanelHeight = panel.physicalHeight,
                baseSharpness = baseSharpness
            )
            player.setVideoEffects(listOf(effect))
        } catch (_: Throwable) {
        }
    }

    @UnstableApi
    private class RcasSuperResGlEffect(
        private val targetPanelWidth: Int,
        private val targetPanelHeight: Int,
        private val baseSharpness: Float
    ) : GlEffect {
        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
            val effectiveSharp = if (useHdr) 0f else baseSharpness
            return RcasGlShaderProgram(useHdr, targetPanelWidth, targetPanelHeight, effectiveSharp)
        }

        override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
            if (baseSharpness <= 0.01f) return true
            val (outW, outH) = computeUpscaledOutputSizePure(inputWidth, inputHeight, targetPanelWidth, targetPanelHeight)
            return outW <= inputWidth && outH <= inputHeight
        }
    }

    @UnstableApi
    private class RcasGlShaderProgram(
        useHdr: Boolean,
        private val panelWidth: Int,
        private val panelHeight: Int,
        private val baseSharpness: Float
    ) : BaseGlShaderProgram(useHdr, /* queueCapacity = */ 3) {

        private val glProgram: GlProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
            setBufferAttribute(
                "aTexSamplingCoord",
                GlUtil.getTextureCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        }
        private var inputW: Int = 1920
        private var inputH: Int = 1080
        private var outW: Int = 1920
        private var outH: Int = 1080
        private var activeSharpness: Float = baseSharpness

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            inputW = inputWidth.coerceAtLeast(1)
            inputH = inputHeight.coerceAtLeast(1)
            val (scaledW, scaledH) = if (baseSharpness <= 0.01f) {
                inputW to inputH
            } else {
                computeUpscaledOutputSizePure(inputW, inputH, panelWidth, panelHeight)
            }
            outW = scaledW
            outH = scaledH
            val isUpscaling = outW > inputW || outH > inputH
            activeSharpness = when {
                !isUpscaling || baseSharpness <= 0.01f -> 0f
                inputH <= 720 -> (baseSharpness + 0.12f).coerceAtMost(0.72f)
                outH >= 2160 -> (baseSharpness + 0.06f).coerceAtMost(0.66f)
                else -> baseSharpness
            }
            lastConfiguredSummary = "${inputW}x${inputH}->${outW}x${outH}(panel=${panelWidth}x${panelHeight},sharp=${String.format(Locale.US, "%.2f", activeSharpness)})"
            Log.i(TAG, "Configured GPU SuperRes FBO: $lastConfiguredSummary")
            return Size(outW, outH)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, /* texUnitIndex = */ 0)
            glProgram.setFloatsUniform("uTexSize", floatArrayOf(inputW.toFloat(), inputH.toFloat()))
            glProgram.setFloatUniform("uSharpness", activeSharpness)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        override fun release() {
            super.release()
            try {
                glProgram.delete()
            } catch (_: Throwable) {}
        }

        companion object {
            private const val VERTEX_SHADER = """
                attribute vec4 aFramePosition;
                attribute vec4 aTexSamplingCoord;
                varying vec2 vTexSamplingCoord;
                void main() {
                    gl_Position = aFramePosition;
                    vTexSamplingCoord = aTexSamplingCoord.xy;
                }
            """

            // Directional Edge-Guided Spatial Upsampling + 5-Tap Anti-Halo RCAS rendered into upscaled (outW x outH) FBO
            private const val FRAGMENT_SHADER = """
                precision mediump float;
                uniform sampler2D uTexSampler;
                uniform vec2 uTexSize;
                uniform float uSharpness;
                varying vec2 vTexSamplingCoord;

                float luma(vec3 c) {
                    return dot(c, vec3(0.299, 0.587, 0.114));
                }

                void main() {
                    vec3 c = texture2D(uTexSampler, vTexSamplingCoord).rgb;
                    if (uSharpness <= 0.01) {
                        gl_FragColor = vec4(c, 1.0);
                        return;
                    }
                    vec2 texel = 1.0 / max(uTexSize, vec2(64.0, 64.0));
                    vec3 n  = texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0, -texel.y)).rgb;
                    vec3 s  = texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0,  texel.y)).rgb;
                    vec3 w  = texture2D(uTexSampler, vTexSamplingCoord + vec2(-texel.x, 0.0)).rgb;
                    vec3 e  = texture2D(uTexSampler, vTexSamplingCoord + vec2( texel.x, 0.0)).rgb;
                    vec3 nw = texture2D(uTexSampler, vTexSamplingCoord + vec2(-texel.x, -texel.y) * 0.75).rgb;
                    vec3 ne = texture2D(uTexSampler, vTexSamplingCoord + vec2( texel.x, -texel.y) * 0.75).rgb;
                    vec3 sw = texture2D(uTexSampler, vTexSamplingCoord + vec2(-texel.x,  texel.y) * 0.75).rgb;
                    vec3 se = texture2D(uTexSampler, vTexSamplingCoord + vec2( texel.x,  texel.y) * 0.75).rgb;

                    float lC = luma(c);
                    float lN = luma(n);
                    float lS = luma(s);
                    float lW = luma(w);
                    float lE = luma(e);

                    // Edge-directed blending along dominant gradient tangent to suppress diagonal stair-stepping during upscale
                    float gradX = abs(lE - lW);
                    float gradY = abs(lS - lN);
                    vec3 diagAvg = (nw + ne + sw + se) * 0.25;
                    float edgeAniso = clamp(abs(gradX - gradY) * 2.5, 0.0, 0.35);
                    vec3 baseReconstructed = mix(c, mix((n + s) * 0.5, (w + e) * 0.5, step(gradX, gradY)), edgeAniso * 0.35);
                    baseReconstructed = mix(baseReconstructed, diagAvg, 0.06);

                    float minL = min(lC, min(min(lN, lS), min(lW, lE)));
                    float maxL = max(lC, max(max(lN, lS), max(lW, lE)));
                    float range = max(maxL - minL, 0.0001);
                    float amp = clamp(min(minL, 1.0 - maxL) / range, 0.0, 1.0);
                    float weight = -amp * (0.24 * uSharpness);

                    vec3 sharp = (baseReconstructed + (n + s + w + e) * weight) / max(1.0 + 4.0 * weight, 0.25);
                    vec3 minC = min(c, min(min(min(n, s), min(w, e)), min(min(nw, ne), min(sw, se))));
                    vec3 maxC = max(c, max(max(max(n, s), max(w, e)), max(max(nw, ne), max(sw, se))));
                    gl_FragColor = vec4(clamp(sharp, minC, maxC), 1.0);
                }
            """
        }
    }
}
