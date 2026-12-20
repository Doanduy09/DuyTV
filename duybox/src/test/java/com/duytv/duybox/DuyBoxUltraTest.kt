package com.duytv.duybox

import android.media.AudioDeviceInfo
import com.duytv.duybox.engine.CecAndTvControlBridge
import com.duytv.duybox.engine.DuyAiBrainEngine
import com.duytv.duybox.engine.DuyBoxHardwareCore
import com.duytv.duybox.engine.InstalledTvAppsCatalog
import com.duytv.duybox.engine.SilentWakeEarEngine
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.UniversalThermalPowerGuard
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import com.duytv.duybox.engine.YouTubeAndLiveTvCatalogEngine
import com.duytv.duybox.engine.ZeroAppTvCasterEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuyBoxUltraTest {

    @Test
    fun fanPwmCurve_scalesSafelyWithSnapdragonTemp() {
        assertEquals(20, DuyBoxHardwareCore.computeFanDutyPct(32.0f))
        assertEquals(40, DuyBoxHardwareCore.computeFanDutyPct(37.5f))
        assertEquals(65, DuyBoxHardwareCore.computeFanDutyPct(41.0f))
        assertEquals(85, DuyBoxHardwareCore.computeFanDutyPct(45.0f))
        assertEquals(100, DuyBoxHardwareCore.computeFanDutyPct(48.5f))
    }

    @Test
    fun voltageGuard_protectsModded410VSupply() {
        assertNull(DuyBoxHardwareCore.evaluateVoltageAlert(4100))
        assertNotNull(DuyBoxHardwareCore.evaluateVoltageAlert(3500))
        assertNotNull(DuyBoxHardwareCore.evaluateVoltageAlert(4550))
    }

    @Test
    fun sharpIpControlAndWolPacket_areSpecCompliant() {
        assertEquals("POWR1   \r", CecAndTvControlBridge.buildSharpIpCommand("POWR", "1"))
        assertEquals("VOLM25  \r", CecAndTvControlBridge.buildSharpIpCommand("VOLM", "25"))

        val wol = CecAndTvControlBridge.buildWolMagicPacket("AA:BB:CC:DD:EE:FF")
        assertNotNull(wol)
        assertEquals(102, wol!!.size)
        assertEquals(0xFF.toByte(), wol[0])
        assertEquals(0xAA.toByte(), wol[6])
        assertEquals(0xFF.toByte(), wol[101])
    }

    @Test
    fun duyAiBrain_routesWakeWordMemoryCecAndDuyTv() {
        assertTrue(DuyAiBrainEngine.containsWakeWord("Lâm ơi mở VTV3"))
        assertEquals("mở VTV3", DuyAiBrainEngine.stripWakeWord("Lâm ơi, mở VTV3"))

        val powerOff = DuyAiBrainEngine.classifyIntent("Lâm ơi tắt tivi")
        assertTrue(powerOff is DuyAiBrainEngine.AiDispatchResult.TvPower && !powerOff.turnOn)

        val saved = DuyAiBrainEngine.classifyIntent("Lâm ơi nhắc anh 8 giờ xem đá banh")
        assertTrue(saved is DuyAiBrainEngine.AiDispatchResult.MemorySaved && saved.reply.contains("8 giờ"))

        val memJson = DuyAiBrainEngine.serializeMemoriesJson(
            listOf(DuyAiBrainEngine.FamilyMemoryItem(1L, "Xem C1 2h sáng", "07:30 18/12"))
        )
        val parsed = DuyAiBrainEngine.parseMemoriesJson(memJson)
        assertEquals(1, parsed.size)
        assertEquals("Xem C1 2h sáng", parsed[0].text)
    }

    @Test
    fun usbTetheringParserAndToggleCommand_preservePlugInDefault() {
        assertTrue(DuyBoxHardwareCore.isRndisInUsbConfig("rndis,adb"))
        assertTrue(!DuyBoxHardwareCore.isRndisInUsbConfig("mtp,conn_gadget,adb"))
        assertTrue(!DuyBoxHardwareCore.isRndisInUsbConfig(""))

        val offCmd = DuyBoxHardwareCore.buildUsbTetherToggleCommand(enable = false, keepAutoShareOnPlug = true)
        assertTrue(offCmd.contains("setScreenUnlockedFunctions rndis"))
        assertTrue(offCmd.contains("setFunctions mtp"))

        val onCmd = DuyBoxHardwareCore.buildUsbTetherToggleCommand(enable = true, keepAutoShareOnPlug = true)
        assertTrue(onCmd.contains("setFunctions rndis"))
    }

    @Test
    fun universalDisplayEngine_classifiesAll5PhoneEcosystemsAndTvDpi() {
        assertEquals(320, UniversalDisplayEngine.computeOptimalTvDensityDpi(3840, 2160))
        assertEquals(213, UniversalDisplayEngine.computeOptimalTvDensityDpi(1920, 1080))
        assertEquals(160, UniversalDisplayEngine.computeOptimalTvDensityDpi(1280, 720))

        assertEquals(
            UniversalDisplayEngine.DesktopPlatform.SAMSUNG_DEX,
            UniversalDisplayEngine.classifyPlatformFromSignals(setOf("com.sec.android.desktopmode.uiservice"), null, 35, false)
        )
        assertEquals(
            UniversalDisplayEngine.DesktopPlatform.MOTOROLA_READY_FOR,
            UniversalDisplayEngine.classifyPlatformFromSignals(setOf("com.motorola.smartconnect"), "HDMI TV", 35, true)
        )
        assertEquals(
            UniversalDisplayEngine.DesktopPlatform.HUAWEI_HONOR_DESKTOP,
            UniversalDisplayEngine.classifyPlatformFromSignals(setOf("com.huawei.desktop.explorer"), "HDMI TV", 33, true)
        )
        assertEquals(
            UniversalDisplayEngine.DesktopPlatform.DISPLAYLINK_VIRTUAL,
            UniversalDisplayEngine.classifyPlatformFromSignals(emptySet(), "DisplayLink Virtual", 34, true)
        )
        assertEquals(
            UniversalDisplayEngine.DesktopPlatform.ANDROID_DESKTOP_WINDOWING,
            UniversalDisplayEngine.classifyPlatformFromSignals(emptySet(), "Sony Bravia 4K", 35, true)
        )
        assertEquals(
            UniversalDisplayEngine.DesktopPlatform.DP_ALT_MIRROR,
            UniversalDisplayEngine.classifyPlatformFromSignals(emptySet(), "LG OLED", 34, true)
        )
    }

    @Test
    fun universalThermalPowerGuard_flagsOverheatAndGivesHonestBrandAdvice() {
        val rog = UniversalThermalPowerGuard.evaluateBrandPowerAdvice("asus", "ROG Phone 8", true, 36.0f, 4120)
        assertTrue(rog.bypassAdvice.contains("Bypass Charging"))
        assertTrue(!rog.isThermalWarning)

        val hot = UniversalThermalPowerGuard.evaluateBrandPowerAdvice("google", "Pixel 9 Pro", true, 46.2f, 4100)
        assertTrue(hot.isThermalCritical)
        assertNotNull(hot.alertMessage)

        val acMod = UniversalThermalPowerGuard.evaluateBrandPowerAdvice("samsung", "SM-F731B", false, 35.0f, 4100)
        assertTrue(acMod.bypassAdvice.contains("AC Mod"))
        assertNull(acMod.alertMessage)
    }

    @Test
    fun voiceAntiNoiseBridge_prioritizesBtRemoteUsbAndPassthroughPause() {
        assertEquals(
            VoiceAntiNoiseBridge.MicRouteType.BLUETOOTH_VOICE_REMOTE,
            VoiceAntiNoiseBridge.selectBestMicRoute(listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_DEVICE))
        )
        assertEquals(
            VoiceAntiNoiseBridge.MicRouteType.USB_AUDIO_MIC,
            VoiceAntiNoiseBridge.selectBestMicRoute(listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_USB_HEADSET))
        )
        assertEquals(
            VoiceAntiNoiseBridge.MicRouteType.PHONE_INTERNAL_MIC,
            VoiceAntiNoiseBridge.selectBestMicRoute(listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        )

        assertEquals(
            VoiceAntiNoiseBridge.DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH,
            VoiceAntiNoiseBridge.resolveDuckPolicy(isPassthroughMode = true)
        )
        assertEquals(
            VoiceAntiNoiseBridge.DuckPolicy.AUDIO_FOCUS_DUCK_10PCT,
            VoiceAntiNoiseBridge.resolveDuckPolicy(isPassthroughMode = false)
        )

        val riskHint = VoiceAntiNoiseBridge.evaluateAcousticRiskHint(VoiceAntiNoiseBridge.MicRouteType.PHONE_INTERNAL_MIC, hasExternalTv = true)
        assertTrue(riskHint.contains("8888"))
    }

    @Test
    fun wirelessTvCastEngine_parsesEurekaAndBuildsValidDlnaSoapXml() {
        assertEquals(
            "SHIELD",
            WirelessTvCastEngine.parseEurekaDeviceName("""{"name":"SHIELD","ip_address":"192.168.1.218"}""")
        )
        assertEquals(
            "AQUOS-4KTVX17",
            WirelessTvCastEngine.parseEurekaDeviceName("""{"name":"AQUOS-4KTVX17"}""")
        )
        assertNull(WirelessTvCastEngine.parseEurekaDeviceName("not-json"))

        val soap = WirelessTvCastEngine.buildDlnaSetAvTransportEnvelope(
            mediaUrl = "https://cdn.example.com/live.m3u8?a=1&b=2",
            title = "VTV1 <4K> & HDR"
        )
        assertTrue(soap.contains("SetAVTransportURI"))
        assertTrue(soap.contains("live.m3u8?a=1&amp;b=2"))
        assertTrue(soap.contains("VTV1 &amp;lt;4K&amp;gt; &amp;amp; HDR"))

        val dev = WirelessTvCastEngine.WirelessTvDevice(
            ip = "192.168.1.218",
            name = "SHIELD",
            duyTvOnline = true,
            googleCastReady = true
        )
        assertEquals("DuyTV Wi-Fi + Google Cast", dev.protocolBadge())

        // Chế độ Giọng Nói Sofa chỉ tự kích hoạt khi điều khiển TV từ xa qua Wi-Fi (không tự bật khi cắm sát loa TV)
        assertTrue(VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice("192.168.1.218", autoEnabled = true))
        assertTrue(VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice("192.168.1.170", autoEnabled = true))
        assertTrue(!VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice("127.0.0.1", autoEnabled = true))
        assertTrue(!VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice("192.168.1.218", autoEnabled = false))
    }

    @Test
    fun zeroAppTvCaster_parsesSsdpUpnpRewritesHlsAndBlocksSsrf() {
        // 1. Chống SSRF: chặn proxy IP LAN/loopback, cho phép stream công khai
        assertTrue(ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl("https://cdn.example.com/vtv1/index.m3u8"))
        assertTrue(!ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl("http://192.168.1.1/admin"))
        assertTrue(!ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl("http://127.0.0.1:8888/api/status"))
        assertTrue(!ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl("file:///etc/passwd"))

        // 2. Parse SSDP LOCATION header
        val ssdpPkt = "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nLocation: http://192.168.1.150:9197/dmr\r\n\r\n"
        assertEquals("http://192.168.1.150:9197/dmr", ZeroAppTvCasterEngine.parseSsdpLocationHeader(ssdpPkt))

        // 3. Parse Samsung/LG/Sony UPnP description.xml -> AVTransport controlURL
        val xml = """
            <root><device><friendlyName>Samsung QLED 65</friendlyName><serviceList>
              <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/upnp/control/RC</controlURL></service>
              <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/upnp/control/AVT1</controlURL></service>
            </serviceList></device></root>
        """.trimIndent()
        val renderer = ZeroAppTvCasterEngine.parseUpnpDescriptionXml(xml, "http://192.168.1.150:9197/dmr.xml")
        assertNotNull(renderer)
        assertEquals("Samsung QLED 65", renderer!!.friendlyName)
        assertEquals("http://192.168.1.150:9197/upnp/control/AVT1", renderer.avTransportControlUrl)

        // 4. Viết lại HLS .m3u8 tự giữ Referer qua Proxy :8899
        val m3u8 = "#EXTM3U\n#EXTINF:6.0,\nseg01.ts\n"
        val rewritten = ZeroAppTvCasterEngine.rewriteHlsPlaylistForProxy(
            playlistBody = m3u8,
            playlistUpstreamUrl = "https://live.example.com/ch1/master.m3u8",
            proxyBaseUrl = "http://192.168.1.114:8899",
            referer = "https://tv.example.com/"
        )
        assertTrue(rewritten.contains("http://192.168.1.114:8899/proxy?url=https%3A%2F%2Flive.example.com%2Fch1%2Fseg01.ts"))
        assertTrue(rewritten.contains("ref=https%3A%2F%2Ftv.example.com%2F"))

        // 5. Nhận diện link YouTube 4K/8K để chiếu thẳng app YouTube/SmartTube gốc trên TV
        assertTrue(WirelessTvCastEngine.isYouTubeUrl("https://www.youtube.com/watch?v=LXb3EKWsInQ"))
        assertTrue(WirelessTvCastEngine.isYouTubeUrl("https://youtu.be/LXb3EKWsInQ"))
        assertTrue(!WirelessTvCastEngine.isYouTubeUrl("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"))

        // 6. Custom Wake-Word ("Lâm ơi" + đổi tên bất kỳ bằng giọng nói + mở YouTube 4K/8K)
        assertTrue(DuyAiBrainEngine.containsWakeWord("Lâm ơi mở VTV3", "Lâm"))
        assertTrue(DuyAiBrainEngine.containsWakeWord("lam oi bat tivi", "Lâm"))
        assertTrue(!DuyAiBrainEngine.containsWakeWord("hôm nay trời đẹp quá", "Lâm"))

        val rename = DuyAiBrainEngine.classifyIntent("Lâm ơi đổi tên thành Minh", emptyList(), "Lâm")
        assertTrue(rename is DuyAiBrainEngine.AiDispatchResult.RenameAssistant && rename.newName == "Minh")

        assertTrue(DuyAiBrainEngine.containsWakeWord("Minh ơi mở bóng đá", "Minh"))
        assertEquals("mở bóng đá", DuyAiBrainEngine.stripWakeWord("Minh ơi mở bóng đá", "Minh"))

        val yt8k = DuyAiBrainEngine.classifyIntent("Minh ơi mở YouTube 8K", emptyList(), "Minh")
        assertTrue(yt8k is DuyAiBrainEngine.AiDispatchResult.CastYouTube && yt8k.url.contains("ChOhcHD8fBA"))

        // 7. Gọi riêng tên đánh thức "Lâm ơi" / "Alo Lâm ơi" / "Minh ơi có đó không" -> phải trả lời WakeGreeting (không đẩy bậy sang DuyTV!)
        val greet1 = DuyAiBrainEngine.classifyIntent("Lâm ơi", emptyList(), "Lâm")
        assertTrue(greet1 is DuyAiBrainEngine.AiDispatchResult.WakeGreeting && greet1.wakeName == "Lâm")
        val greet2 = DuyAiBrainEngine.classifyIntent("Minh ơi, có đó không", emptyList(), "Minh")
        assertTrue(greet2 is DuyAiBrainEngine.AiDispatchResult.WakeGreeting && greet2.wakeName == "Minh")
        val greet3 = DuyAiBrainEngine.classifyIntent("Alo Lâm ơi", emptyList(), "Lâm")
        assertTrue(greet3 is DuyAiBrainEngine.AiDispatchResult.WakeGreeting && greet3.wakeName == "Lâm")
        assertEquals("mở VTV3", DuyAiBrainEngine.stripWakeWord("Alo Lâm ơi mở VTV3", "Lâm"))
        assertEquals("mở VTV3", DuyAiBrainEngine.stripWakeWord("mở VTV3 Lâm ơi", "Lâm"))

        // 8. Vòng tự nghe rảnh tay: máy cầm tay/trên bàn LUÔN bật; máy cắm HDMI sát loa TV chỉ bật khi điều khiển TV Wi-Fi khác
        assertTrue(VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop("127.0.0.1", hasExternalHdmiTv = false, continuousEnabled = true))
        assertTrue(VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop("192.168.1.218", hasExternalHdmiTv = true, continuousEnabled = true))
        assertTrue(!VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop("127.0.0.1", hasExternalHdmiTv = true, continuousEnabled = true))
        assertTrue(!VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop("192.168.1.218", hasExternalHdmiTv = false, continuousEnabled = false))

        // 9. Thứ tự ghim Ứng dụng TV Box chuẩn Google TV / SHIELD (DuyTV -> YouTube -> Chrome -> App thường)
        val ranked = InstalledTvAppsCatalog.rankTvBoxApps(
            listOf(
                InstalledTvAppsCatalog.TvAppEntry("com.example.zeta", "Zeta"),
                InstalledTvAppsCatalog.TvAppEntry("com.android.chrome", "Chrome"),
                InstalledTvAppsCatalog.TvAppEntry("com.google.android.youtube", "YouTube"),
                InstalledTvAppsCatalog.TvAppEntry("com.duytv.app", "DuyTV")
            )
        )
        assertEquals("com.duytv.app", ranked[0].packageName)
        assertEquals("com.google.android.youtube", ranked[1].packageName)
        assertEquals("com.android.chrome", ranked[2].packageName)
        assertEquals("com.example.zeta", ranked[3].packageName)

        // 10. SilentWakeEarEngine: VAD phân biệt chính xác phòng im lặng vs giọng nói con người & giữ đúng thứ tự Pre-Roll
        val quietRoom = ShortArray(320) { i -> ((i % 5) - 2).toShort() }
        val quietRms = SilentWakeEarEngine.computeFrameRms(quietRoom)
        val quietZcr = SilentWakeEarEngine.computeZeroCrossingRate(quietRoom)
        assertTrue(!SilentWakeEarEngine.isLikelyHumanSpeechFrame(quietRms, quietZcr, noiseFloor = 150f))

        // Sóng giọng nói ~500Hz biên độ 2200 -> RMS ~1550, ZCR ~0.062 -> kích hoạt chuẩn
        val speechWave = ShortArray(320) { i ->
            (kotlin.math.sin(2.0 * Math.PI * 500.0 * i / 16000.0) * 2200.0).toInt().toShort()
        }
        val speechRms = SilentWakeEarEngine.computeFrameRms(speechWave)
        val speechZcr = SilentWakeEarEngine.computeZeroCrossingRate(speechWave)
        assertTrue(SilentWakeEarEngine.isLikelyHumanSpeechFrame(speechRms, speechZcr, noiseFloor = 180f))

        val ring = SilentWakeEarEngine.PcmPreRollRingBuffer(maxFrames = 3, frameSamples = 2)
        ring.push(byteArrayOf(1, 0, 1, 0))
        ring.push(byteArrayOf(2, 0, 2, 0))
        ring.push(byteArrayOf(3, 0, 3, 0))
        ring.push(byteArrayOf(4, 0, 4, 0)) // ghi đè frame 1 -> còn [2, 3, 4]
        val snap = ring.snapshotAndClear()
        assertEquals(3, snap.size)
        assertEquals(2.toByte(), snap[0][0])
        assertEquals(3.toByte(), snap[1][0])
        assertEquals(4.toByte(), snap[2][0])

        // 11. Tên hiển thị Tivi thân thiện tiếng Việt dễ nhận biết (AQUOS-4KTVX17 -> Tivi SHARP, SHIELD -> SHIELD TV)
        assertEquals("Tivi SHARP", WirelessTvCastEngine.friendlyTvName("192.168.1.170", "AQUOS-4KTVX17"))
        assertEquals("SHIELD TV", WirelessTvCastEngine.friendlyTvName("192.168.1.218", "SHIELD"))
        assertEquals("Máy này", WirelessTvCastEngine.friendlyTvName("127.0.0.1", "Máy Cục Bộ"))

        // 12. Tự động bật bảng hỏi "Truyền vào Tivi nào?" khi bấm nội dung (hoặc khi Tivi đã ghim đang tắt/ngủ!)
        assertTrue(WirelessTvCastEngine.shouldShowTvPickerBeforeCast(askEveryTime = true, activeTargetIp = "192.168.1.218", isActiveTargetReachable = true))
        assertTrue(!WirelessTvCastEngine.shouldShowTvPickerBeforeCast(askEveryTime = false, activeTargetIp = "192.168.1.218", isActiveTargetReachable = true))
        assertTrue(WirelessTvCastEngine.shouldShowTvPickerBeforeCast(askEveryTime = false, activeTargetIp = "192.168.1.218", isActiveTargetReachable = false))
    }

    @Test
    fun smartPersistentSession_autoRelocatesAfterRebootAndSupportsZeroAppTvs() {
        // 1. Chọn 1 lần duy nhất -> giữ suốt phiên (0 popup ở các lần bấm tiếp theo!)
        assertTrue(
            WirelessTvCastEngine.shouldPromptTvPickerOnAction(
                isSessionLocked = false,
                activeTargetIp = "192.168.1.218",
                isActiveTargetReachable = true
            )
        )
        assertTrue(
            !WirelessTvCastEngine.shouldPromptTvPickerOnAction(
                isSessionLocked = true,
                activeTargetIp = "192.168.1.218",
                isActiveTargetReachable = true
            )
        )
        assertTrue(
            !WirelessTvCastEngine.shouldPromptTvPickerOnAction(
                isSessionLocked = true,
                activeTargetIp = "127.0.0.1",
                isActiveTargetReachable = false
            )
        )
        assertTrue(
            WirelessTvCastEngine.shouldPromptTvPickerOnAction(
                isSessionLocked = true,
                activeTargetIp = "192.168.1.218",
                isActiveTargetReachable = false
            )
        )

        // 2. Tự tìm lại đúng Tivi sau khi khởi động lại dù Router cấp IP DHCP mới (khớp theo UDN hoặc Tên Tivi)
        val discoveredAfterReboot = listOf(
            WirelessTvCastEngine.WirelessTvDevice(
                ip = "192.168.1.55",
                name = "SHIELD",
                duyTvOnline = true,
                googleCastReady = true,
                udn = "uuid:shield-pro-2026"
            ),
            WirelessTvCastEngine.WirelessTvDevice(
                ip = "192.168.1.88",
                name = "AQUOS-4KTVX17",
                duyTvOnline = true,
                googleCastReady = true
            )
        )
        val relocatedByUdn = WirelessTvCastEngine.relocateSavedTvOnLan(
            savedIp = "192.168.1.218",
            savedFriendlyName = "SHIELD TV",
            savedUdn = "uuid:shield-pro-2026",
            discovered = discoveredAfterReboot
        )
        assertNotNull(relocatedByUdn)
        assertEquals("192.168.1.55", relocatedByUdn!!.ip)

        val relocatedByName = WirelessTvCastEngine.relocateSavedTvOnLan(
            savedIp = "192.168.1.170",
            savedFriendlyName = "Tivi SHARP",
            savedUdn = "",
            discovered = discoveredAfterReboot
        )
        assertNotNull(relocatedByName)
        assertEquals("192.168.1.88", relocatedByName!!.ip)

        // 3. Zero-App Smart TV (không cài DuyTV): DIAL YouTube ID + SSDP Application-URL + UDN + HLS M3U Resolver
        assertEquals("LXb3EKWsInQ", ZeroAppTvCasterEngine.extractYouTubeVideoId("https://www.youtube.com/watch?v=LXb3EKWsInQ&t=10s"))
        assertEquals("ChOhcHD8fBA", ZeroAppTvCasterEngine.extractYouTubeVideoId("https://youtu.be/ChOhcHD8fBA"))
        assertEquals("dQw4w9WgXcQ", ZeroAppTvCasterEngine.extractYouTubeVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertNull(ZeroAppTvCasterEngine.extractYouTubeVideoId("https://example.com/live.m3u8"))

        val dialPkt = "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.150:8008/ssdp/device-desc.xml\r\nApplication-URL: http://192.168.1.150:8008/apps/\r\n\r\n"
        assertEquals("http://192.168.1.150:8008/apps", ZeroAppTvCasterEngine.parseSsdpApplicationUrlHeader(dialPkt))

        val upnpWithUdn = """
            <root><device><friendlyName>LG OLED65C4</friendlyName><UDN>uuid:lg-c4-zeroapp</UDN><serviceList>
              <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/AVTransport/ctrl</controlURL></service>
            </serviceList></device></root>
        """.trimIndent()
        val parsedLg = ZeroAppTvCasterEngine.parseUpnpDescriptionXml(upnpWithUdn, "http://192.168.1.199:1400/desc.xml")
        assertNotNull(parsedLg)
        assertEquals("uuid:lg-c4-zeroapp", parsedLg!!.udn)

        val sampleM3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="vtv1_hd",VTV1 HD
            https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8
            #EXTINF:-1 tvg-id="vtv3_hd",VTV3 HD
            https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv3/master.m3u8
        """.trimIndent()
        val streams = ZeroAppTvCasterEngine.parseCleanM3uStreams(sampleM3u)
        assertEquals(2, streams.size)
        val matchedVtv3 = ZeroAppTvCasterEngine.matchStreamFromCatalog("mở kênh vtv3", streams)
        assertNotNull(matchedVtv3)
        assertTrue(matchedVtv3!!.streamUrl.contains("/vtv3/master.m3u8"))

        val hlsSoap = WirelessTvCastEngine.buildDlnaSetAvTransportEnvelope("http://192.168.1.114:8899/proxy?url=test.m3u8", "VTV3 HD")
        assertTrue(hlsSoap.contains("application/vnd.apple.mpegurl"))
    }

    @Test
    fun v350_wakeWordClippedOnset_fastPartialCommit_andYouTubeLiveCatalogWork() {
        // 1. Bắt trọn cả trường hợp mất 40ms phụ âm đầu ("Âm ơi" / "Năm ơi" -> "Lâm ơi"), nhưng KHÔNG kích hoạt nhầm chữ đơn "năm"/"âm"
        assertTrue(DuyAiBrainEngine.containsWakeWord("Âm ơi mở VTV3", "Lâm"))
        assertTrue(DuyAiBrainEngine.containsWakeWord("Năm ơi", "Lâm"))
        assertTrue(!DuyAiBrainEngine.containsWakeWord("hôm nay năm giờ chiều", "Lâm"))
        assertEquals("mở VTV3", DuyAiBrainEngine.stripWakeWord("Âm ơi mở VTV3", "Lâm"))

        // 2. Chốt sớm Partial chuẩn DuyTV (<0.4s cho câu lệnh hoàn chỉnh, 650ms cho lời gọi đánh thức) thay vì treo chờ im lặng
        assertEquals(650L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("Lâm ơi", "Lâm", inFollowUpWindow = false))
        assertEquals(380L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("Lâm ơi mở VTV3", "Lâm", inFollowUpWindow = false))
        assertEquals(380L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("mở SCTV14", "Lâm", inFollowUpWindow = true))
        assertEquals(-1L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("trời mưa to quá", "Lâm", inFollowUpWindow = false))

        // 3. Phân loại mở DuyTV / mở YouTube TV / tìm video YouTube thực tế bằng giọng nói
        val openDuyTv = DuyAiBrainEngine.classifyIntent("Lâm ơi mở DuyTV", emptyList(), "Lâm")
        assertTrue(openDuyTv is DuyAiBrainEngine.AiDispatchResult.OpenTvApp && openDuyTv.target == "duytv")

        val openYtApp = DuyAiBrainEngine.classifyIntent("Lâm ơi mở YouTube", emptyList(), "Lâm")
        assertTrue(openYtApp is DuyAiBrainEngine.AiDispatchResult.OpenTvApp && openYtApp.target == "youtube")

        val searchYt = DuyAiBrainEngine.classifyIntent("Lâm ơi mở nhạc Bolero trữ tình trên YouTube", emptyList(), "Lâm")
        assertTrue(searchYt is DuyAiBrainEngine.AiDispatchResult.SearchAndPlayYouTube && searchYt.query.contains("Bolero"))

        // 4. Parse ytInitialData từ trang kết quả YouTube thật (kể cả khi tiêu đề chứa ký tự đặc biệt ";</script>")
        val fakeYtHtml = """
            <html><body><script>var ytInitialData = {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"itemSectionRenderer":{"contents":[
              {"videoRenderer":{"videoId":"AbCdEfGh123","title":{"runs":[{"text":"Thời sự 19h hôm nay ;</script> VTV1"}]},"ownerText":{"runs":[{"text":"VTV24"}]},"lengthText":{"simpleText":"45:12"},"shortViewCountText":{"simpleText":"120 N lượt xem"}}},
              {"videoRenderer":{"videoId":"ZyXwVuTs987","title":{"simpleText":"Liên Khúc Bolero 4K"},"longBylineText":{"runs":[{"text":"Nhạc Vàng"}]},"lengthText":{"simpleText":"1:15:00"}}}
            ]}}}}};</script></body></html>
        """.trimIndent()
        val parsedVideos = YouTubeAndLiveTvCatalogEngine.parseYtInitialDataVideos(fakeYtHtml)
        assertEquals(2, parsedVideos.size)
        assertEquals("AbCdEfGh123", parsedVideos[0].videoId)
        assertTrue(parsedVideos[0].title.contains("Thời sự 19h hôm nay"))
        assertEquals("VTV24", parsedVideos[0].channelTitle)
        assertEquals("45:12", parsedVideos[0].durationBadge)
        assertEquals("https://www.youtube.com/watch?v=ZyXwVuTs987", parsedVideos[1].watchUrl)

        // 5. Parse danh mục kênh truyền hình đầy đủ (loại bỏ dòng Dự Phòng trùng lặp, gom nhóm chuẩn Android TV)
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="vtv1" group-title="VTV Quốc Gia",VTV1 HD
            https://example.com/vtv1.m3u8
            #EXTINF:-1 tvg-id="vtv1_bk" group-title="VTV Quốc Gia",VTV1 HD (Dự Phòng)
            https://example.com/vtv1_bk.m3u8
            #EXTINF:-1 tvg-id="sctv14" group-title="Truyền Hình SCTV",SCTV14 HD
            https://example.com/sctv14.m3u8
        """.trimIndent()
        val catalog = YouTubeAndLiveTvCatalogEngine.parseFullM3uCatalog(m3u)
        assertEquals(2, catalog.size)
        assertEquals("VTV1 HD", catalog[0].title)
        assertEquals("SCTV14 HD", catalog[1].title)
        assertEquals("mở kênh SCTV14", catalog[1].command)
    }

    @Test
    fun v360_usbSyncAndPowerOffDisconnectAndExitVoiceIntents_workCleanly() {
        // 1. Đồng bộ usb_tethering_enabled + tắt tự chia sẻ khi cắm cáp (keepAutoShareOnPlug = false)
        val offNoAuto = DuyBoxHardwareCore.buildUsbTetherToggleCommand(enable = false, keepAutoShareOnPlug = false)
        assertTrue(offNoAuto.contains("usb_tethering_enabled 0"))
        assertTrue(offNoAuto.contains("setScreenUnlockedFunctions mtp"))
        assertTrue(offNoAuto.contains("setFunctions mtp"))

        val onWithAuto = DuyBoxHardwareCore.buildUsbTetherToggleCommand(enable = true, keepAutoShareOnPlug = true)
        assertTrue(onWithAuto.contains("usb_tethering_enabled 1"))
        assertTrue(onWithAuto.contains("setScreenUnlockedFunctions rndis"))
        assertTrue(onWithAuto.contains("setFunctions rndis"))
        assertTrue(DuyBoxHardwareCore.isRndisInUsbConfig("ncm,adb"))

        // 2. Giọng nói "Lâm ơi tắt hết" / "tắt tivi và tắt app" / "tắt box" / "ngắt đường truyền" / "thoát ứng dụng"
        val offBox = DuyAiBrainEngine.classifyIntent("Lâm ơi tắt box", emptyList(), "Lâm")
        assertTrue(offBox is DuyAiBrainEngine.AiDispatchResult.TvPower && !offBox.turnOn)

        val shutdownAll = DuyAiBrainEngine.classifyIntent("Lâm ơi tắt app và tivi", emptyList(), "Lâm")
        assertTrue(
            shutdownAll is DuyAiBrainEngine.AiDispatchResult.DisconnectOrExit &&
                shutdownAll.powerOffTv &&
                shutdownAll.exitApp
        )

        val disconnect = DuyAiBrainEngine.classifyIntent("Lâm ơi ngắt đường truyền", emptyList(), "Lâm")
        assertTrue(
            disconnect is DuyAiBrainEngine.AiDispatchResult.DisconnectOrExit &&
                disconnect.powerOffTv &&
                !disconnect.exitApp
        )

        val exitOnly = DuyAiBrainEngine.classifyIntent("Lâm ơi thoát ứng dụng", emptyList(), "Lâm")
        assertTrue(
            exitOnly is DuyAiBrainEngine.AiDispatchResult.DisconnectOrExit &&
                !exitOnly.powerOffTv &&
                exitOnly.exitApp
        )

        // 3. v4.0.0: Trích xuất chuẩn URL chia sẻ từ app YouTube thật của điện thoại (Share -> Chiếu lên Tivi DuyBox)
        assertEquals(
            "https://youtu.be/LXb3EKWsInQ?si=abc123XYZ",
            WirelessTvCastEngine.extractFirstHttpUrl("Xem video 4K cực nét https://youtu.be/LXb3EKWsInQ?si=abc123XYZ.")
        )
        assertEquals(
            "https://www.youtube.com/live/ZyXwVuTs987?feature=share",
            WirelessTvCastEngine.extractFirstHttpUrl("Thời sự VTV1 trực tiếp: https://www.youtube.com/live/ZyXwVuTs987?feature=share")
        )
        assertNull(WirelessTvCastEngine.extractFirstHttpUrl("Không có đường dẫn http nào"))

        // 4. v4.0.2: Không gán nhầm Loa Bose Soundbar (nhận IP DHCP .170) thành Tivi SHARP (.169)
        assertEquals("Bose Smart Ultra Soundbar", WirelessTvCastEngine.friendlyTvName("192.168.1.170", "Bose Smart Ultra Soundbar"))
        assertTrue(WirelessTvCastEngine.isAudioOnlyCastDevice("Bose Smart Ultra Soundbar"))
        assertEquals("Tivi SHARP", WirelessTvCastEngine.friendlyTvName("192.168.1.169", "DuyTV (Tivi Sharp)"))

        // 5. v4.0.3: AdbLanPowerClient (RSA-2048 PKCS#1 v1.5 SHA-1 AUTH_SIGNATURE + 524-byte LE RSAPublicKey + KEYCODE_SLEEP 223)
        val kpg = java.security.KeyPairGenerator.getInstance("RSA")
        kpg.initialize(java.security.spec.RSAKeyGenParameterSpec(2048, java.security.spec.RSAKeyGenParameterSpec.F4))
        val kp = kpg.generateKeyPair()
        val priv = kp.private as java.security.interfaces.RSAPrivateKey
        val pub = kp.public as java.security.interfaces.RSAPublicKey

        val token20 = ByteArray(20) { (it * 7 + 3).toByte() }
        val sig256 = com.duytv.duybox.engine.AdbLanPowerClient.signAdbAuthToken(priv, token20)
        assertEquals(256, sig256.size)
        val verifiedEb = java.math.BigInteger(1, sig256).modPow(pub.publicExponent, pub.modulus).toByteArray()
        // BigInteger strips leading 0x00, so verifiedEb[0] == 0x01 and last 20 bytes == token20
        assertEquals(0x01.toByte(), verifiedEb[0])
        assertTrue(verifiedEb.copyOfRange(verifiedEb.size - 20, verifiedEb.size).contentEquals(token20))

        val pub524 = com.duytv.duybox.engine.AdbLanPowerClient.encodeAndroidRsaPublicKeyBytes(pub)
        assertEquals(524, pub524.size)
        val pubBuf = java.nio.ByteBuffer.wrap(pub524).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, pubBuf.int)
        pubBuf.position(520)
        assertEquals(65537, pubBuf.int)

        val openPkt = com.duytv.duybox.engine.AdbLanPowerClient.buildAdbPacketBytes(
            com.duytv.duybox.engine.AdbLanPowerClient.A_OPEN,
            1,
            0,
            "shell:input keyevent 223\u0000".toByteArray(Charsets.US_ASCII)
        )
        assertEquals(24 + 25, openPkt.size)
        assertEquals(android.view.KeyEvent.KEYCODE_SLEEP, com.duytv.duybox.engine.AdbLanPowerClient.mapDpadNameToKeyCode("SLEEP"))
        assertEquals(android.view.KeyEvent.KEYCODE_WAKEUP, com.duytv.duybox.engine.AdbLanPowerClient.mapDpadNameToKeyCode("WAKEUP"))
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, com.duytv.duybox.engine.AdbLanPowerClient.mapDpadNameToKeyCode("PLAY_PAUSE"))

        // 6. v4.1.0: Google Android TV Remote v2 (X.509 v3 DER + SHA-256 PIN Secret + Protobuf) & Live Hub Sync
        val certDer = com.duytv.duybox.engine.AtvRemoteV2Client.generateSelfSignedCertDer(kp, "atvremote")
        val parsedCert = java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(java.io.ByteArrayInputStream(certDer)) as java.security.cert.X509Certificate
        parsedCert.verify(kp.public)
        assertTrue(parsedCert.subjectX500Principal.name.contains("atvremote"))

        // Tạo PIN hợp lệ theo chuẩn Google TV Remote v2 (2 ký tự đầu = byte[0] của SHA-256, 4 ký tự sau = nonce)
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.update(com.duytv.duybox.engine.AtvRemoteV2Client.positiveBigIntToUnsignedBytes(pub.modulus))
        md.update(com.duytv.duybox.engine.AtvRemoteV2Client.positiveBigIntToUnsignedBytes(pub.publicExponent))
        md.update(com.duytv.duybox.engine.AtvRemoteV2Client.positiveBigIntToUnsignedBytes(pub.modulus))
        md.update(com.duytv.duybox.engine.AtvRemoteV2Client.positiveBigIntToUnsignedBytes(pub.publicExponent))
        md.update(byteArrayOf(0x3A.toByte(), 0xF1.toByte()))
        val expectedDigest = md.digest()
        val firstHex = String.format(java.util.Locale.US, "%02X", expectedDigest[0].toInt() and 0xFF)
        val validPin = "${firstHex}3AF1"
        val computedSecret = com.duytv.duybox.engine.AtvRemoteV2Client.computePairingSecretHash(
            pub.modulus, pub.publicExponent, pub.modulus, pub.publicExponent, validPin
        )
        assertNotNull(computedSecret)
        assertTrue(expectedDigest.contentEquals(computedSecret!!))
        val wrongFirstHex = if (firstHex == "00") "FF" else "00"
        val invalidPin = "${wrongFirstHex}3AF1"
        assertNull(
            com.duytv.duybox.engine.AtvRemoteV2Client.computePairingSecretHash(
                pub.modulus, pub.publicExponent, pub.modulus, pub.publicExponent, invalidPin
            )
        )

        val protoChunk = com.duytv.duybox.engine.AtvRemoteV2Client.encodeFieldString(1, "atvremote") +
            com.duytv.duybox.engine.AtvRemoteV2Client.encodeFieldVarint(2, 200L)
        val fields = com.duytv.duybox.engine.AtvRemoteV2Client.parseProtoFields(protoChunk)
        assertEquals(2, fields.size)
        assertEquals("atvremote", String(fields[0].bytesValue, Charsets.UTF_8))
        assertEquals(200L, fields[1].varintValue)

        val hubJson = """
            {
              "status":"ok",
              "continue_watching":[{"slug":"mai-2024","title":"Mai 4K","episode":"Full HD","stream_url":"https://cdn.example.com/mai.m3u8","position_ms":750000,"duration_ms":1500000}],
              "live_matches":[{"id":"m1","home":"Việt Nam","away":"Thái Lan","kickoff":"20:00","tournament":"ASEAN Cup","status_label":"🔴 LIVE H1","is_live":true,"commentator":"BLV Giàng A Phò","stream_url":"https://live.example.com/match.m3u8"}]
            }
        """.trimIndent()
        val parsedHub = com.duytv.duybox.engine.DuyTvLiveSyncEngine.parseDuyTvLiveHubJson(hubJson)
        assertEquals(1, parsedHub.continueWatching.size)
        assertEquals("12:30", parsedHub.continueWatching[0].resumeTimeBadge)
        assertEquals(0.5f, parsedHub.continueWatching[0].progressFraction, 0.01f)
        assertEquals(1, parsedHub.liveMatches.size)
        assertEquals("Việt Nam", parsedHub.liveMatches[0].homeTeam)

        // 7. v4.1.1: Chuẩn hóa giọng nói tự nhiên chuẩn DuyTV ("Em hãy mở đài Vĩnh Long cho anh", "Em hãy mở phim lẻ cho anh"),
        // chặn 100% tiếng nói chuyện phòng khách & định tuyến TTS ra loa thật khi scrcpy chiếm remote_submix!
        assertEquals(
            "mở đài vĩnh long",
            DuyAiBrainEngine.normalizePoliteTvCommand("Em hãy mở đài Vĩnh Long cho anh", "Lâm")
        )
        assertEquals(
            "mở đài vĩnh long",
            DuyAiBrainEngine.normalizePoliteTvCommand("ở đài Vĩnh Long cho anh", "Lâm")
        )
        assertEquals(
            "mở phim lẻ",
            DuyAiBrainEngine.normalizePoliteTvCommand("Em hãy mở phim lẻ cho anh nhé", "Lâm")
        )
        assertEquals(
            "tăng âm lượng lên 50",
            DuyAiBrainEngine.normalizePoliteTvCommand("Lâm ơi em hãy tăng âm lượng lên 50 giúp anh", "Lâm")
        )

        // Nhận diện khẩu lệnh TV trực tiếp không cần lặp lại "Lâm ơi" (<0.4s)
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Em hãy mở đài Vĩnh Long cho anh", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Em hãy mở phim lẻ cho anh", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Mở VTV3", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Tăng âm lượng lên 50", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Tắt tivi", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Em ơi", "Lâm"))
        assertEquals(380L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("Em hãy mở đài Vĩnh Long cho anh", "Lâm", inFollowUpWindow = false))
        assertEquals(380L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("Em hãy mở phim lẻ cho anh", "Lâm", inFollowUpWindow = false))

        // Chặn 100% hội thoại đời thường trong phòng (từ logcat thực tế Z Flip5) -> 0 kích hoạt nhầm!
        assertTrue(!DuyAiBrainEngine.isDirectTvVoiceIntent("ở đứa nào ăn cái này không dẹp vậy", "Lâm"))
        assertTrue(!DuyAiBrainEngine.isDirectTvVoiceIntent("mở cửa phòng khách ra cho thoáng", "Lâm"))
        assertTrue(!DuyAiBrainEngine.isDirectTvVoiceIntent("tắt đèn bàn ăn đi con", "Lâm"))
        assertTrue(!DuyAiBrainEngine.isDirectTvVoiceIntent("Em", "Lâm"))
        assertEquals(-1L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("ở đứa nào ăn cái này không dẹp vậy", "Lâm", inFollowUpWindow = false))

        // Định tuyến classifyIntent chuẩn xác
        val vlIntent = DuyAiBrainEngine.classifyIntent("Em hãy mở đài Vĩnh Long cho anh", emptyList(), "Lâm")
        assertTrue(vlIntent is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv && vlIntent.command == "mở đài vĩnh long")
        val emOiGreet = DuyAiBrainEngine.classifyIntent("Em ơi", emptyList(), "Lâm")
        assertTrue(emOiGreet is DuyAiBrainEngine.AiDispatchResult.WakeGreeting && emOiGreet.wakeName == "Lâm")
        assertEquals(
            "Dạ, đang mở đài vĩnh long trên SHIELD TV ạ.",
            VoiceAntiNoiseBridge.buildNaturalSpokenConfirmation("mở đài vĩnh long", "SHIELD TV", ok = true)
        )

        // Vượt rào scrcpy (TYPE_REMOTE_SUBMIX) phát ra loa thật khi máy ở chế độ Chuông bình thường, tôn trọng chế độ Im lặng/Rung
        assertTrue(
            VoiceAntiNoiseBridge.shouldBypassRemoteSubmixForTts(
                outputDeviceTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_REMOTE_SUBMIX),
                ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL,
                musicVolume = 7,
                alarmVolume = 11
            )
        )
        assertTrue(
            !VoiceAntiNoiseBridge.shouldBypassRemoteSubmixForTts(
                outputDeviceTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_REMOTE_SUBMIX),
                ringerMode = android.media.AudioManager.RINGER_MODE_SILENT,
                musicVolume = 7,
                alarmVolume = 11
            )
        )
        assertTrue(
            !VoiceAntiNoiseBridge.shouldBypassRemoteSubmixForTts(
                outputDeviceTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL,
                musicVolume = 10,
                alarmVolume = 11
            )
        )

        // 8. v4.2.0: Phối hợp AI & Google Gemini trên điện thoại (2 chiều) + Ngữ cảnh đời sống 0ms + Đa mệnh đề liên tiếp
        assertTrue(DuyAiBrainEngine.classifyIntent("Em hãy mở Gemini cho anh") is DuyAiBrainEngine.AiDispatchResult.LaunchPhoneGeminiLive)
        assertTrue(DuyAiBrainEngine.classifyIntent("Gemini Live") is DuyAiBrainEngine.AiDispatchResult.LaunchPhoneGeminiLive)

        val askGem = DuyAiBrainEngine.classifyIntent("Lâm ơi hỏi Gemini phim Mai nói về nội dung gì")
        assertTrue(askGem is DuyAiBrainEngine.AiDispatchResult.AskPhoneGemini && askGem.question.contains("phim Mai"))

        val smartQ = DuyAiBrainEngine.classifyIntent("Lâm ơi gợi ý cho anh phim hành động nào hay tối nay")
        assertTrue(smartQ is DuyAiBrainEngine.AiDispatchResult.ContextualSmartQuery)

        // Ngữ cảnh đời sống tự nhiên 0ms không cần lệnh cứng
        val tooLoud = DuyAiBrainEngine.classifyIntent("Lâm ơi hơi ồn")
        assertTrue(tooLoud is DuyAiBrainEngine.AiDispatchResult.TvVolume && tooLoud.delta < 0)

        val babySleep = DuyAiBrainEngine.classifyIntent("Lâm ơi con đang ngủ")
        assertTrue(babySleep is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv && babySleep.command == "âm lượng 15")

        val newsCmd = DuyAiBrainEngine.classifyIntent("Bật thời sự")
        assertTrue(newsCmd is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv && newsCmd.command == "mở kênh vtv1")

        val watchedEp = DuyAiBrainEngine.classifyIntent("Lâm ơi tập này coi rồi")
        assertTrue(watchedEp is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv && watchedEp.command == "tập tiếp")

        val footballAsk = DuyAiBrainEngine.classifyIntent("Hôm nay có trận bóng đá nào không")
        assertTrue(footballAsk is DuyAiBrainEngine.AiDispatchResult.LiveFootballAdvisor && !footballAsk.autoPlayLive)

        val footballPlay = DuyAiBrainEngine.classifyIntent("Em hãy mở trận đang đá cho anh")
        assertTrue(footballPlay is DuyAiBrainEngine.AiDispatchResult.LiveFootballAdvisor && footballPlay.autoPlayLive)

        val resumeMovie = DuyAiBrainEngine.classifyIntent("Em hãy mở tiếp phim đang xem dở cho anh")
        assertTrue(resumeMovie is DuyAiBrainEngine.AiDispatchResult.ResumeContinueWatching)

        val multiClause = DuyAiBrainEngine.classifyIntent("Lâm ơi nhỏ tiếng xuống rồi mở đài Vĩnh Long cho anh")
        assertTrue(multiClause is DuyAiBrainEngine.AiDispatchResult.MultiStepCommands && multiClause.steps.size == 2)

        // Giải mã văn bản Chia sẻ ngược từ App Google Gemini -> DuyBox -> Tivi
        val geminiSharedText = """
            Dưới đây là 2 bộ phim kiếm hiệp kinh điển bạn nên xem tối nay hoặc xem thời sự trên VTV1:
            1. **Thiên Long Bát Bộ** - Siêu phẩm võ thuật Kim Dung.
            2. “Thần Điêu Đại Hiệp” - Tình cảm lãng mạn.
        """.trimIndent()
        val suggestions = com.duytv.duybox.engine.PhoneGeminiBridgeEngine.parseSharedGeminiResponse(geminiSharedText)
        assertEquals(3, suggestions.size)
        assertEquals("mở kênh vtv1", suggestions[0].commandOrQuery)
        assertEquals("mở phim Thiên Long Bát Bộ", suggestions[1].commandOrQuery)
        assertEquals("mở phim Thần Điêu Đại Hiệp", suggestions[2].commandOrQuery)

        // Giải mã JSON đa hành động của Gemini 2.5 Brain
        val brainDecision = com.duytv.duybox.engine.PhoneGeminiBridgeEngine.parseGeminiBrainJson(
            """```json
            {"action":"multi","tts_reply":"Dạ em hạ âm lượng và mở VTV3 ngay ạ","actions":[{"action":"set_volume_percent","target":"20"},{"action":"play_tv","query":"VTV3"}]}
            ```"""
        )
        assertNotNull(brainDecision)
        assertEquals(2, brainDecision!!.subActions.size)
        assertEquals("VTV3", brainDecision.subActions[1].query)
        assertEquals("http://192.168.1.239:8100/v1/chat/completions", com.duytv.duybox.engine.PhoneGeminiBridgeEngine.normalizeLanAiUrl("192.168.1.239:8100"))

        // 9. v4.2.1: Chặn tuyệt đối bẫy âm "làm" ("làm việc", "làm sao") từ loa Tivi bị nhận nhầm thành tên trợ lý "Lâm"!
        assertTrue(
            !DuyAiBrainEngine.containsWakeWord(
                "ở trường nào cũng có một người đam mê công nghệ như thế này trong chẳng khác nào đã làm việc ở my phone shop suốt 40",
                "Lâm"
            )
        )
        assertTrue(!DuyAiBrainEngine.containsWakeWord("Hôm nay anh đi làm việc về muộn", "Lâm"))
        assertTrue(!DuyAiBrainEngine.containsWakeWord("Làm sao bán được nha", "Lâm"))
        assertTrue(!DuyAiBrainEngine.containsWakeWord("lam viec o my phone shop suot 40", "Lâm"))

        // Vẫn bắt chuẩn 100% khi Anh Duy gọi "Lâm ơi" (kể cả khi trước đó có vài chữ tạp âm TV lọt vào mic như log thực tế 22:00:33!)
        assertTrue(DuyAiBrainEngine.containsWakeWord("gà ơi tao xin lỗi Lâm ơi hãy mở đài HTV9", "Lâm"))
        assertEquals(
            "mở đài htv9",
            DuyAiBrainEngine.normalizePoliteTvCommand("gà ơi tao xin lỗi Lâm ơi hãy mở đài HTV9", "Lâm")
        )
        assertTrue(DuyAiBrainEngine.containsWakeWord("Lâm mở VTV3", "Lâm"))
        assertEquals("mở VTV3", DuyAiBrainEngine.stripWakeWord("Lâm mở VTV3", "Lâm"))

        // 10. v4.2.2: Toàn bộ 6 ca thực tế từ logcat 22:23–22:29 của Anh Duy:
        // (a) "mở màn hình chính YouTube" / "trang chủ YouTube" -> OpenTvApp("youtube") (0 bị nhầm sang SystemAction HOME!)
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("mở màn hình chính YouTube", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("vào trang chủ YouTube", "Lâm"))
        val ytHome1 = DuyAiBrainEngine.classifyIntent("mở màn hình chính YouTube", emptyList(), "Lâm")
        assertTrue(ytHome1 is DuyAiBrainEngine.AiDispatchResult.OpenTvApp && ytHome1.target == "youtube")
        val ytHome2 = DuyAiBrainEngine.classifyIntent("Lâm ơi vào trang chủ YouTube cho anh", emptyList(), "Lâm")
        assertTrue(ytHome2 is DuyAiBrainEngine.AiDispatchResult.OpenTvApp && ytHome2.target == "youtube")

        // (b) Khôi phục chữ "mở" bị nuốt khi có hậu tố cầu khiến rõ ràng ("YouTube cho anh", "đài Đồng Tháp cho anh", "HTV9 cho anh"),
        // nhưng TUYỆT ĐỐI KHÔNG tự chèn "mở" vào câu lệnh "tắt" hoặc câu thoại nền TV!
        assertEquals("mở youtube", DuyAiBrainEngine.normalizePoliteTvCommand("YouTube cho anh", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("YouTube cho anh", "Lâm"))
        val ytRecovered = DuyAiBrainEngine.classifyIntent("YouTube cho anh", emptyList(), "Lâm")
        assertTrue(ytRecovered is DuyAiBrainEngine.AiDispatchResult.OpenTvApp && ytRecovered.target == "youtube")
        assertEquals("mở đài đồng tháp", DuyAiBrainEngine.normalizePoliteTvCommand("đài Đồng Tháp cho anh", "Lâm"))
        assertEquals("mở htv9", DuyAiBrainEngine.normalizePoliteTvCommand("HTV9 cho anh", "Lâm"))
        assertEquals("tắt tivi", DuyAiBrainEngine.normalizePoliteTvCommand("tắt tivi cho anh", "Lâm"))
        assertTrue(!DuyAiBrainEngine.isDirectTvVoiceIntent("còn nhớ lúc trước không cho", "Lâm"))

        // (c) Câu dẫn ngắt nhịp ("Em hãy", "Lâm ơi hãy") & chống cắt cụt hư từ cuối ("Em hãy mở đài Vĩnh Long cho") + mảnh cụt ("đài", "còn 33")
        assertTrue(DuyAiBrainEngine.isBarePoliteLeadIn("Em hãy", "Lâm"))
        assertTrue(DuyAiBrainEngine.isBarePoliteLeadIn("Lâm ơi hãy", "Lâm"))
        assertEquals(1400L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("Em hãy", "Lâm", inFollowUpWindow = false))
        assertEquals("mở đài vĩnh long", DuyAiBrainEngine.normalizePoliteTvCommand("Em hãy mở đài Vĩnh Long cho", "Lâm"))
        assertEquals(1150L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("Em hãy mở đài Vĩnh Long cho", "Lâm", inFollowUpWindow = false))
        assertEquals(1150L, SilentWakeEarEngine.computePartialEarlyCommitDelayMs("đài", "Lâm", inFollowUpWindow = true))
        assertTrue(DuyAiBrainEngine.isDanglingOrEchoFragment("đài", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDanglingOrEchoFragment("còn 33", "Lâm"))
        assertTrue(!DuyAiBrainEngine.isDanglingOrEchoFragment("Mở VTV3", "Lâm"))

        // (d) Câu hỏi bóng đá tự nhiên không có chữ "trận" ("Hôm nay có bóng đá gì không", "Hôm nay có đá banh không") vs lệnh "Mở bóng đá"
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Hôm nay có bóng đá gì không", "Lâm"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("Hôm nay có đá banh không", "Lâm"))
        val fbNatural1 = DuyAiBrainEngine.classifyIntent("Hôm nay có bóng đá gì không", emptyList(), "Lâm")
        assertTrue(fbNatural1 is DuyAiBrainEngine.AiDispatchResult.LiveFootballAdvisor && !fbNatural1.autoPlayLive)
        val fbNatural2 = DuyAiBrainEngine.classifyIntent("Hôm nay có đá banh không", emptyList(), "Lâm")
        assertTrue(fbNatural2 is DuyAiBrainEngine.AiDispatchResult.LiveFootballAdvisor && !fbNatural2.autoPlayLive)
        val openFb = DuyAiBrainEngine.classifyIntent("Mở bóng đá", emptyList(), "Lâm")
        assertTrue(openFb is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv)

        // (e) TTS tự làm sạch Emoji & tính timeout động cho câu trả lời dài (>6s) để 0 bao giờ mở mic sớm tự thu giọng của chính mình
        val cleanTts = VoiceAntiNoiseBridge.sanitizeTextForTts("Al Ain gặp Al-Sadd (⏳ CÒN 33:15); 🔴 LIVE H1")
        assertTrue(!cleanTts.contains("⏳") && !cleanTts.contains("🔴"))
        val longTimeout = VoiceAntiNoiseBridge.computeTtsSafetyTimeoutMs(
            "Dạ, hôm nay có 7 trận: Al Taawon gặp Al-Faisaly (đang đá hiệp 1); Al Ain gặp Al-Sadd (còn 33:15); Kasimpasa gặp Fenerbahce (còn 01h 33p). Anh nói mở trận đang đá để em chiếu lên SHIELD TV nhé."
        )
        assertTrue(longTimeout >= 18_000L)

        // (f) Điều khiển giọng nói 24/7 ngay cả khi TẮT MÀN HÌNH điện thoại (`isUiForeground = false`) miễn đang giữ phiên Tivi Wi-Fi (`isWifiSessionActive = true`),
        // và tự nhả 100% Micro khi đã ngắt Tivi + rời app (`isUiForeground = false, isWifiSessionActive = false`)!
        assertTrue(
            VoiceAntiNoiseBridge.shouldKeepGlobalVoiceLoopRunning(
                hasRecordPermission = true,
                isManualCaptureActive = false,
                canRunContinuousWake = true,
                isUiForeground = false, // Đã tắt màn hình điện thoại!
                isWifiSessionActive = true // Đang truyền / nối Tivi Wi-Fi!
            )
        )
        assertTrue(
            !VoiceAntiNoiseBridge.shouldKeepGlobalVoiceLoopRunning(
                hasRecordPermission = true,
                isManualCaptureActive = false,
                canRunContinuousWake = true,
                isUiForeground = false, // Tắt màn hình
                isWifiSessionActive = false, // Đã ngắt đường truyền Tivi
                is24x7StandbyArmed = false // Đã đóng app / tắt trực 24/24 -> nhả sạch Mic 100%!
            )
        )
        assertTrue(
            VoiceAntiNoiseBridge.shouldKeepGlobalVoiceLoopRunning(
                hasRecordPermission = true,
                isManualCaptureActive = false,
                canRunContinuousWake = true,
                isUiForeground = false, // Tắt màn hình điện thoại
                isWifiSessionActive = false, // Tivi đang tắt Standby
                is24x7StandbyArmed = true // Bật app trực 24/24 chờ Anh Duy gọi "Lâm ơi bật tivi"!
            )
        )
        assertTrue(
            !VoiceAntiNoiseBridge.shouldKeepGlobalVoiceLoopRunning(
                hasRecordPermission = true,
                isManualCaptureActive = true, // Đang bấm nút Mic thủ công -> nhường Mic 100%!
                canRunContinuousWake = true,
                isUiForeground = true,
                isWifiSessionActive = true,
                is24x7StandbyArmed = true
            )
        )

        // (g) Khi màn hình điện thoại ĐANG TẮT (`isScreenInteractive = false`), BẮT BUỘC phải gọi đúng tên "Lâm ơi" mới đánh thức
        // (chặn 100% câu không có tên "Lâm ơi" trong suốt 24/24), sau khi đã thưa "Dạ, Lâm nghe ạ!" (`inFollowUp = true`) thì nói tự do!
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "Lâm ơi",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false
            )
        )
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "Lâm ơi mở đài Vĩnh Long cho anh",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false
            )
        )
        assertTrue(
            !DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "Em hãy mở đài Vĩnh Long cho anh",
                customWakeName = "Lâm",
                isScreenInteractive = false, // Tắt máy mà không gọi đúng tên "Lâm ơi" -> không tự nhảy!
                inFollowUp = false
            )
        )
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "Em hãy mở đài Vĩnh Long cho anh",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = true // Ngay sau khi đã gọi "Lâm ơi" đánh thức -> nhận lệnh nối tiếp mượt 100%!
            )
        )
        // 11. v4.3.0: Zero-App Universal Google Cast v2 (:8009 CC1AD845 + YouTube Lounge 233637DE) & CORS/HLS Key Proxy & 0-Popup Auto-Profile
        val castFrame = com.duytv.duybox.engine.GoogleCastV2Client.buildCastMessageFrame(
            sourceId = "sender-0",
            destinationId = "receiver-0",
            namespace = "urn:x-cast:com.google.cast.receiver",
            payloadJson = """{"type":"LAUNCH","appId":"CC1AD845","requestId":1}"""
        )
        val castLen = java.nio.ByteBuffer.wrap(castFrame, 0, 4).order(java.nio.ByteOrder.BIG_ENDIAN).int
        assertEquals(castFrame.size - 4, castLen)
        val parsedCast = com.duytv.duybox.engine.GoogleCastV2Client.parseCastMessageBody(
            castFrame.copyOfRange(4, castFrame.size)
        )
        assertNotNull(parsedCast)
        assertEquals("sender-0", parsedCast!!.sourceId)
        assertEquals("receiver-0", parsedCast.destinationId)
        assertEquals("urn:x-cast:com.google.cast.receiver", parsedCast.namespace)
        assertTrue(parsedCast.payloadUtf8.contains("CC1AD845"))

        // Khớp chuẩn cả appId gốc lẫn universalAppId trên Android TV (vd: SHIELD TV trả appId=2C6A6E3D, universalAppId=233637DE cho YouTube!)
        val shieldReceiverStatus = """
            {"requestId":1,"status":{"applications":[{"appId":"2C6A6E3D","appType":"ANDROID_TV","displayName":"YouTube","transportId":"587fb020-789c-429c-9226-46d296ff3a2d","universalAppId":"233637DE"}]},"type":"RECEIVER_STATUS"}
        """.trimIndent()
        assertEquals(
            "587fb020-789c-429c-9226-46d296ff3a2d",
            com.duytv.duybox.engine.GoogleCastV2Client.extractTransportIdForApp(shieldReceiverStatus, "233637DE")
        )

        val loungeInitSample = """52
[[0,["c","5D903DA38E0E3482","",8]],[1,["S","XMkZISV2Xa336Rg5jcq1DJsrrjHoeCL5PMRdqxx_PDI"]]]"""
        val loungeIds = com.duytv.duybox.engine.GoogleCastV2Client.parseLoungeBindSessionIds(loungeInitSample)
        assertNotNull(loungeIds)
        assertEquals("5D903DA38E0E3482", loungeIds!!.first)
        assertEquals("XMkZISV2Xa336Rg5jcq1DJsrrjHoeCL5PMRdqxx_PDI", loungeIds.second)

        assertEquals(
            "application/x-mpegURL",
            com.duytv.duybox.engine.GoogleCastV2Client.inferCastContentType(
                "http://192.168.1.114:8899/proxy?url=https%3A%2F%2Fvtv.example.com%2Fvtv1%2Fmaster.m3u8"
            )
        )
        assertEquals(
            "image/jpeg",
            com.duytv.duybox.engine.GoogleCastV2Client.inferCastContentType(
                "http://192.168.1.114:8899/local/abc123",
                explicitMimeType = "image/jpeg"
            )
        )

        // Rewrite cả thẻ #EXT-X-KEY / #EXT-X-MAP URI="..." trong HLS .m3u8 qua Proxy :8899
        val encryptedM3u8 = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"keys/enc.key\"\n#EXTINF:4.0,\nseg0.ts"
        val rewrittenEnc = ZeroAppTvCasterEngine.rewriteHlsPlaylistForProxy(
            playlistBody = encryptedM3u8,
            playlistUpstreamUrl = "https://cdn.example.com/live/index.m3u8",
            proxyBaseUrl = "http://192.168.1.114:8899",
            referer = "https://khoga1.live/"
        )
        assertTrue(rewrittenEnc.contains("URI=\"http://192.168.1.114:8899/proxy?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fkeys%2Fenc.key"))

        // Zero-App khớp chính xác cả đài tỉnh Đồng Tháp / Vĩnh Long 2 / Cần Thơ không cần cài DuyTV
        val regionalStreams = listOf(
            ZeroAppTvCasterEngine.ZeroAppResolvedStream("THVL1 HD", "https://example.com/thvl1.m3u8"),
            ZeroAppTvCasterEngine.ZeroAppResolvedStream("THVL2 HD", "https://example.com/thvl2.m3u8"),
            ZeroAppTvCasterEngine.ZeroAppResolvedStream("Đồng Tháp TV (THĐT1)", "https://example.com/thdt1.m3u8")
        )
        assertEquals(
            "https://example.com/thdt1.m3u8",
            ZeroAppTvCasterEngine.matchStreamFromCatalog("Em hãy mở đài Đồng Tháp cho anh", regionalStreams)?.streamUrl
        )
        assertEquals(
            "https://example.com/thvl2.m3u8",
            ZeroAppTvCasterEngine.matchStreamFromCatalog("mở Vĩnh Long 2", regionalStreams)?.streamUrl
        )

        // Giữ nguyên hồ sơ tự nhận diện (mDNS tên thật + DLNA + DIAL + UDN) qua các nhịp heartbeat 5s
        val discoveredSmartTv = WirelessTvCastEngine.WirelessTvDevice(
            ip = "192.168.1.188",
            name = "Sony BRAVIA 4K",
            duyTvOnline = false,
            googleCastReady = true,
            dlnaControlUrl = "http://192.168.1.188:52323/upnp/control/AVTransport",
            udn = "uuid:sony-bravia-88",
            dialAppBaseUrl = "http://192.168.1.188:8008/apps/"
        )
        val heartbeatFastProbe = WirelessTvCastEngine.WirelessTvDevice(
            ip = "192.168.1.188",
            name = "DuyTV (192.168.1.188)",
            duyTvOnline = false,
            googleCastReady = true
        )
        val mergedProfile = WirelessTvCastEngine.mergeProfileData("192.168.1.188", discoveredSmartTv, heartbeatFastProbe)
        assertEquals("Sony BRAVIA 4K", mergedProfile.name)
        assertEquals("http://192.168.1.188:52323/upnp/control/AVTransport", mergedProfile.dlnaControlUrl)
        assertEquals("uuid:sony-bravia-88", mergedProfile.udn)
        assertEquals("http://192.168.1.188:8008/apps/", mergedProfile.dialAppBaseUrl)
        assertEquals("Zero-App Google Cast (:8009)", heartbeatFastProbe.protocolBadge())
    }

    @Test
    fun testV440TwelveNextGenUpgradesAndEcoVoice() {
        // 1. Chống bấm nhồi + tự nhả khóa cứng sau 12s
        assertTrue(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldDebounceDuplicateTap(
                newFingerprint = "192.168.1.169|vtv1",
                currentFingerprint = "192.168.1.169|vtv1",
                elapsedMs = 3500L
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldDebounceDuplicateTap(
                newFingerprint = "192.168.1.169|vtv1",
                currentFingerprint = "192.168.1.169|vtv1",
                elapsedMs = 13_000L
            )
        )

        // 2. Smart Eco-Voice 24/24: Cắm sạc -> không bao giờ ngủ đông; Rút sạc + tắt màn hình + TV nghỉ >=15p -> ngủ đông bảo vệ pin
        assertFalse(
            VoiceAntiNoiseBridge.shouldHibernateEcoVoiceOnBattery(
                isChargingOrUsb = true,
                isUiForeground = false,
                tvOfflineDurationMs = 60 * 60_000L
            )
        )
        assertTrue(
            VoiceAntiNoiseBridge.shouldHibernateEcoVoiceOnBattery(
                isChargingOrUsb = false,
                isUiForeground = false,
                tvOfflineDurationMs = 16 * 60_000L
            )
        )
        assertFalse(
            VoiceAntiNoiseBridge.shouldHibernateEcoVoiceOnBattery(
                isChargingOrUsb = false,
                isUiForeground = true,
                tvOfflineDurationMs = 60 * 60_000L
            )
        )

        // 3 & 11. Trạng thái sống 2 chiều + RTT ms qua :8009
        val recJson = """{"status":{"isStandBy":false,"volume":{"level":0.25,"muted":false},"applications":[{"appId":"2C6A6E3D","universalAppId":"233637DE","displayName":"YouTube","statusText":"YouTube","transportId":"t-1"}]}}"""
        val medJson = """{"status":[{"mediaSessionId":7,"playerState":"PLAYING","currentTime":142.5,"media":{"contentId":"LXb3EKWsInQ","streamType":"BUFFERED","duration":310.0,"metadata":{"title":"COSTA RICA 4K"}}}]}"""
        val snap = com.duytv.duybox.engine.GoogleCastV2Client.parseLiveSnapshotFromJson(recJson, medJson, rttMs = 18)
        assertNotNull(snap)
        assertEquals(25, snap!!.volumePct)
        assertEquals("PLAYING", snap.playerState)
        assertEquals("COSTA RICA 4K", snap.mediaTitle)
        assertEquals(18, snap.rttMs)
        assertEquals(
            "📶 18ms",
            CecAndTvControlBridge.DuyTvLiveStatus(online = true, rttMs = 18).wifiHealthBadge()
        )

        // 4. Tự gom Link chính + Link dự phòng #2/#3 cho Tivi Không Cài App
        val multiCatalog = listOf(
            ZeroAppTvCasterEngine.ZeroAppResolvedStream("VTV1 HD", "https://s1.example.com/vtv1.m3u8"),
            ZeroAppTvCasterEngine.ZeroAppResolvedStream("VTV1 HD (Dự phòng)", "https://s2.example.com/vtv1_backup.m3u8"),
            ZeroAppTvCasterEngine.ZeroAppResolvedStream("VTV3 HD", "https://s1.example.com/vtv3.m3u8")
        )
        val vtv1Candidates = ZeroAppTvCasterEngine.matchAllCandidateStreamsFromCatalog("Em hãy mở đài VTV1 cho anh", multiCatalog)
        assertEquals(2, vtv1Candidates.size)
        assertEquals("https://s2.example.com/vtv1_backup.m3u8", vtv1Candidates[1].streamUrl)

        // 5. Nhận diện màn hình phụ vuông Z Flip5 Cover Screen 3.4" (748x720 ~ 374x360dp)
        assertTrue(isCompactCoverScreen(374, 360))
        assertFalse(isCompactCoverScreen(412, 915))

        // 6. Hẹn giờ tắt Tivi bằng giọng nói tự nhiên
        assertEquals(30, com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSleepTimerMinutesFromVoice("Lâm ơi hẹn 30 phút tắt tivi"))
        assertEquals(90, com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSleepTimerMinutesFromVoice("hẹn 1 tiếng rưỡi tắt tv"))
        assertEquals(0, com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSleepTimerMinutesFromVoice("hủy hẹn giờ tắt tivi"))
        assertEquals("⏲️ Tắt 29:05", com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.formatSleepCountdown(29 * 60L + 5L))
        assertEquals("🌅 Bật 05:09", com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.formatWakeCountdown(5 * 60L + 9L))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("hẹn 30 phút tắt tivi"))

        // 7. Nghe riêng qua tai nghe ban đêm: bóc link gốc từ Proxy :8899
        assertEquals(
            "https://cdn.example.com/vtv3/master.m3u8",
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.extractOriginalStreamFromProxyUrl(
                "http://192.168.1.114:8899/proxy?url=https%3A%2F%2Fcdn.example.com%2Fvtv3%2Fmaster.m3u8"
            )
        )
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("bật nghe riêng tai nghe"))

        // 8. Quay lại kênh vừa xem (Last-Channel Recall)
        assertTrue(com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.isLastChannelRecallVoice("Lâm ơi mở kênh vừa nãy"))
        assertTrue(DuyAiBrainEngine.isDirectTvVoiceIntent("quay lại kênh trước"))

        // 9. Kịch bản Cảnh Thông Minh 1 chạm & giọng nói
        assertEquals(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.SmartScene.LATE_NIGHT,
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSmartSceneFromVoice("bật chế độ đêm khuya")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.SmartScene.LIVE_FOOTBALL,
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSmartSceneFromVoice("chế độ bóng đá")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.SmartScene.MORNING_NEWS,
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSmartSceneFromVoice("chào buổi sáng")
        )

        // 10 & 12. Tua nhanh/lùi giọng nói & Khôi phục đúng phút đang xem (chống ghi đè số 0 hoặc >95%)
        val seekFwd = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseVoiceSeekSpec("tua tới 5 phút")
        assertEquals(300.0, seekFwd!!.deltaSec!!, 0.01)
        val seekBack = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseVoiceSeekSpec("tua lùi 30 giây")
        assertEquals(-30.0, seekBack!!.deltaSec!!, 0.01)
        val seekAbs = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseVoiceSeekSpec("tua đến phút 15")
        assertEquals(900.0, seekAbs!!.targetSec!!, 0.01)
        assertFalse(com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldSaveResumePosition(4.0, 3600.0, "PLAYING"))
        assertTrue(com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldSaveResumePosition(1200.0, 3600.0, "PLAYING"))
        assertFalse(com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldSaveResumePosition(3550.0, 3600.0, "PLAYING"))
    }

    @Test
    fun testV450UniversalPhoneTabletAndZeroAppFastPath() {
        // 1. Bộ phân loại 4 tầng màn hình cho mọi Điện Thoại Android (Gập / Dọc / Ngang) & Máy Tính Bảng Android (8"–14.6")
        assertEquals(UiFormTier.COVER_SQUARE, classifyUiFormTier(374, 360))
        assertEquals(UiFormTier.PHONE_PORTRAIT, classifyUiFormTier(412, 915))
        assertEquals(UiFormTier.PHONE_PORTRAIT, classifyUiFormTier(360, 800))
        assertEquals(UiFormTier.COMPACT_LANDSCAPE, classifyUiFormTier(732, 412))
        assertEquals(UiFormTier.COMPACT_LANDSCAPE, classifyUiFormTier(800, 1280)) // Tablet 8–10" cầm dọc
        assertEquals(UiFormTier.LARGE_TABLET, classifyUiFormTier(1280, 800))      // Tablet 11" đặt ngang
        assertEquals(UiFormTier.LARGE_TABLET, classifyUiFormTier(1476, 922))      // Galaxy Tab S9 Ultra 14.6"

        // 2. Đường cao tốc 0ms bỏ qua :8888 trên Tivi Zero-App đã xác nhận (tiết kiệm 0.9–1.8s mỗi lần chạm!)
        assertTrue(WirelessTvCastEngine.shouldSkipDuyTv8888FastPath(hasCachedProfile = true, duyTvOnline = false))
        assertFalse(WirelessTvCastEngine.shouldSkipDuyTv8888FastPath(hasCachedProfile = true, duyTvOnline = true))
        assertFalse(WirelessTvCastEngine.shouldSkipDuyTv8888FastPath(hasCachedProfile = false, duyTvOnline = false))

        // 3. Nhãn sức khỏe Wi-Fi RTT thuần TCP (4–20ms) & nhãn Standby thông minh "💤 Chờ bật · XXms"
        assertEquals(
            "📶 12ms",
            CecAndTvControlBridge.DuyTvLiveStatus(online = true, rttMs = 12).wifiHealthBadge()
        )
        assertEquals(
            "💤 Chờ bật · 11ms",
            CecAndTvControlBridge.DuyTvLiveStatus(online = false, rttMs = 11, isStandbyReachable = true).wifiHealthBadge()
        )
        assertEquals(
            "💤 Chờ bật",
            CecAndTvControlBridge.DuyTvLiveStatus(online = false, rttMs = -1, isStandbyReachable = true).wifiHealthBadge()
        )
    }

    @Test
    fun testV460NativeMovieCatalog_Htv1080p_WakeTimer_AndVodAdStripper() {
        // 1. Parse Kho Phim KKPhim (cả v3 top-level items lẫn v1 data.items) & loại bỏ Trailer rỗng
        val kkV1Sample = """
            {"status":true,"data":{"APP_DOMAIN_CDN_IMAGE":"https://phimimg.com","items":[
              {"name":"Thám Tử Kiên","slug":"tham-tu-kien","origin_name":"Detective Kien","type":"single","poster_url":"uploads/movies/kien-poster.webp","thumb_url":"uploads/movies/kien-thumb.webp","episode_current":"Full","quality":"FHD","lang":"Vietsub","year":2026},
              {"name":"Phim Chưa Chiếu","slug":"sap-chieu","type":"single","poster_url":"uploads/tr.webp","episode_current":"Trailer","quality":"HD","lang":"Vietsub","year":2026}
            ]}}
        """.trimIndent()
        val parsedMovies = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.parseKkPhimListJson(kkV1Sample)
        assertEquals(1, parsedMovies.size)
        assertEquals("Thám Tử Kiên", parsedMovies[0].title)
        assertEquals("https://phimimg.com/uploads/movies/kien-poster.webp", parsedMovies[0].posterUrl)
        assertFalse(parsedMovies[0].isSeries)

        val kkDetailSample = """
            {"status":true,"movie":{"name":"Thám Tử Kiên","slug":"tham-tu-kien","type":"single","content":"<p>Phim trinh thám Việt</p>","quality":"FHD","lang":"Thuyết Minh","year":2026},"episodes":[
              {"server_name":"Vietsub #1","server_data":[{"name":"Full","link_m3u8":"https://a.kvp1202.com/2026/kien_vs/index.m3u8"}]},
              {"server_name":"Thuyết Minh #1","server_data":[{"name":"Full","link_m3u8":"https://a.kvp1202.com/2026/kien_tm/index.m3u8"}]}
            ]}
        """.trimIndent()
        val detail = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.parseKkPhimDetailJson(kkDetailSample)
        assertNotNull(detail)
        assertEquals("Phim trinh thám Việt", detail!!.description)
        assertEquals(2, detail.servers.size)
        assertNotNull(detail.firstPlayableEpisode())

        // 2. Nhận diện khẩu lệnh vào Phim Chiếu Rạp / Phim Lẻ / Phim Bộ / Hoạt Hình / Trang Phim mặc định vs Tìm Phim cụ thể
        assertEquals(
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.THEATER,
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.matchMovieCategoryFromCommand("Em hãy mở phim chiếu rạp cho anh")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.SINGLE,
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.matchMovieCategoryFromCommand("mở phim lẻ")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.SERIES,
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.matchMovieCategoryFromCommand("mở phim bộ")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW,
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.matchMovieCategoryFromCommand("vào trang phim")
        )
        assertEquals(
            "mai",
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.extractSpecificMovieQueryFromCommand("mở phim mai")?.lowercase()
        )

        // 3. Lọc quảng cáo #EXT-X-DISCONTINUITY CHỈ trên VOD (#EXT-X-ENDLIST), giữ nguyên 100% Live TV
        val liveHls = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-DISCONTINUITY\n#EXTINF:4.0,\nhttps://other.cdn/seg1.ts\n"
        assertEquals(liveHls, com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.stripVodHlsAdDiscontinuities(liveHls))

        val vodWithAd = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            https://movie.cdn/film1/seg0.ts
            #EXTINF:6.0,
            https://movie.cdn/film1/seg1.ts
            #EXTINF:6.0,
            https://movie.cdn/film1/seg2.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:5.0,
            https://ads.casino88.xyz/promo/ad0.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://movie.cdn/film1/seg3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val strippedVod = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.stripVodHlsAdDiscontinuities(vodWithAd)
        assertFalse(strippedVod.contains("casino88"))
        assertTrue(strippedVod.contains("seg0.ts") && strippedVod.contains("seg3.ts"))

        // 4. Hẹn Giờ Bật & Hẹn Giờ Tắt tách biệt hoàn toàn (không đè nhau)
        assertNull(com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseSleepTimerMinutesFromVoice("hẹn 15 phút nữa bật tivi"))
        val wakeRel = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseWakeTimerFromVoice("hẹn 15 phút nữa bật tivi")
        assertNotNull(wakeRel)
        assertEquals(15, wakeRel!!.delayMinutes)

        val wakeClock = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseWakeTimerFromVoice("hẹn 6 giờ 30 sáng bật tivi")
        assertNotNull(wakeClock)
        assertEquals(6, wakeClock!!.clockHour24)
        assertEquals(30, wakeClock.clockMinute)

        val wakeEvening = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseWakeTimerFromVoice("hẹn 7 giờ tối bật tivi")
        assertNotNull(wakeEvening)
        assertEquals(19, wakeEvening!!.clockHour24)

        val wakeCancel = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.parseWakeTimerFromVoice("hủy hẹn giờ bật tivi")
        assertTrue(wakeCancel?.cancel == true)

        // 5. HTV7 HD & HTV9 HD đã tách riêng luồng 1080p chuẩn trong danh bạ kênh tích hợp
        val htv7 = YouTubeAndLiveTvCatalogEngine.builtInChannels.first { it.id == "htv7" }
        val htv9 = YouTubeAndLiveTvCatalogEngine.builtInChannels.first { it.id == "htv9" }
        assertTrue(htv7.streamUrl != htv9.streamUrl)
        assertTrue(htv7.streamUrl.contains("193"))
        assertTrue(htv9.streamUrl.contains("194"))

        // 6. Remote Bluetooth trực tiếp: Phím số 1..10 khớp chuẩn VTV1/VTV3/HTV7/HTV9/THVL1 & Con trỏ 2D 3 vùng
        assertEquals("VTV1 HD", YouTubeAndLiveTvCatalogEngine.findChannelByNumber(1)?.title)
        assertEquals("VTV3 HD", YouTubeAndLiveTvCatalogEngine.findChannelByNumber(3)?.title)
        assertEquals("HTV7 HD", YouTubeAndLiveTvCatalogEngine.findChannelByNumber(7)?.title)
        assertEquals("HTV9 HD", YouTubeAndLiveTvCatalogEngine.findChannelByNumber(9)?.title)
        assertEquals("THVL1 HD", YouTubeAndLiveTvCatalogEngine.findChannelByNumber(10)?.title)

        val miniStreams = YouTubeAndLiveTvCatalogEngine.builtInChannels.map {
            ZeroAppTvCasterEngine.ZeroAppResolvedStream(it.title, it.streamUrl)
        }
        assertEquals("HTV7 HD", ZeroAppTvCasterEngine.matchStreamFromCatalog("mở kênh 7", miniStreams)?.title)
        assertEquals("HTV9 HD", ZeroAppTvCasterEngine.matchStreamFromCatalog("9", miniStreams)?.title)
        assertEquals("VTV1 HD", ZeroAppTvCasterEngine.matchStreamFromCatalog("mở kênh số 1", miniStreams)?.title)

        var cur = com.duytv.duybox.engine.BluetoothRemoteEngine.TvCursorState(
            zone = com.duytv.duybox.engine.BluetoothRemoteEngine.ZONE_TOP_NAV,
            topNavIndex = 0
        )
        cur = com.duytv.duybox.engine.BluetoothRemoteEngine.computeNextCursor(
            cur, com.duytv.duybox.engine.BluetoothRemoteEngine.DpadDir.RIGHT, 6, 5, 20, 4
        )
        assertEquals(1, cur.topNavIndex)
        cur = com.duytv.duybox.engine.BluetoothRemoteEngine.computeNextCursor(
            cur, com.duytv.duybox.engine.BluetoothRemoteEngine.DpadDir.DOWN, 6, 5, 20, 4
        )
        assertEquals(com.duytv.duybox.engine.BluetoothRemoteEngine.ZONE_FILTER_ROW, cur.zone)
        cur = com.duytv.duybox.engine.BluetoothRemoteEngine.computeNextCursor(
            cur, com.duytv.duybox.engine.BluetoothRemoteEngine.DpadDir.DOWN, 6, 5, 20, 4
        )
        assertEquals(com.duytv.duybox.engine.BluetoothRemoteEngine.ZONE_CONTENT, cur.zone)
        cur = com.duytv.duybox.engine.BluetoothRemoteEngine.computeNextCursor(
            cur, com.duytv.duybox.engine.BluetoothRemoteEngine.DpadDir.DOWN, 6, 5, 20, 4
        )
        assertEquals(4, cur.contentIndex)
    }

    @Test
    fun v500_headlessTvBox_screenOffFullVoice_autoNext_andWebOsJson_workCleanly() {
        // 1. Khi ĐANG kết nối Tivi (isTvConnected = true), TẮT màn hình (isScreenInteractive = false) vẫn nhận FULL 100% lệnh giọng nói!
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "mở kênh HTV7",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false,
                isTvConnected = true
            )
        )
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "ơi mở phim chiếu rạp",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false,
                isTvConnected = true
            )
        )
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "vào kho phim",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false,
                isTvConnected = true
            )
        )
        // Nhưng hội thoại đời thường không phải lệnh TV vẫn bị chặn 100% kể cả khi đang kết nối Tivi!
        assertFalse(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "hôm nay trời nắng đẹp quá em nhỉ",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false,
                isTvConnected = true
            )
        )
        // Khi CHƯA nối Tivi nào và màn hình tắt -> bắt buộc gọi đúng tên đánh thức "Lâm ơi"
        assertFalse(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "mở kênh HTV7",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false,
                isTvConnected = false
            )
        )
        assertTrue(
            DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                raw = "Lâm ơi mở kênh HTV7",
                customWakeName = "Lâm",
                isScreenInteractive = false,
                inFollowUp = false,
                isTvConnected = false
            )
        )

        // 2. Tách câu lệnh sạch khỏi tạp âm loa Tivi dài ở đầu phiên ("... tin tức thời sự hôm nay ... Lâm ơi mở VTV3")
        val noisy = "bản tin kinh tế thị trường chứng khoán tăng mạnh hôm nay Lâm ơi mở kênh VTV3 cho anh"
        val extracted = DuyAiBrainEngine.extractCleanCommandFromNoisyTranscript(noisy, "Lâm")
        assertTrue(extracted.startsWith("Lâm ơi"))
        assertEquals("mở kênh vtv3", DuyAiBrainEngine.normalizePoliteTvCommand(extracted, "Lâm"))
        assertEquals("mở kênh htv7", DuyAiBrainEngine.normalizePoliteTvCommand("ơi mở kênh HTV7", "Lâm"))

        // 3. Khóa an toàn Auto-Boot 16:9 Home: chỉ tự chiếu khi Tivi rảnh, KHÔNG bắn đè lúc đang PLAYING / BUFFERING / YouTube
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "PLAYING",
                activeAppId = "CC1AD845",
                activeContentId = "http://192.168.1.114:8899/proxy?url=vtv1",
                elapsedSinceLastMediaCastMs = 60_000L
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "IDLE",
                activeAppId = "233637DE",
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 60_000L
            )
        )
        assertTrue(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "IDLE",
                activeAppId = "E8C28D3C",
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 60_000L
            )
        )

        // 4. Tự động chuyển Tập N+1 khi MEDIA_STATUS báo IDLE + FINISHED (chống nhảy đúp trong 15s cooldown)
        val snapFinished = com.duytv.duybox.engine.GoogleCastV2Client.parseLiveSnapshotFromJson(
            receiverStatusJson = """{"type":"RECEIVER_STATUS","status":{"isStandBy":false,"volume":{"level":0.25,"muted":false},"applications":[{"appId":"CC1AD845","displayName":"Default Media Receiver"}]}}""",
            mediaStatusJson = """{"type":"MEDIA_STATUS","status":[{"playerState":"IDLE","idleReason":"FINISHED","currentTime":0.0,"media":{"contentId":"https://cdn/ep1.m3u8","duration":2400.0}}]}""",
            rttMs = 8
        )!!
        assertEquals("IDLE", snapFinished.playerState)
        assertEquals("FINISHED", snapFinished.idleReason)
        assertTrue(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldAutoAdvanceNextEpisode(
                hasNextEpisode = true,
                confirmedPlayback = true,
                playerState = snapFinished.playerState,
                idleReason = snapFinished.idleReason,
                elapsedSinceLastTransitionMs = 20_000L
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldAutoAdvanceNextEpisode(
                hasNextEpisode = true,
                confirmedPlayback = true,
                playerState = "IDLE",
                idleReason = "CANCELLED",
                elapsedSinceLastTransitionMs = 20_000L
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.shouldAutoAdvanceNextEpisode(
                hasNextEpisode = true,
                confirmedPlayback = true,
                playerState = "IDLE",
                idleReason = "FINISHED",
                elapsedSinceLastTransitionMs = 4_000L
            )
        )

        // 5. Web OS :8899/tv/dashboard.json delta versioning (trả unchanged:true khi version không đổi)
        val curVer = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.currentStateVersion()
        val unchangedJson = org.json.JSONObject(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.exportDashboardJson(clientKnownVersion = curVer)
        )
        assertTrue(unchangedJson.getBoolean("unchanged"))
        val fullJson = org.json.JSONObject(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.exportDashboardJson(clientKnownVersion = -1L)
        )
        assertFalse(fullJson.getBoolean("unchanged"))
        assertTrue(fullJson.has("tabLabels") && fullJson.has("cards"))

        // 6. Ma trận Đa Tivi Độc Lập (1 Điện Thoại -> 2..4 Tivi) + Khóa cứng Remote Bluetooth riêng cho từng Tivi!
        var rooms = emptyList<com.duytv.duybox.engine.BluetoothRemoteEngine.LockedTvRoom>()
        rooms = com.duytv.duybox.engine.BluetoothRemoteEngine.bindDescriptorSetToTvPure(
            existingRooms = rooms,
            targetTvIp = "192.168.1.218",
            targetTvName = "SHIELD TV",
            remoteName = "SHIELD Remote #1",
            descriptorsToBind = setOf("desc_rem1_kbd", "desc_rem1_consumer"),
            vpKey = "2389:29184:shield remote"
        )
        rooms = com.duytv.duybox.engine.BluetoothRemoteEngine.bindDescriptorSetToTvPure(
            existingRooms = rooms,
            targetTvIp = "192.168.1.169",
            targetTvName = "Tivi SHARP",
            remoteName = "AQUOS Remote #2",
            descriptorsToBind = setOf("desc_rem2_kbd", "desc_rem2_consumer"),
            vpKey = "1234:5678:aquos remote"
        )
        rooms = com.duytv.duybox.engine.BluetoothRemoteEngine.bindDescriptorSetToTvPure(
            existingRooms = rooms,
            targetTvIp = "192.168.1.185",
            targetTvName = "Tivi Phòng Ngủ 3",
            remoteName = "BT Remote #3",
            descriptorsToBind = setOf("desc_rem3_kbd"),
            vpKey = "1234:5678:aquos remote" // Trùng VID:PID với Remote #2 nhưng descriptor (MAC hash) khác nhau!
        )
        assertEquals(3, rooms.size)
        // Remote #1 (cả phím D-Pad lẫn phím Vol/CH consumer) định tuyến 100% sang SHIELD TV
        assertEquals(
            "192.168.1.218",
            com.duytv.duybox.engine.BluetoothRemoteEngine.resolveLockedTvIpPure(rooms, "desc_rem1_consumer", "2389:29184:shield remote", "127.0.0.1")
        )
        // Remote #2 và Remote #3 trùng VID:PID nhưng vẫn phân biệt chính xác 100% sang Tivi SHARP và Tivi Phòng Ngủ 3!
        assertEquals(
            "192.168.1.169",
            com.duytv.duybox.engine.BluetoothRemoteEngine.resolveLockedTvIpPure(rooms, "desc_rem2_kbd", "1234:5678:aquos remote", "127.0.0.1")
        )
        assertEquals(
            "192.168.1.185",
            com.duytv.duybox.engine.BluetoothRemoteEngine.resolveLockedTvIpPure(rooms, "desc_rem3_kbd", "1234:5678:aquos remote", "127.0.0.1")
        )
        // Nếu chuyển Remote #2 sang khóa vào Tivi #4 (192.168.1.199) -> tự động gỡ khỏi Tivi SHARP (.169) để 0 bao giờ bắn đúp 2 TV!
        rooms = com.duytv.duybox.engine.BluetoothRemoteEngine.bindDescriptorSetToTvPure(
            existingRooms = rooms,
            targetTvIp = "192.168.1.199",
            targetTvName = "Tivi Phòng Ăn 4",
            remoteName = "AQUOS Remote #2",
            descriptorsToBind = setOf("desc_rem2_kbd", "desc_rem2_consumer"),
            vpKey = "1234:5678:aquos remote"
        )
        assertEquals(
            "192.168.1.199",
            com.duytv.duybox.engine.BluetoothRemoteEngine.resolveLockedTvIpPure(rooms, "desc_rem2_kbd", "1234:5678:aquos remote", "127.0.0.1")
        )
        assertTrue(rooms.first { it.tvIp == "192.168.1.169" }.lockedRemoteDescriptors.isEmpty())

        // 14. v5.2.0: Khử IPv6 mDNS thô trên Android 14/15 + Màn hình chính 3 Kệ gốc (thẻ YouTube đứng đầu kệ Ứng Dụng Phòng Khách)
        assertTrue(WirelessTvCastEngine.isValidIpv4OrLocal("192.168.1.169"))
        assertTrue(WirelessTvCastEngine.isValidIpv4OrLocal("192.168.1.218"))
        assertTrue(WirelessTvCastEngine.isValidIpv4OrLocal("127.0.0.1"))
        assertFalse(WirelessTvCastEngine.isValidIpv4OrLocal("fddb:fa74:1e23:0:2ac1:3cff:fe3a:70ae"))
        assertFalse(WirelessTvCastEngine.isValidIpv4OrLocal("fe80::1%wlan0"))
        assertEquals("youtube", com.duytv.duybox.engine.DuyBoxTvPresentationEngine.LIVING_ROOM_APPS.first().id)

        // 15. v5.3.0: Chống chớp màn hình Tivi 100% khi đã hiển thị /tvbox-screen.jpg + Parser thật KhoGà API (home_team_name & commentator_streams)
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "IDLE",
                activeAppId = "CC1AD845",
                activeContentId = "http://192.168.1.114:8899/tvbox-screen.jpg?tv=192.168.1.218&v=3",
                elapsedSinceLastMediaCastMs = 120_000L
            )
        )
        val snapA = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvDashboardSnapshot(clockStr = "12:50", statusBanner = "A")
        val snapB = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvDashboardSnapshot(clockStr = "12:51", statusBanner = "B")
        assertEquals(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeStructuralFrameHash(snapA, 0, 12),
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeStructuralFrameHash(snapB, 0, 12)
        )
        val realKhoGaJson = """
            {"results":[{"id":99757,"status":"live","start_time":"2026-12-19T13:00:00+07:00","home_team_name":"Brisbane Roar","away_team_name":"WS Wanderers","tournament_name":"A-League Men","commentator_streams":[{"commentator":{"name":"BLV Khô Cay"},"stream_url":"https://livecdn321.cdnfastter.xyz/live/brisbane/index.m3u8","flv_stream_url":"rtmp://rtmp.cdnfastter.xyz/live/brisbane"},{"commentator_name":"Cà Khịa","stream_url":"https://bak.example-cdn.net/brisbane/index.m3u8"}]}]}
        """.trimIndent()
        val parsedMatches = com.duytv.duybox.engine.DuyTvLiveSyncEngine.parseKhoGaApiJson(realKhoGaJson)
        assertEquals(1, parsedMatches.size)
        assertEquals("Brisbane Roar", parsedMatches[0].homeTeam)
        assertEquals("WS Wanderers", parsedMatches[0].awayTeam)
        assertEquals("BLV Khô Cay", parsedMatches[0].commentator)
        assertEquals(2, parsedMatches[0].serverCount)

        val dohSample = """{"Status":0,"Answer":[{"name":"livecdn321.cdnfastter.xyz","type":5,"data":"live-stream-zone-241.b-cdn.net."},{"name":"live-stream-zone-241.b-cdn.net","type":1,"data":"169.150.207.215"},{"name":"sinkhole","type":1,"data":"127.0.0.1"}]}"""
        val dohIps = ZeroAppTvCasterEngine.parseDohJsonPublicIpv4s("livecdn321.cdnfastter.xyz", dohSample)
        assertEquals(1, dohIps.size)
        assertEquals("169.150.207.215", dohIps[0].hostAddress)
        assertEquals("livecdn321.cdnfastter.xyz", dohIps[0].hostName)

        // 16. v5.3.1: Cô lập độc lập hàng đợi chuyển tập Phim Bộ (Auto-Next Episode) theo từng IP Tivi
        val epsShield = listOf(
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieEpisode("Tập 1", "https://cdn.example.com/s1.m3u8"),
            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieEpisode("Tập 2", "https://cdn.example.com/s2.m3u8")
        )
        com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.registerSeriesEpisodePlayback("Tân Liêu Trai", epsShield, 0, "192.168.1.218")
        com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia("192.168.1.169")
        assertEquals("Tân Liêu Trai", com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.getActiveSeriesQueue("192.168.1.218")?.movieTitle)

        // 17. v5.4.0: Đặt tên Tivi bằng Giọng nói ("đặt tên Tivi Sharp là Phòng Khách") & Tách câu kép Đa Phòng an toàn (không cắt tên phim có chữ "và")
        val rename1 = VoiceAntiNoiseBridge.parseVoiceRenameTvRoomSpec("đặt tên Tivi Sharp là Phòng Khách cho anh")
        assertNotNull(rename1)
        assertEquals("Tivi Sharp", rename1!!.first)
        assertEquals("Phòng Khách", rename1.second)

        val rename2 = VoiceAntiNoiseBridge.parseVoiceRenameTvRoomSpec("đổi tên Shield thành Phòng Ngủ nhé")
        assertNotNull(rename2)
        assertEquals("Shield", rename2!!.first)
        assertEquals("Phòng Ngủ", rename2.second)

        // Không nuốt nhầm lệnh "đổi tên em thành Minh" của trợ lý AI
        assertNull(VoiceAntiNoiseBridge.parseVoiceRenameTvRoomSpec("đổi tên em thành Minh"))

        // 18. v5.6.0: Khẩu lệnh "Lâm ơi mở tivi + <Tên Tivi>" tự động Kết nối & Mở Tivi + Chạy lệnh nối tiếp
        val connect1 = VoiceAntiNoiseBridge.parseVoiceConnectOrWakeTvSpec("mở tivi Phòng Ngủ cho anh")
        assertNotNull(connect1)
        assertEquals("Phòng Ngủ", connect1!!.targetRoomToken)
        assertEquals("", connect1.followUpCommand)

        val connect2 = VoiceAntiNoiseBridge.parseVoiceConnectOrWakeTvSpec("mở tivi Phòng Khách xem VTV1")
        assertNotNull(connect2)
        assertEquals("Phòng Khách", connect2!!.targetRoomToken)
        assertEquals("xem VTV1", connect2.followUpCommand)

        val connect3 = VoiceAntiNoiseBridge.parseVoiceConnectOrWakeTvSpec("kết nối với tivi Sharp rồi mở phim chiếu rạp nhé")
        assertNotNull(connect3)
        assertEquals("Sharp", connect3!!.targetRoomToken)
        assertEquals("mở phim chiếu rạp", connect3.followUpCommand)

        // Không nuốt nhầm "mở tivi đi ngủ" hay "mở tivi" không có tên phòng
        assertNull(VoiceAntiNoiseBridge.parseVoiceConnectOrWakeTvSpec("mở tivi đi ngủ"))
        assertNull(VoiceAntiNoiseBridge.parseVoiceConnectOrWakeTvSpec("mở VTV3"))

        // 19. v5.6.0: Hybrid VAD Crest-Factor lọc xung gõ/click cơ học 20ms (tiết kiệm pin Micro 24/24 ~85% false wakeups)
        val clickSpike = ShortArray(320) { idx ->
            if (idx in 10..12) 18000.toShort() else ((idx % 9) - 4).toShort()
        }
        val clickRms = SilentWakeEarEngine.computeFrameRms(clickSpike)
        val clickZcr = SilentWakeEarEngine.computeZeroCrossingRate(clickSpike)
        val clickCrest = SilentWakeEarEngine.computeFrameCrestFactor(clickSpike, precomputedRms = clickRms)
        assertTrue(clickCrest > 5.8f)
        assertFalse(SilentWakeEarEngine.isLikelyHumanSpeechFrame(clickRms, clickZcr, noiseFloor = 140f, crestFactor = clickCrest))

        val humanVowel = ShortArray(320) { i ->
            (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 16000.0) * 2400.0).toInt().toShort()
        }
        val vowelRms = SilentWakeEarEngine.computeFrameRms(humanVowel)
        val vowelZcr = SilentWakeEarEngine.computeZeroCrossingRate(humanVowel)
        val vowelCrest = SilentWakeEarEngine.computeFrameCrestFactor(humanVowel, precomputedRms = vowelRms)
        assertTrue(vowelCrest < 3.0f)
        assertTrue(SilentWakeEarEngine.isLikelyHumanSpeechFrame(vowelRms, vowelZcr, noiseFloor = 140f, crestFactor = vowelCrest))

        // 20. v5.6.0: Screen-Off Bluetooth HID Remote (`/proc/bus/input/devices` + Linux `KEY_POWER` -> `TvPowerAction`)
        val sampleProcInput = """
            I: Bus=0019 Vendor=0001 Product=0001 Version=0100
            N: Name="gpio-keys"
            H: Handlers=kbd event0

            I: Bus=0018 Vendor=0000 Product=0000 Version=0000
            N: Name="sec_touchscreen"
            H: Handlers=event3

            I: Bus=0005 Vendor=0955 Product=7214 Version=0001
            N: Name="SHIELD BT Remote #1"
            U: Uniq=aa:bb:cc:11:22:33
            H: Handlers=sysrq kbd leds event9

            I: Bus=0006 Vendor=1234 Product=5678 Version=0001
            N: Name="AQUOS BT Remote #2"
            U: Uniq=dd:ee:ff:44:55:66
            H: Handlers=kbd event10
        """.trimIndent()
        val parsedHidNodes = com.duytv.duybox.engine.BluetoothRemoteEngine.parseProcBusInputExternalRemotes(sampleProcInput)
        assertEquals(2, parsedHidNodes.size)
        assertFalse(parsedHidNodes.containsKey("/dev/input/event0"))
        assertFalse(parsedHidNodes.containsKey("/dev/input/event3"))
        assertEquals("SHIELD BT Remote #1", parsedHidNodes["/dev/input/event9"]?.name)
        assertEquals("aa:bb:cc:11:22:33", parsedHidNodes["/dev/input/event9"]?.uniq)
        assertEquals("AQUOS BT Remote #2", parsedHidNodes["/dev/input/event10"]?.name)
        assertEquals(
            android.view.KeyEvent.KEYCODE_TV_POWER,
            com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxEvKeyNameToAndroidKeyCode("KEY_POWER")
        )
        assertEquals(
            android.view.KeyEvent.KEYCODE_DPAD_DOWN,
            com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxEvKeyNameToAndroidKeyCode("KEY_DOWN")
        )

        // 21. v5.6.0: Tự phát hiện mô hình AI cục bộ Ollama (/api/tags) trên điện thoại / LAN
        val ollamaTags = """{"models":[{"name":"qwen2.5:3b","size":1929900000},{"name":"gemma3:4b","size":3100000000}]}"""
        assertEquals("qwen2.5:3b", com.duytv.duybox.engine.PhoneGeminiBridgeEngine.parseOllamaTagsFirstModel(ollamaTags))
        assertEquals("", com.duytv.duybox.engine.PhoneGeminiBridgeEngine.parseOllamaTagsFirstModel("{}"))

        // 22. v5.7.0: Cầu nối AI có sẵn trên điện thoại (Gemini / Assistant MEDIA_PLAY_FROM_SEARCH / Bixby Routines) + Chặn Intent Hijacking
        assertEquals(
            "mở VTV3",
            com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.sanitizeAndNormalizeExternalAiQuery("VTV3")
        )
        assertEquals(
            "mở phim hành động trên Phòng Khách",
            com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.sanitizeAndNormalizeExternalAiQuery("phim hành động", "Phòng Khách")
        )
        assertEquals(
            "tắt tivi Phòng Ngủ",
            com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.sanitizeAndNormalizeExternalAiQuery("tắt tivi Phòng Ngủ")
        )
        // Chặn tuyệt đối URL lạ ép truyền qua MEDIA_PLAY_FROM_SEARCH
        assertNull(
            com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.sanitizeAndNormalizeExternalAiQuery("http://evil.attacker.com/stream.m3u8")
        )
        assertNull(
            com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.sanitizeAndNormalizeExternalAiQuery("javascript:alert(1)")
        )

        // 23. v5.7.0: Temporal Habit Learning AI (Học thói quen xem theo khung giờ & từng Phòng Tivi)
        var habits = emptyList<com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.WatchHabitEntry>()
        habits = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.updateHabitEntriesPure(
            habits, "192.168.1.218", "evening", "mở kênh vtv1", "VTV1 HD", 1000L
        )
        habits = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.updateHabitEntriesPure(
            habits, "192.168.1.218", "evening", "mở kênh vtv1", "VTV1 HD", 2000L
        )
        habits = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.updateHabitEntriesPure(
            habits, "192.168.1.169", "evening", "mở kênh thvl1", "THVL1 HD", 3000L
        )
        val bestLivingRoom = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.pickBestHabitForSlotPure(
            habits, "192.168.1.218", "evening"
        )
        val bestBedroom = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.pickBestHabitForSlotPure(
            habits, "192.168.1.169", "evening"
        )
        assertEquals("mở kênh vtv1", bestLivingRoom?.command)
        assertEquals(2, bestLivingRoom?.count)
        assertEquals("mở kênh thvl1", bestBedroom?.command)

        // 24. v5.7.0: Apple TV 4K-grade InSight Movie Metadata + Open-Meteo Weather Parser + First-Segment HLS Prefetch Extractor
        val sampleKkDetail = """
            {"movie":{"slug":"mua-do","name":"Mưa Đỏ","origin_name":"Red Rain","year":2025,"quality":"4K","lang":"Vietsub","episode_current":"Full","type":"single","content":"<p>Bộ phim lịch sử hào hùng tái hiện 81 ngày đêm bảo vệ Thành cổ Quảng Trị.</p>","actor":["Đỗ Nhật Hoàng","Hứa Vĩ Văn"],"director":["Đặng Thái Huyền"],"country":[{"name":"Việt Nam"}]},"episodes":[{"server_name":"Vietsub #1","server_data":[{"name":"Full","link_m3u8":"https://cdn.example.com/muado/index.m3u8"}]}]}
        """.trimIndent()
        val parsedDetail = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.parseKkPhimDetailJson(sampleKkDetail)
        assertNotNull(parsedDetail)
        assertEquals(listOf("Đỗ Nhật Hoàng", "Hứa Vĩ Văn"), parsedDetail!!.actors)
        assertEquals("Việt Nam", parsedDetail.country)
        val (insightHud, insightSpoken) = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.buildMovieInSightSummary(
            parsedDetail, "Phòng Khách", focusOnCast = true
        )
        assertTrue(insightHud.contains("Đỗ Nhật Hoàng"))
        assertTrue(insightSpoken.contains("Đặng Thái Huyền"))
        assertTrue(com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.buildWebVttSidecarPayload(insightHud).startsWith("WEBVTT"))

        val sampleWeather = """{"current":{"temperature_2m":31.4,"apparent_temperature":34.8,"relative_humidity_2m":72,"weather_code":2},"daily":{"precipitation_probability_max":[40]}}"""
        val weatherParsed = com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.parseOpenMeteoWeatherVi("TP. Hồ Chí Minh", sampleWeather)
        assertNotNull(weatherParsed)
        assertTrue(weatherParsed!!.first.contains("31°C"))
        assertTrue(weatherParsed.second.contains("40 phần trăm"))

        val masterM3u8 = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000\nchunklist_1080p.m3u8\n"
        assertNull(ZeroAppTvCasterEngine.extractFirstHlsMediaSegmentUrl(masterM3u8, "https://cdn.example.com/live/master.m3u8"))
        val mediaM3u8 = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg_0001.ts\n#EXTINF:6.0,\nseg_0002.ts\n"
        assertEquals(
            "https://cdn.example.com/live/seg_0001.ts",
            ZeroAppTvCasterEngine.extractFirstHlsMediaSegmentUrl(mediaM3u8, "https://cdn.example.com/live/chunklist_1080p.m3u8")
        )

        // 25. v5.7.3: Adaptive Multi-TV Governor calibrated from 60-min Dual-Phone 16-TV Stress Test
        assertEquals(16, com.duytv.duybox.engine.BluetoothRemoteEngine.MAX_LOCKED_TV_ROOMS)
        val zFlip5Cool = com.duytv.duybox.engine.BluetoothRemoteEngine.evaluateAdaptiveMultiTvProfile(7350, 8, 2401, 38.4f)
        assertEquals(8, zFlip5Cool.recommendedProxy4kTvs)
        assertEquals(12, zFlip5Cool.recommendedProxy2kTvs)
        assertEquals(16, zFlip5Cool.recommendedProxyFhdTvs)
        assertEquals(3, zFlip5Cool.recommendedProxy8kTvs)
        assertEquals(16, zFlip5Cool.recommendedDirectCastTvs)
        assertFalse(zFlip5Cool.thermalThrottleActive)

        val zFlip3Cool = com.duytv.duybox.engine.BluetoothRemoteEngine.evaluateAdaptiveMultiTvProfile(7567, 8, 1200, 34.6f)
        assertEquals(5, zFlip3Cool.recommendedProxy4kTvs)
        assertEquals(7, zFlip3Cool.recommendedProxy2kTvs)
        assertEquals(12, zFlip3Cool.recommendedProxyFhdTvs)
        assertEquals(2, zFlip3Cool.recommendedProxy8kTvs)
        assertEquals(16, zFlip3Cool.recommendedDirectCastTvs)
        assertFalse(zFlip3Cool.thermalThrottleActive)

        val zFlip3Hot = com.duytv.duybox.engine.BluetoothRemoteEngine.evaluateAdaptiveMultiTvProfile(7567, 8, 1200, 42.6f)
        assertEquals(3, zFlip3Hot.recommendedProxy4kTvs)
        assertEquals(8, zFlip3Hot.recommendedProxyFhdTvs)
        assertTrue(zFlip3Hot.thermalThrottleActive)

        // 26. v5.8.0: Hybrid DeX Secondary Display Filter (Loại bỏ Cover Screen 748x720 Z Flip5, nhận chuẩn HDMI/DeX 1080p-4K)
        assertFalse(
            com.duytv.duybox.engine.DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplayPure(
                displayId = 1, state = android.view.Display.STATE_ON, flags = 0x00001000,
                widthPx = 748, heightPx = 720, displayName = "Màn hình tích hợp"
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplayPure(
                displayId = 4, state = android.view.Display.STATE_ON, flags = android.view.Display.FLAG_PRIVATE,
                widthPx = 1080, heightPx = 2640, displayName = "scrcpy"
            )
        )
        assertTrue(
            com.duytv.duybox.engine.DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplayPure(
                displayId = 2, state = android.view.Display.STATE_ON, flags = android.view.Display.FLAG_PRESENTATION,
                widthPx = 3840, heightPx = 2160, displayName = "HDMI 4K Samsung DeX"
            )
        )

        // 27. v5.8.0: Smart Router Edge Relay & Weak-WiFi Zero-Hop Offload (Điện thoại -> Router -> Tivi)
        val rRouter = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.decideStreamRoutePure(
            upstreamUrl = "https://a.kvp1202.com/20261219/Y3pWZeN4/index.m3u8",
            effectiveReferer = "",
            needsProxyFeatures = true,
            routerRelayOnline = true,
            routerGatewayIp = "192.168.1.1",
            phoneIp = "192.168.1.114",
            rssiDbm = -78,
            linkSpeedMbps = 54
        )
        assertEquals(com.duytv.duybox.engine.DuyBoxRouterRelayEngine.StreamRouteMode.ROUTER_EDGE_RELAY, rRouter.mode)
        assertTrue(rRouter.effectiveMediaUrl.startsWith("http://192.168.1.1:8899/proxy?url="))

        val rWeakStdRouter = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.decideStreamRoutePure(
            upstreamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8",
            effectiveReferer = "",
            needsProxyFeatures = true,
            routerRelayOnline = false,
            routerGatewayIp = "192.168.1.1",
            phoneIp = "192.168.1.114",
            rssiDbm = -74,
            linkSpeedMbps = 72
        )
        assertEquals(com.duytv.duybox.engine.DuyBoxRouterRelayEngine.StreamRouteMode.SMART_ZERO_HOP_DIRECT, rWeakStdRouter.mode)
        assertEquals("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8", rWeakStdRouter.effectiveMediaUrl)

        val rStrongLocal = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.decideStreamRoutePure(
            upstreamUrl = "https://cdnfastter.com/live/match1.m3u8",
            effectiveReferer = "https://khoga1.live/",
            needsProxyFeatures = true,
            routerRelayOnline = false,
            routerGatewayIp = "192.168.1.1",
            phoneIp = "192.168.1.114",
            rssiDbm = -40,
            linkSpeedMbps = 1200
        )
        assertEquals(com.duytv.duybox.engine.DuyBoxRouterRelayEngine.StreamRouteMode.PHONE_LOCAL_PROXY, rStrongLocal.mode)
        assertTrue(rStrongLocal.effectiveMediaUrl.startsWith("http://192.168.1.114:8899/proxy?url="))

        // 28. v5.8.1: Bảo toàn luồng phim/kênh đang chạy độc lập từ Router khi App điện thoại Cold-Restart
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "", // MEDIA_STATUS chưa kịp trả về trên Mi Box nhưng CC1AD845 đang chạy
                activeAppId = com.duytv.duybox.engine.GoogleCastV2Client.APP_DEFAULT_MEDIA_RECEIVER,
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 60_000L,
                activeMediaTitle = "🎬 Hành Động Phá Băng"
            )
        )
        assertTrue(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "IDLE",
                activeAppId = com.duytv.duybox.engine.GoogleCastV2Client.APP_DEFAULT_MEDIA_RECEIVER,
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 60_000L
            )
        )
        assertTrue(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "",
                activeAppId = "E8C28D3C", // Backdrop rảnh
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 60_000L
            )
        )

        // 29. v5.9.0: Kiến trúc 4 Tầng cho 100% Router Thương Mại Bình Thường (Viettel/FPT/VNPT/TP-Link không OpenWrt)
        // (a) Bóc 302 + CORS mở cho Live TV (vd: freem3u.xyz -> tv360.vn ACAO=gstatic) -> STD_ROUTER_CDN_ZEROHOP (0 Mbps qua ĐT)
        val rStdLiveUnwrapped = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.decideStreamRoutePure(
            upstreamUrl = "https://freem3u.xyz/api/live/play.m3u8?vid=193",
            effectiveReferer = "",
            needsProxyFeatures = true,
            routerRelayOnline = false,
            routerGatewayIp = "192.168.1.1",
            phoneIp = "192.168.1.114",
            rssiDbm = -42,
            linkSpeedMbps = 866,
            isLiveStreamHint = true,
            corsProbe = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.CorsUnwrapProbeResult(
                finalUrl = "https://ec02-pop5-hht.tv360.vn/bpk-token/abc/output/index.m3u8?auth=xyz",
                isHttps = true,
                chromecastCorsAllowed = true
            )
        )
        assertEquals(com.duytv.duybox.engine.DuyBoxRouterRelayEngine.StreamRouteMode.STD_ROUTER_CDN_ZEROHOP, rStdLiveUnwrapped.mode)
        assertEquals("https://ec02-pop5-hht.tv360.vn/bpk-token/abc/output/index.m3u8?auth=xyz", rStdLiveUnwrapped.effectiveMediaUrl)

        // (b) Kho Phim VOD trên Router thường -> STD_ROUTER_MANIFEST_SPLIT (cắt quảng cáo .m3u8, video .ts trỏ thẳng HTTPS CDN!)
        val rStdVodSplit = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.decideStreamRoutePure(
            upstreamUrl = "https://s1.phim1280.tv/20231230/XqnQtPKz/index.m3u8",
            effectiveReferer = "",
            needsProxyFeatures = true,
            routerRelayOnline = false,
            routerGatewayIp = "192.168.1.1",
            phoneIp = "192.168.1.114",
            rssiDbm = -72,
            linkSpeedMbps = 72,
            isLiveStreamHint = false,
            corsProbe = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.CorsUnwrapProbeResult(
                finalUrl = "https://s1.phim1280.tv/20231230/XqnQtPKz/index.m3u8",
                isHttps = true,
                chromecastCorsAllowed = true
            )
        )
        assertEquals(com.duytv.duybox.engine.DuyBoxRouterRelayEngine.StreamRouteMode.STD_ROUTER_MANIFEST_SPLIT, rStdVodSplit.mode)
        assertTrue(rStdVodSplit.effectiveMediaUrl.contains("&split=1"))

        val sampleMaster = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\n3000kb/hls/index.m3u8"
        val splitMaster = ZeroAppTvCasterEngine.rewriteHlsPlaylistForProxy(
            playlistBody = sampleMaster,
            playlistUpstreamUrl = "https://s1.phim1280.tv/20231230/XqnQtPKz/index.m3u8",
            proxyBaseUrl = "http://192.168.1.114:8899",
            manifestSplitDirectHttpsSegments = true
        )
        assertTrue(splitMaster.contains("http://192.168.1.114:8899/proxy?url=") && splitMaster.contains("&split=1"))

        val sampleMedia = "#EXTM3U\n#EXTINF:4.0,\nIVGxffls.ts\n#EXTINF:4.0,\nseg02.jpg"
        val splitMedia = ZeroAppTvCasterEngine.rewriteHlsPlaylistForProxy(
            playlistBody = sampleMedia,
            playlistUpstreamUrl = "https://s1.phim1280.tv/20231230/XqnQtPKz/3000kb/hls/index.m3u8",
            proxyBaseUrl = "http://192.168.1.114:8899",
            manifestSplitDirectHttpsSegments = true
        )
        assertTrue(splitMedia.contains("https://s1.phim1280.tv/20231230/XqnQtPKz/3000kb/hls/IVGxffls.ts"))
        assertTrue(splitMedia.contains("https://s1.phim1280.tv/20231230/XqnQtPKz/3000kb/hls/seg02.jpg"))
        assertFalse(splitMedia.contains("192.168.1.114:8899"))

        // (c) Peer LAN Node Relay khi gặp kênh http:// thuần ở nơi sóng yếu và có máy phụ Z Flip3 đặt gần Router
        val rPeerRelay = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.decideStreamRoutePure(
            upstreamUrl = "http://125hvt.ddns.net:21585/vtv3/playlist.m3u8",
            effectiveReferer = "",
            needsProxyFeatures = true,
            routerRelayOnline = false,
            routerGatewayIp = "192.168.1.1",
            phoneIp = "192.168.1.114",
            rssiDbm = -76,
            linkSpeedMbps = 54,
            isLiveStreamHint = true,
            corsProbe = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.CorsUnwrapProbeResult(
                finalUrl = "http://125hvt.ddns.net:21585/vtv3/playlist.m3u8",
                isHttps = false,
                chromecastCorsAllowed = false
            ),
            peerNode = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.PeerLanNodeStatus("192.168.1.240", rssiDbm = -36, linkSpeedMbps = 626)
        )
        assertEquals(com.duytv.duybox.engine.DuyBoxRouterRelayEngine.StreamRouteMode.PEER_LAN_NODE_RELAY, rPeerRelay.mode)
        assertTrue(rPeerRelay.effectiveMediaUrl.startsWith("http://192.168.1.240:8899/proxy?url="))

        // (d) RSSI-Adaptive Bitrate Auto-Cap khi buộc phải Full-Proxy trên 1 điện thoại duy nhất ở sóng yếu (-80 dBm -> <= 3.8 Mbps)
        val multiBwMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=24000000,RESOLUTION=3840x2160
            4k.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080
            1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
            720p.m3u8
        """.trimIndent()
        val capped720 = com.duytv.duybox.engine.DuyBoxRouterRelayEngine.capMasterHlsVariantsByWifiPure(
            multiBwMaster,
            com.duytv.duybox.engine.DuyBoxRouterRelayEngine.computeMaxSafeProxyBitrateBpsPure(-80, 48)
        )
        assertFalse(capped720.contains("4k.m3u8"))
        assertFalse(capped720.contains("1080p.m3u8"))
        assertTrue(capped720.contains("720p.m3u8"))

        // 30. v6.0.0: Per-TV Independent Workspace & Multi-Window App Document URI (`duybox://tv/<ip>`)
        val uriShield = com.duytv.duybox.engine.PerTvWorkspaceEngine.buildTvWindowDocumentUriPure("192.168.1.218")
        assertEquals("duybox://tv/192.168.1.218", uriShield)
        assertEquals("192.168.1.218", com.duytv.duybox.engine.PerTvWorkspaceEngine.parseTvIpFromWindowUriPure(uriShield))
        assertEquals(null, com.duytv.duybox.engine.PerTvWorkspaceEngine.parseTvIpFromWindowUriPure("duybox://tv/8.8.8.8"))

        val wsSample = listOf(
            com.duytv.duybox.engine.PerTvWorkspaceEngine.TvSavedWorkspace(
                tvIp = "192.168.1.218",
                displayName = "Phòng Khách · SHIELD TV",
                savedTabIndex = 1,
                accentArgb = com.duytv.duybox.engine.PerTvWorkspaceEngine.assignAccentForIndexPure(0),
                lastNowPlaying = "VTV1 HD"
            ),
            com.duytv.duybox.engine.PerTvWorkspaceEngine.TvSavedWorkspace(
                tvIp = "192.168.1.169",
                displayName = "Phòng Ngủ · Tivi SHARP",
                savedTabIndex = 2,
                accentArgb = com.duytv.duybox.engine.PerTvWorkspaceEngine.assignAccentForIndexPure(1),
                lastNowPlaying = "🎬 Phim 4K"
            ),
            com.duytv.duybox.engine.PerTvWorkspaceEngine.TvSavedWorkspace(
                tvIp = "192.168.1.139",
                displayName = "Mi Box",
                savedTabIndex = 4,
                accentArgb = com.duytv.duybox.engine.PerTvWorkspaceEngine.assignAccentForIndexPure(2),
                lastNowPlaying = "▶️ YouTube"
            )
        )
        val jsonWs = com.duytv.duybox.engine.PerTvWorkspaceEngine.serializeWorkspacesPure(wsSample)
        val restoredWs = com.duytv.duybox.engine.PerTvWorkspaceEngine.deserializeWorkspacesPure(jsonWs)
        assertEquals(3, restoredWs.size)
        assertEquals(1, restoredWs[0].savedTabIndex)
        assertEquals(2, restoredWs[1].savedTabIndex)
        assertEquals(4, restoredWs[2].savedTabIndex)
        assertEquals("Phòng Khách · SHIELD TV", restoredWs[0].displayName)

        // 31. v6.1.0: 2-Phone Multi-Floor Bluetooth Mesh Dedup (Staircase Echo Guard + Rapid Intentional Click Pass-Through),
        // CORS Redirect Token Cache TTL & Bose 100% Full Audio Engine
        val seenEv = mutableMapOf<String, Long>()
        val seenOrigins = mutableMapOf<String, Pair<String, Long>>()

        // (a) Cú bấm đầu tiên từ Z Flip3 Lầu 2 (192.168.1.240) -> CHẤP NHẬN
        assertTrue(
            com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.shouldAcceptMeshKeyEventPure(
                eventId = "ev-101",
                originTag = "192.168.1.240",
                descriptorOrFloor = "desc-bt-floor2",
                keyToken = "CH_UP",
                hopTtl = 3,
                nowMs = 10_000L,
                seenEvents = seenEv,
                seenKeyOrigins = seenOrigins
            )
        )
        // (b) Cùng eventId lặp lại qua multi-hop -> CHẶN 100%
        assertFalse(
            com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.shouldAcceptMeshKeyEventPure(
                eventId = "ev-101",
                originTag = "192.168.1.240",
                descriptorOrFloor = "desc-bt-floor2",
                keyToken = "CH_UP",
                hopTtl = 2,
                nowMs = 10_015L,
                seenEvents = seenEv,
                seenKeyOrigins = seenOrigins
            )
        )
        // (c) Cầu thang thu kép: cùng phím CH_UP từ máy khác (LOCAL_MASTER) trong 120ms (< 420ms) -> CHẶN bản sao!
        assertFalse(
            com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.shouldAcceptMeshKeyEventPure(
                eventId = "ev-102-echo",
                originTag = "LOCAL_MASTER",
                descriptorOrFloor = "desc-bt-floor2",
                keyToken = "CH_UP",
                hopTtl = 3,
                nowMs = 10_120L,
                seenEvents = seenEv,
                seenKeyOrigins = seenOrigins
            )
        )
        // (d) Người dùng chủ động bấm liên tiếp nhanh (180ms/lần) trên CÙNG Z Flip3 Lầu 2 (khác eventId) -> CHO QUA 100% không nuốt phím!
        assertTrue(
            com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.shouldAcceptMeshKeyEventPure(
                eventId = "ev-103-rapid",
                originTag = "192.168.1.240",
                descriptorOrFloor = "desc-bt-floor2",
                keyToken = "CH_UP",
                hopTtl = 3,
                nowMs = 10_180L,
                seenEvents = seenEv,
                seenKeyOrigins = seenOrigins
            )
        )
        // (e) hopTtl = 0 -> CHẶN vòng lặp vô hạn
        assertFalse(
            com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.shouldAcceptMeshKeyEventPure(
                eventId = "ev-104",
                originTag = "192.168.1.240",
                descriptorOrFloor = "desc-bt-floor2",
                keyToken = "OK",
                hopTtl = 0,
                nowMs = 12_000L,
                seenEvents = seenEv,
                seenKeyOrigins = seenOrigins
            )
        )
        assertEquals("CH_UP", com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.mapAndroidKeyCodeToMeshKeyTokenPure(android.view.KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals("7", com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.mapAndroidKeyCodeToMeshKeyTokenPure(android.view.KeyEvent.KEYCODE_7))

        // (f) Instant Zap CORS Cache TTL: Link chuyển hướng token ngắn hạn (302) cache 90s; link CDN tĩnh cache 10 phút
        assertEquals(
            90_000L,
            com.duytv.duybox.engine.DuyBoxRouterRelayEngine.computeCorsCacheTtlMsPure(
                "https://freem3u.xyz/vtv1.m3u8",
                "https://ec02.tv360.vn/token/index.m3u8"
            )
        )
        assertEquals(
            600_000L,
            com.duytv.duybox.engine.DuyBoxRouterRelayEngine.computeCorsCacheTtlMsPure(
                "https://s1.phim1280.tv/20231230/index.m3u8",
                "https://s1.phim1280.tv/20231230/index.m3u8"
            )
        )

        // (g) Bose Full 100% Audio mặc định bật sẵn cho Tivi SHARP (192.168.1.169) & cho phép bật/tắt động
        assertTrue(com.duytv.duybox.engine.GoogleCastV2Client.isExternalSpeakerFullAudioEnabled("192.168.1.169"))
        com.duytv.duybox.engine.GoogleCastV2Client.setExternalSpeakerFullAudio("192.168.1.250", true, 1.0)
        assertTrue(com.duytv.duybox.engine.GoogleCastV2Client.isExternalSpeakerFullAudioEnabled("192.168.1.250"))
        com.duytv.duybox.engine.GoogleCastV2Client.setExternalSpeakerFullAudio("192.168.1.250", false)
        assertFalse(com.duytv.duybox.engine.GoogleCastV2Client.isExternalSpeakerFullAudioEnabled("192.168.1.250"))

        // 32. v6.1.1: Tự chữa lành luồng Bóng Đá KhoGà (BunnyCDN livecdn321 -> HTTPS Origin rtmp.cdnfastter.xyz),
        // nhận diện FPT Play Box (.215) & loại trừ máy phụ DuyBox Ultra khỏi danh sách TV,
        // và Hit-Test Chuột Máy Tính 1920x1080 trên Màn Hình Phản Chiếu Tivi!
        assertEquals(
            "https://rtmp.cdnfastter.xyz/live/live_062e5de010/index.m3u8?token=abc&expires=1852800615",
            com.duytv.duybox.engine.DuyTvLiveSyncEngine.healKhoGaFootballStreamUrlPure(
                rawUrl = "https://livecdn321.cdnfastter.xyz/live/live_062e5de010/index.m3u8?token=abc&expires=1852800615",
                rtmpBackupHint = "rtmp://rtmp.cdnfastter.xyz/live/live_062e5de010?expire=1852800615&sign=xyz"
            )
        )
        assertEquals(
            "",
            com.duytv.duybox.engine.DuyTvLiveSyncEngine.healKhoGaFootballStreamUrlPure("https://live.khoga.space/live/livehub13.flv")
        )
        assertEquals("FPT Play Box", WirelessTvCastEngine.friendlyTvName("192.168.1.215", "FPT Play 650"))
        assertTrue(WirelessTvCastEngine.isAudioOnlyCastDevice("DuyTV (DuyBox Ultra (Z Flip5))"))

        // Kiểm chứng giải mã bù 2 EV_REL hex từ getevent Linux (-1 = ffffffff, +12 = 0000000c) & Hit-Test 3 Kệ 1920x1080
        assertEquals(-1, com.duytv.duybox.engine.BluetoothRemoteEngine.parseSignedHexEvRelValuePure("ffffffff"))
        assertEquals(12, com.duytv.duybox.engine.BluetoothRemoteEngine.parseSignedHexEvRelValuePure("0000000c"))

        val baseSnap = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvDashboardSnapshot(activeTabIdx = 0, homeRow = 0, homeCol = 0)
        // Trỏ chuột vào ô #3 Kệ 1 (Truyền hình Y=620, X=640 -> col=2)
        val hitCh = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMousePure(baseSnap, 640f, 620f, channelCount = 20, matchCount = 10)
        assertEquals(0, hitCh.homeRow)
        assertEquals(2, hitCh.homeCol)
        // Trỏ chuột xuống ô #1 Kệ 2 (Đá banh trực tiếp Y=790, X=150 -> row=1, col=0)
        val hitFb = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMousePure(hitCh, 150f, 790f, channelCount = 20, matchCount = 10)
        assertEquals(1, hitFb.homeRow)
        assertEquals(0, hitFb.homeCol)
        // Trỏ chuột xuống ô #1 Kệ 3 (YouTube Y=960, X=150 -> row=2, col=0)
        val hitApp = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMousePure(hitFb, 150f, 960f, channelCount = 20, matchCount = 10)
        assertEquals(2, hitApp.homeRow)
        assertEquals(0, hitApp.homeCol)

        // 33. v6.2.0: Chống chặn mọi Router/ISP (CGNAT 100.64/10, Fake-IP 198.18/15, HTML block-page, jsDelivr mirror)
        // + Khe hở Hit-Test Chuột (bấm vào khe hở giữa ô 1 & ô 2 không nhảy nhầm ô!)
        // + Lịch Âm Dương Can Chi & Đếm Ngược Tết Đinh Mùi 2027 trên Màn Hình Luxury Seasonal Cinema Glass!
        assertTrue(ZeroAppTvCasterEngine.isPrivateOrLoopbackHost("100.64.12.5"))
        assertTrue(ZeroAppTvCasterEngine.isPrivateOrLoopbackHost("198.18.0.22"))
        assertFalse(ZeroAppTvCasterEngine.isPrivateOrLoopbackHost("172.67.74.152"))
        assertEquals(
            "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/sources.json",
            ZeroAppTvCasterEngine.toJsDelivrMirrorUrlOrNull("https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/sources.json")
        )
        assertTrue(ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse("text/html", "<html>ISP Warning</html>"))
        assertFalse(ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse("application/json", """{"status":"ok"}"""))

        // Khe hở giữa ô #1 (68..309.14) và ô #2 (325.14..566.28) ở X = 320f -> giữ nguyên ô đang chọn!
        val gapClick = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMousePure(hitCh, 320f, 620f, channelCount = 20, matchCount = 10)
        assertEquals(hitCh.homeCol, gapClick.homeCol)

        val calDec19 = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+7")).apply {
            set(2026, java.util.Calendar.DECEMBER, 19, 17, 51, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val luxAtm = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.buildProjectedLuxuryAtmosphere(calDec19.timeInMillis)
        assertTrue(luxAtm.lunarCanChiFormatted.contains("ngày 11 tháng Mười Một năm Bính Ngọ"))
        assertTrue(luxAtm.countdownTitle.contains("Tết Đinh Mùi"))
        assertTrue(luxAtm.countdownRightSub.contains("06/02/2027") || luxAtm.countdownRightSub.contains("02/2027"))

        // 34. v6.2.1 & v6.2.2: Khử xung đột Tắt/Mở riêng Tivi (Monotonic Epoch Preemption + Chống tự bật ngược Home sau khi Tắt Tivi!)
        // & Ánh xạ khóa Mesh 2 chiều cho Screen-OFF Satellite!
        val ep1 = com.duytv.duybox.engine.WirelessTvCastEngine.bumpTvCommandEpoch("192.168.1.218", isPowerOff = true)
        assertTrue(com.duytv.duybox.engine.WirelessTvCastEngine.isTvManuallyPoweredOff("192.168.1.218"))
        val ep2 = com.duytv.duybox.engine.WirelessTvCastEngine.bumpTvCommandEpoch("192.168.1.218")
        assertTrue(ep2 > ep1)
        assertFalse(com.duytv.duybox.engine.WirelessTvCastEngine.isTvManuallyPoweredOff("192.168.1.218"))
        for (tok in listOf("UP", "DOWN", "LEFT", "RIGHT", "OK", "BACK", "HOME", "CH_UP", "CH_DOWN", "VOL_UP", "VOL_DOWN", "MUTE", "1", "3", "7")) {
            val kc = com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.mapMeshKeyTokenToAndroidKeyCodePure(tok)
            assertNotNull(kc)
            assertEquals(tok, com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.mapAndroidKeyCodeToMeshKeyTokenPure(kc!!))
        }
    }

    @Test
    fun testV640SpatialMouse_CrispFrameHash_YouTubeFhdTo12k_AndGeminiConciergeCard() {
        // 1. Hit-test đầy đủ toàn màn hình Tivi 1920x1080 cho con trỏ chuột Spatial Neon-Obsidian:
        val fakeCh = listOf(
            com.duytv.duybox.engine.YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem("vtv1", "VTV1 HD", "VTV", "", "mở kênh vtv1"),
            com.duytv.duybox.engine.YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem("vtv3", "VTV3 HD", "VTV", "", "mở kênh vtv3")
        )
        val fakeM = listOf(
            com.duytv.duybox.engine.DuyTvLiveSyncEngine.LiveFootballEntry("m1", "Arsenal", "Chelsea", "21:00", "NHA", "LIVE", true, "Kho Gà", "", 2)
        )
        val aiCard = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvAiConciergeCard(
            badge = "✨ DUYAI × GEMINI",
            question = "Gợi ý phim hành động hay",
            answerBody = "Đề xuất Thám Tử Kiên 4K",
            bulletHighlights = listOf("🎬 Thám Tử Kiên · 2026 · 4K"),
            actionLabel = "Mở phim: Thám Tử Kiên",
            actionCommand = "mở phim Thám Tử Kiên"
        )
        val snap = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvDashboardSnapshot(
            activeTabIdx = 0,
            homeRow = 0,
            homeCol = 0,
            aiConciergeCard = aiCard
        )

        // Thanh 7 icon góc phải trên (icon #3 = ✨ Trợ Lý AI Gemini)
        val hitTopAi = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(snap, 1640f, 52f, fakeCh, fakeM)
        assertEquals("TOP_ICON_3", hitTopAi.specialZone)
        assertTrue(hitTopAi.hoverLabel.contains("Gemini"))

        // Bảng AI Concierge nổi: nút Đóng & nút Phát gợi ý
        val hitAiClose = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(snap, 1175f, 155f, fakeCh, fakeM)
        assertEquals("AI_CARD_CLOSE", hitAiClose.specialZone)
        val hitAiPlay = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(snap, 700f, 405f, fakeCh, fakeM)
        assertEquals("AI_CARD_PLAY", hitAiPlay.specialZone)

        // Khối Thời tiết & Đếm ngược Tết bên phải
        val hitWeather = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(snap, 1450f, 385f, fakeCh, fakeM)
        assertEquals("WEATHER_HOLIDAY", hitWeather.specialZone)

        // Nút Hero '▶ XEM TRỰC TIẾP'
        val hitHero = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(snap, 220f, 512f, fakeCh, fakeM)
        assertEquals("HERO_CTA", hitHero.specialZone)

        // 2. Structural Frame Hash đổi ngay khi chuột di chuyển sang vùng mới (kể cả khi chưa đổi ô kênh!) hoặc khi bật/tắt Thẻ AI
        val nowMs = System.currentTimeMillis()
        val mc1 = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvMouseCursor(300f, 240f, true, nowMs, "", "")
        val mc2 = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvMouseCursor(780f, 320f, true, nowMs, "✨ Trợ Lý AI Gemini", "AI_CARD_PLAY")
        val hNoCursor = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeStructuralFrameHash(snap, 0, 1, null)
        val hMc1 = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeStructuralFrameHash(snap, 0, 1, mc1)
        val hMc2 = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeStructuralFrameHash(snap, 0, 1, mc2)
        assertTrue(hNoCursor != hMc1)
        // Moving/hovering mouse MUST NOT invalidate CastV2 frame hash (prevents Default Media Receiver black flash on TV!)
        assertEquals(hMc1, hMc2)
        val hNoAi = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeStructuralFrameHash(snap.copy(aiConciergeCard = null), 0, 1, mc1)
        assertTrue(hMc1 != hNoAi)

        // 3. Thang độ phân giải YouTube đầy đủ từ Full HD (1080p) -> 2K (1440p) -> 4K (2160p) -> 8K (4320p) -> 12K Ultra HDR
        val ytFhd = DuyAiBrainEngine.classifyIntent("Lâm ơi mở youtube full hd cho anh") as DuyAiBrainEngine.AiDispatchResult.CastYouTube
        val yt2k = DuyAiBrainEngine.classifyIntent("mở youtube 2k") as DuyAiBrainEngine.AiDispatchResult.CastYouTube
        val yt4k = DuyAiBrainEngine.classifyIntent("mở youtube 4k") as DuyAiBrainEngine.AiDispatchResult.CastYouTube
        val yt8k = DuyAiBrainEngine.classifyIntent("mở youtube 8k") as DuyAiBrainEngine.AiDispatchResult.CastYouTube
        val yt12k = DuyAiBrainEngine.classifyIntent("mở youtube 12k") as DuyAiBrainEngine.AiDispatchResult.CastYouTube
        assertTrue(ytFhd.url.contains("aqz-KE-bpKQ"))
        assertTrue(yt2k.url.contains("es4x5R-rV9s"))
        assertTrue(yt4k.url.contains("LXb3EKWsInQ"))
        assertTrue(yt8k.url.contains("ChOhcHD8fBA"))
        assertTrue(yt12k.url.contains("7PIji8OubXU"))

        // 4. Cầu nối chia sẻ ngược từ Google Gemini đăng nhập trên máy -> Thẻ Visual AI Card trên Tivi
        val sharedText = "Dưới đây là 2 bộ phim hành động cực hay cho tối nay:\n1. \"Thám Tử Kiên\" (2026)\n2. \"Lật Mặt 7\""
        val parsedSug = com.duytv.duybox.engine.PhoneGeminiBridgeEngine.parseSharedGeminiResponse(sharedText)
        val sharedCard = com.duytv.duybox.engine.PhoneGeminiBridgeEngine.buildTvCardFromSharedGeminiText(
            sharedText = sharedText,
            sharedSubject = "Gợi ý từ Google Gemini",
            suggestions = parsedSug,
            targetTvName = "SHIELD TV"
        )
        assertTrue(sharedCard.badge.contains("SHIELD TV"))
        assertTrue(sharedCard.answerBody.contains("Thám Tử Kiên"))
        assertTrue(sharedCard.actionCommand.isNotBlank())

        // 5. Gemini Vision AI Siêu Phân Giải (1080p -> 2K / 4K / 8K / 12K theo Tivi) & HLS Master Playlist Source Maximizer
        assertEquals(
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.TvResolutionTier.UHD_4K,
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.detectTvResolutionTierPure("NVIDIA SHIELD TV", "192.168.1.218")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.TvResolutionTier.FUHD_8K,
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.detectTvResolutionTierPure("Samsung Neo QLED QN900 8K")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.AiSceneGenre.SPORTS_60FPS,
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.classifySceneGenrePure("Arsenal vs Chelsea - Ngoại Hạng Anh")
        )
        assertEquals(
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.AiSceneGenre.NEWS_DIALOGUE,
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.classifySceneGenrePure("Thời sự VTV1 HD")
        )
        val sampleMasterHls = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=650000,RESOLUTION=640x360,CODECS="avc1.4d401e"
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720,FRAME-RATE=30.0,CODECS="avc1.4d401f"
            720p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6200000,RESOLUTION=1920x1080,FRAME-RATE=60.0,CODECS="hvc1.1.6.L120.90"
            1080p60_hevc/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=14500000,RESOLUTION=3840x2160,FRAME-RATE=60.0,CODECS="hvc1.1.6.L153.90"
            2160p60_4k/index.m3u8
        """.trimIndent()
        val upgraded4k = com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.optimizeMasterHlsForTvSuperResPure(
            playlistBody = sampleMasterHls,
            maxSafeBitrateBps = 25_000_000L,
            tvTier = com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.TvResolutionTier.UHD_4K
        )
        // Tầng 4K 2160p60 HEVC được đẩy lên đầu tiên (#0) và tầng mờ 360p bị cắt bỏ hoàn toàn!
        assertTrue(upgraded4k.indexOf("2160p60_4k/index.m3u8") < upgraded4k.indexOf("1080p60_hevc/index.m3u8"))
        assertFalse(upgraded4k.contains("360p/index.m3u8"))

        // Bảo vệ nhiệt độ tự động: máy 8GB RAM ở 35°C bật ULTRA_MAX xuất 3200x1800, khi nóng 42°C tự hạ mượt về 1920x1080
        assertEquals(
            3200 to 1800,
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.resolveAdaptiveCanvasDimensionsPure(
                totalRamBytes = 8_000_000_000L,
                lowMemory = false,
                batteryTempC = 35.0f,
                mode = com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.SuperResMode.ULTRA_MAX,
                tvTier = com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.TvResolutionTier.UHD_4K
            )
        )
        assertEquals(
            1920 to 1080,
            com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.resolveAdaptiveCanvasDimensionsPure(
                totalRamBytes = 8_000_000_000L,
                lowMemory = false,
                batteryTempC = 42.2f,
                mode = com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.SuperResMode.ULTRA_MAX,
                tvTier = com.duytv.duybox.engine.DuyBoxAiSuperResAndOsGovernor.TvResolutionTier.UHD_4K
            )
        )

        // 6. Chống xung đột đa điện thoại (kiểm chứng độc lập từng nhánh bảo vệ!):
        // 6a. Chỉ có appId = 2C6A6E3D (activeAppName rỗng) -> chặn bắn đè!
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "",
                activeAppId = "2C6A6E3D",
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 90_000L,
                activeMediaTitle = "",
                activeAppName = ""
            )
        )
        // 6b. Chỉ có activeAppName = YouTube (activeAppId rỗng) -> chặn bắn đè!
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "",
                activeAppId = "",
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 90_000L,
                activeMediaTitle = "",
                activeAppName = "YouTube TV"
            )
        )
        // 6c. Ứng dụng thứ 3 bất kỳ đang chạy (Netflix / SmartTube) -> chặn bắn đè!
        assertFalse(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "",
                activeAppId = "CA5E8412",
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 90_000L,
                activeMediaTitle = "",
                activeAppName = "Netflix"
            )
        )
        // 6d. Tivi thực sự đang ở màn hình chờ Backdrop rảnh -> cho phép hiện Home!
        assertTrue(
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.shouldAutoProjectBootHomeToTv(
                playerState = "",
                activeAppId = "E8C28D3C",
                activeContentId = "",
                elapsedSinceLastMediaCastMs = 90_000L,
                activeMediaTitle = "",
                activeAppName = "Backdrop"
            )
        )
        // 6e. Cổng bảo vệ nguyên tử mức Socket CastV2 (0ms TOCTOU ngay trước LAUNCH CC1AD845!):
        assertFalse(
            com.duytv.duybox.engine.GoogleCastV2Client.isReceiverStatusBusyForAutoBootPure(
                """{"type":"RECEIVER_STATUS","status":{"isStandBy":false,"applications":[{"appId":"E8C28D3C","displayName":"Backdrop"}]}}"""
            )
        )
        assertTrue(
            com.duytv.duybox.engine.GoogleCastV2Client.isReceiverStatusBusyForAutoBootPure(
                """{"type":"RECEIVER_STATUS","status":{"isStandBy":false,"applications":[{"appId":"2C6A6E3D","displayName":"YouTube"}]}}"""
            )
        )
        assertTrue(
            com.duytv.duybox.engine.GoogleCastV2Client.isReceiverStatusBusyForAutoBootPure(
                """{"type":"RECEIVER_STATUS","status":{"isStandBy":false,"applications":[{"appId":"CC1AD845","displayName":"Default Media Receiver"}]}}"""
            )
        )
        assertTrue(
            com.duytv.duybox.engine.GoogleCastV2Client.isReceiverStatusBusyForAutoBootPure(
                """{"type":"RECEIVER_STATUS","status":{"isStandBy":true}}"""
            )
        )
        // 6f. Khớp chính xác requestId của GET_STATUS (chặn gói broadcast cũ requestId=0 từ CONNECT!):
        assertFalse(
            com.duytv.duybox.engine.GoogleCastV2Client.matchesReceiverStatusRequestIdPure(
                """{"requestId":0,"type":"RECEIVER_STATUS","status":{"isStandBy":false}}""",
                905
            )
        )
        assertTrue(
            com.duytv.duybox.engine.GoogleCastV2Client.matchesReceiverStatusRequestIdPure(
                """{"requestId":905,"type":"RECEIVER_STATUS","status":{"isStandBy":false}}""",
                905
            )
        )
    }

    @Test
    fun v650_wifi1200MbpsTurbo_ramHyperCache144Mb_andMultiTvWebControlCenter_workCleanly() {
        // 1. DuyBoxWifiTurboEngine: phân tích kết quả quét thực tế của Galaxy Z Flip3 & tự lái 802.11r FT sang kênh 36 (5180MHz 4x4 HE160)
        val rawFlip3Scan = """
              BSSID              Frequency      RSSI           Age(sec)     SSID                                 Flags
            dc:d8:7c:54:8c:d7       5745      -32(0:-33/1:-39)    0.180    REDACTED_WIFI_SECRET                       [WPA2-PSK+FT/PSK-CCMP][RSN-PSK+FT/PSK-CCMP][ESS]
            dc:d8:7c:54:8c:d8       5180      -29(0:-31/1:-33)    0.055    REDACTED_WIFI_SECRET                       [WPA2-PSK+FT/PSK-CCMP][RSN-PSK+FT/PSK-CCMP][ESS]
            dc:d8:7c:54:8c:d6       2437      -22(0:-23/1:-24)    0.040    REDACTED_WIFI_SECRET                       [WPA2-PSK-CCMP][ESS]
            aa:bb:cc:dd:ee:ff       5180      -25(0:-25/1:-26)    0.020    Neighbor_WiFi                    [WPA2-PSK-CCMP][ESS]
        """.trimIndent()

        val cands = com.duytv.duybox.engine.DuyBoxWifiTurboEngine.parseCmdWifiScanResultsPure(rawFlip3Scan, "REDACTED_WIFI_SECRET")
        assertEquals(3, cands.size)
        val ch36 = cands.first { it.bssid == "dc:d8:7c:54:8c:d8" }
        assertEquals(5180, ch36.freqMhz)
        assertEquals(-31, ch36.chain0Dbm)
        assertEquals(-33, ch36.chain1Dbm)
        assertTrue(ch36.supports80211rFt)
        assertEquals(36, com.duytv.duybox.engine.DuyBoxWifiTurboEngine.freqMhzToChannelNumberPure(5180))
        assertEquals(149, com.duytv.duybox.engine.DuyBoxWifiTurboEngine.freqMhzToChannelNumberPure(5745))

        // Đang kẹt ở Ch 149 (5745MHz, Chain 1 = -39 dBm) -> phải chọn đích danh dc:d8:7c:54:8c:d8 (5180MHz Ch 36, KHÔNG rớt xuống 2.4GHz -22dBm!)
        val steered = com.duytv.duybox.engine.DuyBoxWifiTurboEngine.selectOptimalSameSsidBssidPure(
            currentBssid = "dc:d8:7c:54:8c:d7",
            currentFreqMhz = 5745,
            currentRssiDbm = -32,
            candidates = cands
        )
        assertNotNull(steered)
        assertEquals("dc:d8:7c:54:8c:d8", steered!!.bssid)

        // Khi đã ở đúng BSSID mạnh nhất dc:d8:7c:54:8c:d8 -> hysteresis khóa chặt, trả về null (0 nhảy qua lại!)
        assertNull(
            com.duytv.duybox.engine.DuyBoxWifiTurboEngine.selectOptimalSameSsidBssidPure(
                currentBssid = "dc:d8:7c:54:8c:d8",
                currentFreqMhz = 5180,
                currentRssiDbm = -29,
                candidates = cands
            )
        )

        val rawStatus1200 = """
            Wifi is connected to "REDACTED_WIFI_SECRET"
            WifiInfo: SSID: "REDACTED_WIFI_SECRET", BSSID: dc:d8:7c:54:8c:d8, MAC: 02:00:00:00:00:00, IP: /192.168.1.240, Wi-Fi standard: 11ax, RSSI: -29, Link speed: 1200Mbps, Tx Link speed: 1200Mbps, Max Supported Tx Link speed: 1200Mbps, Rx Link speed: 1200Mbps, Max Supported Rx Link speed: 1200Mbps, Frequency: 5180MHz
        """.trimIndent()
        val parsedPhy = com.duytv.duybox.engine.DuyBoxWifiTurboEngine.parseCmdWifiStatusPure(rawStatus1200)
        assertEquals("REDACTED_WIFI_SECRET", parsedPhy.ssid)
        assertEquals("dc:d8:7c:54:8c:d8", parsedPhy.bssid)
        assertEquals(1200, parsedPhy.linkSpeedMbps)
        assertEquals(1200, parsedPhy.txLinkMbps)
        assertEquals(1200, parsedPhy.rxLinkMbps)
        assertEquals(36, parsedPhy.channelNum)

        // 2. DuyBoxRamHyperCacheEngine: ngân sách 144MB an toàn trên Z Flip3 (2.31GB trống) & Z Flip5 (3.66GB trống), tự hạ 24MB khi RAM thấp
        val mb = 1024L * 1024L
        assertEquals(
            144L * mb,
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.computeSafeBudgetBytesPure(
                jvmMaxBytes = 512L * mb,
                sysAvailBytes = 2314L * mb,
                lowMemory = false
            )
        )
        assertEquals(
            24L * mb,
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.computeSafeBudgetBytesPure(
                jvmMaxBytes = 512L * mb,
                sysAvailBytes = 420L * mb,
                lowMemory = true
            )
        )

        // Kiểm chứng trích xuất HLS Lookahead chống SSRF + LRU Eviction + HTTP 200/206/416 Zero-Copy
        val vodPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            seg_0001.ts
            #EXTINF:4.0,
            https://cdn.example.com/hls/seg_0002.m4s?token=abc
            #EXTINF:4.0,
            http://192.168.1.1/private_ssrf.ts
        """.trimIndent()
        val segUrls = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.extractHlsSegmentUrlsPure(
            vodPlaylist,
            "https://cdn.example.com/hls/index.m3u8"
        )
        assertEquals(
            listOf(
                "https://cdn.example.com/hls/seg_0001.ts",
                "https://cdn.example.com/hls/seg_0002.m4s?token=abc"
            ),
            segUrls
        )
        assertTrue(com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.isLikelyCacheableHlsSegmentUrlPure(segUrls[0]))
        assertTrue(com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.isLikelyCacheableHlsSegmentUrlPure(segUrls[1]))
        assertFalse(com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.isLikelyCacheableHlsSegmentUrlPure("https://cdn.example.com/hls/master.m3u8"))

        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = 1024L)
        val payloadA = ByteArray(400) { (it % 251).toByte() }
        val payloadB = ByteArray(450) { ((it + 7) % 251).toByte() }
        val payloadC = ByteArray(420) { ((it + 19) % 251).toByte() }
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            "https://cdn.example.com/a.ts",
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(payloadA, "video/mp2t")
        )
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            "https://cdn.example.com/b.ts",
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(payloadB, "video/mp2t")
        )
        // Tổng A+B = 850 <= 1024; nạp thêm C (420) -> tổng 1270 > 1024 -> phải tự trục xuất A (LRU cũ nhất)
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            "https://cdn.example.com/c.ts",
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(payloadC, "video/mp2t")
        )
        assertNull(com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.peekValidSegment("https://cdn.example.com/a.ts"))
        val hitB = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.getCachedSegmentCountingHit("https://cdn.example.com/b.ts")
        assertNotNull(hitB)

        val baos206 = java.io.ByteArrayOutputStream()
        val sent206 = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.writeEntryToHttpStream(
            entry = hitB!!,
            rangeHeader = "bytes=10-29",
            headOnly = false,
            cacheBadge = "HIT",
            corsAndPnaHeaders = "Access-Control-Allow-Origin: *\r\n",
            out = baos206
        )
        assertEquals(20L, sent206)
        val raw206 = baos206.toByteArray()
        val hdrEnd = String(raw206, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
        assertTrue(String(raw206, 0, hdrEnd, Charsets.US_ASCII).contains("206 Partial Content"))
        assertTrue(String(raw206, 0, hdrEnd, Charsets.US_ASCII).contains("X-DuyBox-RamCache: HIT"))
        org.junit.Assert.assertArrayEquals(payloadB.copyOfRange(10, 30), raw206.copyOfRange(hdrEnd + 4, raw206.size))
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = 96L * mb)

        // 3. DuyBoxWebControlCenter: kiểm tra bảo vệ LAN CSRF Origin/Referer & chống XSS thuộc tính HTML
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedLanOriginOrRefererPure("http://192.168.1.240:8899", null))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedLanOriginOrRefererPure(null, "http://10.0.0.12:8899/web"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedLanOriginOrRefererPure(null, null))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedLanOriginOrRefererPure("https://evil.attacker.example", null))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedLanOriginOrRefererPure("null", null))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedLanOriginOrRefererPure(null, "https://8.8.8.8/pwn"))
        assertEquals(
            "&lt;script&gt;&quot;x&quot;&amp;&#39;&lt;/script&gt;",
            com.duytv.duybox.engine.DuyBoxWebControlCenter.escapeHtmlAttrPure("<script>\"x\"&'</script>")
        )
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameIpv4Subnet24Pure("192.168.1.240", "192.168.1.218"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameIpv4Subnet24Pure("192.168.1.240", "192.168.50.134"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameIpv4Subnet24Pure("", "192.168.50.134"))

        // 4. Kiểm chứng 6 chốt an ninh & chống xung đột vòng thẩm định ChatGPT/Grok:
        // 4a. DuyBoxWifiTurboEngine chỉ đánh dấu hiPerfEngaged khi cả ROOT_OK=1 lẫn HIPERF_OK=1
        assertFalse(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRootHiPerfEngageSucceedPure("Permission denied"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRootHiPerfEngageSucceedPure("ROOT_OK=1\nHIPERF_OK=0"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRootHiPerfEngageSucceedPure("ROOT_OK=1\nHIPERF_OK=1"))

        // 4b. DuyBoxRamHyperCacheEngine cách ly khóa cache theo (URL + Referer + User-Agent)
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = 4096L)
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            url = "https://cdn.example.com/seg1.ts",
            entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(byteArrayOf(1, 2, 3), "video/mp2t"),
            referer = "https://site-a.example/",
            userAgent = "UA-1"
        )
        assertNull(
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.peekValidSegment(
                "https://cdn.example.com/seg1.ts",
                referer = "https://site-b.example/",
                userAgent = "UA-1"
            )
        )
        assertNotNull(
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.peekValidSegment(
                "https://cdn.example.com/seg1.ts",
                referer = "https://site-a.example/",
                userAgent = "UA-1"
            )
        )
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = 96L * mb)

        // 4c. Chặn Gzip Decompression Bomb trên playlist .m3u8
        val bombBaos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bombBaos).use { gz ->
            val zeros = ByteArray(16 * 1024)
            repeat(8) { gz.write(zeros) } // 128 KB sau giải nén
        }
        assertNull(
            ZeroAppTvCasterEngine.readBoundedPlaylistTextPure(
                inp = bombBaos.toByteArray().inputStream(),
                maxRawBytes = 64 * 1024,
                maxDecompressedBytes = 64 * 1024
            )
        )
        assertEquals(
            "#EXTM3U\n",
            ZeroAppTvCasterEngine.readBoundedPlaylistTextPure(
                inp = "#EXTM3U\n".toByteArray(Charsets.UTF_8).inputStream()
            )
        )

        // 4d. Xác thực phiên LAN (Cookie + X-DuyBox-Token + Same-Host Origin/Referer) & khóa Mesh Secret
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "http://192.168.1.99:3000",
                refererHeader = null,
                hostHeader = "192.168.1.240:8899"
            )
        )
        assertTrue(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "http://192.168.1.240:8899",
                refererHeader = null,
                hostHeader = "192.168.1.240:8899"
            )
        )
        // Không có token phiên -> chặn hoàn toàn kể cả khi giả mạo IP LAN & thiếu Origin/Referer!
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                xDuyBoxClient = "tv-os",
                originHeader = null,
                refererHeader = null,
                hostHeader = "192.168.1.240:8899",
                submittedCsrfToken = null,
                sessionCsrfToken = null,
                payloadType = "power_off_all_tvs",
                submittedMeshToken = null,
                configuredMeshSecret = ""
            )
        )
        // Có phiên cookie + khớp hằng thời gian X-DuyBox-Token + Same-Host Origin -> cho phép
        val sess = com.duytv.duybox.engine.DuyBoxWebControlCenter.createAuthenticatedSession()
        assertEquals("s1", com.duytv.duybox.engine.DuyBoxWebControlCenter.extractCookieValuePure("foo=bar; duybox_sid=s1; a=b", "duybox_sid"))
        assertTrue(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                xDuyBoxClient = "tv-os",
                originHeader = "http://192.168.1.240:8899",
                refererHeader = null,
                hostHeader = "192.168.1.240:8899",
                submittedCsrfToken = sess.csrfToken,
                sessionCsrfToken = sess.csrfToken,
                payloadType = "remote_key",
                submittedMeshToken = null,
                configuredMeshSecret = ""
            )
        )
        // Gói Mesh giữa 2 điện thoại chỉ hợp lệ khi payloadType=mesh_bt_event và khớp meshSecret đã cấu hình
        assertTrue(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                xDuyBoxClient = "tv-os",
                originHeader = null,
                refererHeader = null,
                hostHeader = "192.168.1.240:8899",
                submittedCsrfToken = null,
                sessionCsrfToken = null,
                payloadType = "mesh_bt_event",
                submittedMeshToken = "mesh_secret_2026_ok",
                configuredMeshSecret = "mesh_secret_2026_ok"
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                xDuyBoxClient = "tv-os",
                originHeader = null,
                refererHeader = null,
                hostHeader = "192.168.1.240:8899",
                submittedCsrfToken = null,
                sessionCsrfToken = null,
                payloadType = "power_off_all_tvs",
                submittedMeshToken = "mesh_secret_2026_ok",
                configuredMeshSecret = "mesh_secret_2026_ok"
            )
        )

        // 5. Vòng thẩm định Round-3 (ChatGPT + Grok):
        // 5a. Khôi phục sysfs tx_queue_len phải xác thực đọc ngược (RESTORE_OK=1 và không có RESTORE_OK=0)
        assertFalse(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRestoreVerifyReadbackPure(""))
        assertFalse(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRestoreVerifyReadbackPure("ROOT_OK=1\nRESTORE_MISMATCH=250!=3000\nRESTORE_OK=0"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRestoreVerifyReadbackPure("RESTORE_OK=0\nRESTORE_OK=1"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRestoreVerifyReadbackPure("ROOT_OK=1\nRESTORE_OK=1"))

        // 5b. Chặn Same-IP khác Port (:3000 / port 80 ngầm định vs :8899), khác Scheme (https vs http), và thiếu Host header
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "http://192.168.1.240:3000",
                refererHeader = null,
                hostHeader = "192.168.1.240:8899"
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "http://192.168.1.240",
                refererHeader = null,
                hostHeader = "192.168.1.240:8899"
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "https://192.168.1.240:8899",
                refererHeader = null,
                hostHeader = "192.168.1.240:8899"
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "http://192.168.1.240:8899",
                refererHeader = null,
                hostHeader = null
            )
        )
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(
                originHeader = "http://192.168.1.240:8899",
                refererHeader = "http://192.168.1.240:3000/pwn",
                hostHeader = "192.168.1.240:8899"
            )
        )

        // 5c. Bộ giới hạn PIN nguyên tử dưới tải đồng thời 24 luồng: đúng 5 luồng 401, 19 luồng 429, tối đa 5 phép so sánh bí mật
        val attemptsMap = java.util.concurrent.ConcurrentHashMap<String, com.duytv.duybox.engine.DuyBoxWebControlCenter.AuthAttemptWindow>()
        val comparisons = java.util.concurrent.atomic.AtomicInteger(0)
        val startGate = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(24)
        val futures = (1..24).map { idx ->
            pool.submit<Int> {
                startGate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                com.duytv.duybox.engine.DuyBoxWebControlCenter.verifySecretWithAtomicRateLimitPure(
                    attemptsMap = attemptsMap,
                    remoteIp = "192.168.1.77",
                    submittedSecret = String.format(java.util.Locale.ROOT, "%06d", idx),
                    validPin = "849201",
                    validKey = "0123456789abcdef0123456789abcdef",
                    nowMs = 1_000_000L,
                    comparisonCounter = comparisons
                )
            }
        }
        startGate.countDown()
        val codes = futures.map { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
        pool.shutdownNow()
        assertEquals(5, codes.count { it == 401 })
        assertEquals(19, codes.count { it == 429 })
        assertEquals(5, comparisons.get())

        // IP khác nhập sai 2 lần rồi nhập đúng lần 3 -> 200 OK và xóa sạch cửa sổ đếm lỗi
        assertEquals(
            401,
            com.duytv.duybox.engine.DuyBoxWebControlCenter.verifySecretWithAtomicRateLimitPure(
                attemptsMap, "192.168.1.88", "000001", "849201", "0123456789abcdef0123456789abcdef", 1_000_000L
            )
        )
        assertEquals(
            200,
            com.duytv.duybox.engine.DuyBoxWebControlCenter.verifySecretWithAtomicRateLimitPure(
                attemptsMap, "192.168.1.88", "849201", "849201", "0123456789abcdef0123456789abcdef", 1_000_100L
            )
        )
        assertFalse(attemptsMap.containsKey("192.168.1.88"))

        // 5d. Lọc sạch Content-Type chống HTTP Response Splitting (CR/LF injection)
        assertEquals(
            "video/mp2t",
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.sanitizeContentTypePure("video/mp2t; charset=utf-8", "application/octet-stream")
        )
        assertEquals(
            "application/octet-stream",
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.sanitizeContentTypePure("video/mp2t\r\nX-Split: 1", "application/octet-stream")
        )
        assertEquals(
            "video/mp2t",
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.sanitizeContentTypePure("not a valid mime", "video/mp2t")
        )
        val splitOut = java.io.ByteArrayOutputStream()
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.writeEntryToHttpStream(
            entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(
                bytes = byteArrayOf(0x47, 0x40, 0x00, 0x10),
                contentType = "video/mp2t\r\nSet-Cookie: pwn=1"
            ),
            rangeHeader = null,
            headOnly = false,
            cacheBadge = "HIT\r\nX-Evil: 1",
            corsAndPnaHeaders = "",
            out = splitOut
        )
        val splitHdr = String(splitOut.toByteArray(), Charsets.ISO_8859_1).substringBefore("\r\n\r\n")
        assertTrue(splitHdr.contains("Content-Type: video/mp2t"))
        assertFalse(splitHdr.contains("Set-Cookie"))
        assertFalse(splitHdr.contains("X-Evil"))

        // 5e. Vòng thẩm định Round-4:
        // - Chặn báo giả RESTORE_OK=1 khi file backup tx_queue_len bị hỏng / không phải số nguyên dương
        assertFalse(
            com.duytv.duybox.engine.DuyBoxWifiTurboEngine.didRestoreVerifyReadbackPure(
                "ROOT_OK=1\nRESTORE_INVALID_BACKUP=1\nRESTORE_OK=0"
            )
        )
        // - Ngân sách cứng RAM Hyper-Cache tính cả các mảng đã rời LRU nhưng vẫn đang được ghim bởi luồng ghi HTTP (activePins > 0)
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = 1024L)
        val p1 = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            url = "https://cdn.example.com/pin1.ts",
            entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray(450) { 1 }, "video/mp2t"),
            pinForCaller = true
        )
        assertNotNull(p1)
        val u2 = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            url = "https://cdn.example.com/unpin2.ts",
            entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray(400) { 2 }, "video/mp2t"),
            pinForCaller = false
        )
        assertNotNull(u2)
        assertEquals(850L, com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry().usedBytes)

        // Chèn p3 (420B) có ghim: pin1 bị đẩy khỏi LRU nhưng đang activePins=1 nên VẪN tính 450B; unpin2 bị xả 400B -> 450 + 420 = 870B <= 1024B
        val p3 = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            url = "https://cdn.example.com/pin3.ts",
            entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray(420) { 3 }, "video/mp2t"),
            pinForCaller = true
        )
        assertNotNull(p3)
        assertNull(com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.peekValidSegment("https://cdn.example.com/pin1.ts"))
        assertNull(com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.peekValidSegment("https://cdn.example.com/unpin2.ts"))
        assertEquals(870L, com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry().usedBytes)

        // Khi cả p1 (450B) + p3 (420B) = 870B đều đang giữ bởi socket đọc, nạp thêm over4 (300B -> 1170B > 1024B) PHẢI bị từ chối!
        val over4 = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
            url = "https://cdn.example.com/over4.ts",
            entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray(300) { 4 }, "video/mp2t"),
            pinForCaller = false
        )
        assertNull(over4)
        assertEquals(870L, com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry().usedBytes)

        // Ngay khi 2 socket đọc kết thúc và nhả ghim -> usedBytes về đúng 0B!
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.releasePinnedEntry(p1)
        assertEquals(420L, com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry().usedBytes)
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.releasePinnedEntry(p3)
        assertEquals(0L, com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry().usedBytes)

        // 5f. Kiểm chứng ngân sách thực 144 MiB dưới tải đồng thời 12 luồng + hạ ngân sách động (144 MiB -> 24 MiB) khi đang có 30 MiB ghim:
        val full144 = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.HARD_CAP_BYTES
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = full144)
        val fiveMb = (5L * mb).toInt()
        val pinnedSix = (1..6).map { i ->
            val e = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
                url = "https://cdn.example.com/144m_pin_$i.ts",
                entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray(fiveMb), "video/mp2t"),
                pinForCaller = true
            )
            assertNotNull(e)
            e!!
        }
        // Thêm 22 phân đoạn không ghim (22 * 5 MiB = 110 MiB; tổng 30 + 110 = 140 MiB <= 144 MiB)
        for (i in 1..25) {
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
                url = "https://cdn.example.com/144m_lru_$i.ts",
                entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray(fiveMb), "video/mp2t"),
                pinForCaller = false
            )
            val snapStep = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry()
            assertTrue(snapStep.usedBytes + snapStep.reservedBytes <= full144)
            assertTrue(snapStep.peakLiveBytes <= full144)
        }
        // Khi hệ thống báo thiếu RAM (hạ target từ 144 MiB xuống 24 MiB trong lúc 30 MiB vẫn đang ghim):
        // 1) Toàn bộ 110 MiB không ghim bị xả sạch ngay lập tức -> usedBytes còn đúng 30 MiB!
        // 2) budgetBytes giữ mức sàn an toàn >= liveNow (30 MiB <= 144 MiB), targetBudgetBytes = 24 MiB chặn 100% lượt nạp mới!
        val effDuringDrain = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.applyTargetBudgetForTestOrRuntime(24L * mb)
        val drainSnap = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry()
        assertEquals(30L * mb, drainSnap.usedBytes)
        assertEquals(30L * mb, effDuringDrain)
        assertEquals(24L * mb, drainSnap.targetBudgetBytes)
        assertEquals(6, drainSnap.pinnedEntries)
        assertNull(
            com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.putEntryForTestOrRuntime(
                url = "https://cdn.example.com/blocked_during_drain.ts",
                entry = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.CacheEntry(ByteArray((1L * mb).toInt()), "video/mp2t"),
                pinForCaller = false
            )
        )
        // Ngay khi 6 luồng đọc hoàn tất và nhả ghim -> usedBytes về 0 và budgetBytes tự hạ về đúng 24 MiB!
        pinnedSix.forEach { com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.releasePinnedEntry(it) }
        val afterDrain = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry()
        assertEquals(0L, afterDrain.usedBytes)
        assertEquals(0, afterDrain.pinnedEntries)
        assertEquals(24L * mb, afterDrain.budgetBytes)
        assertTrue(afterDrain.peakLiveBytes <= full144)
        // 6. DuyBox Ultra v6.6.0: Unified Multi-Phone Hub SSRF & Path Allowlist
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerHubTargetPure("192.168.1.114", "192.168.1.240"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerHubTargetPure("192.168.1.114", "192.168.1.114"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerHubTargetPure("192.168.1.114", "127.0.0.1"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerHubTargetPure("192.168.1.114", "169.254.1.2"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerHubTargetPure("192.168.1.114", "192.168.50.10"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerHubTargetPure("192.168.1.114", "8.8.8.8"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/peer-health"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/status"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/tv/rooms.json"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/tvbox-screen.jpg?tv=192.168.1.218&v=1"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/tv/action?tv=192.168.1.218"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/web/auth"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/proxy?url=http://1.1.1.1"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/local/abc"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isAllowedPeerProxyPathPure("/bt/devices.json"))
        // 7. Strict Exclusive 1-to-1 Bluetooth Device Lock (prevents speaker/remote leaking to another TV!)
        val bose = com.duytv.duybox.engine.DuyBoxWebControlCenter.LockedBtDevice("aa:bb:cc:11:22:33", "Loa Bose", "SPEAKER")
        val lock1 = com.duytv.duybox.engine.DuyBoxWebControlCenter.assignExclusiveBtDevicePure(emptyMap(), "192.168.1.169", bose)
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isBtDeviceAllowedForTvPure(lock1, "AA:BB:CC:11:22:33", "192.168.1.169"))
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isBtDeviceAllowedForTvPure(lock1, "AA:BB:CC:11:22:33", "192.168.1.218"))
        val lock2 = com.duytv.duybox.engine.DuyBoxWebControlCenter.assignExclusiveBtDevicePure(lock1, "192.168.1.218", bose)
        assertFalse(com.duytv.duybox.engine.DuyBoxWebControlCenter.isBtDeviceAllowedForTvPure(lock2, "AA:BB:CC:11:22:33", "192.168.1.169"))
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isBtDeviceAllowedForTvPure(lock2, "AA:BB:CC:11:22:33", "192.168.1.218"))
        assertEquals(0, lock2["192.168.1.169"].orEmpty().size)
        val lock3 = com.duytv.duybox.engine.DuyBoxWebControlCenter.removeBtDeviceLockPure(lock2, "aa:bb:cc:11:22:33")
        assertTrue(com.duytv.duybox.engine.DuyBoxWebControlCenter.isBtDeviceAllowedForTvPure(lock3, "AA:BB:CC:11:22:33", "192.168.1.169"))

        // 8. Independent YouTube TV InnerTube JSON parsing & thumbnailUrl
        val fakeInnerTube = """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"LXb3EKWsInQ","title":{"runs":[{"text":"COSTA RICA IN 4K 60fps HDR"}]},"ownerText":{"runs":[{"text":"Jacob + Katie Schwarz"}]},"lengthText":{"simpleText":"5:14"},"shortViewCountText":{"simpleText":"100M views"}}}]}}]}}}}}"""
        val ytItems = com.duytv.duybox.engine.YouTubeAndLiveTvCatalogEngine.parseYtInitialDataVideos(fakeInnerTube)
        assertEquals(1, ytItems.size)
        assertEquals("https://i.ytimg.com/vi/LXb3EKWsInQ/hqdefault.jpg", ytItems[0].thumbnailUrl)
        assertEquals("https://www.youtube.com/watch?v=LXb3EKWsInQ", ytItems[0].watchUrl)

        // 9. F20-BTmouse-1 Bluetooth Mouse / Consumer Control vpKey normalization & room routing
        val vpMouse = com.duytv.duybox.engine.BluetoothRemoteEngine.buildVendorProductKey(1408, 962, "F20-BTmouse-1 Mouse")
        val vpConsumer = com.duytv.duybox.engine.BluetoothRemoteEngine.buildVendorProductKey(1408, 962, "F20-BTmouse-1 Consumer Control")
        assertEquals("1408:962:f20-btmouse-1", vpMouse)
        assertEquals(vpMouse, vpConsumer)
        val f20Room = com.duytv.duybox.engine.BluetoothRemoteEngine.LockedTvRoom(
            tvIp = "192.168.1.218",
            tvName = "Phòng Khách SHIELD",
            lockedRemoteName = "F20-BTmouse-1",
            lockedRemoteDescriptors = setOf("CB:4C:3F:65:1C:66"),
            vendorProductSiblingKey = "f20-btmouse-1"
        )
        assertEquals(
            "192.168.1.218",
            com.duytv.duybox.engine.BluetoothRemoteEngine.resolveLockedTvIpPure(
                rooms = listOf(f20Room),
                descriptor = "bede33df329d30a0a9b63b9d7d284046f601688d",
                vpKey = vpMouse,
                fallbackPrimaryTvIp = "192.168.1.169"
            )
        )

        // 10. TAB_YOUTUBE_TV (activeTabIdx = 3) mouse hit-testing on filter row & 4x2 cards
        val ytCards = List(8) { idx ->
            com.duytv.duybox.engine.DuyBoxTvPresentationEngine.DashboardCardItem(
                badge = "▶ 4K",
                title = "Video $idx",
                subtitle = "Channel",
                streamUrl = "https://www.youtube.com/watch?v=LXb3EKWsInQ"
            )
        }
        val ytSnap = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TvDashboardSnapshot(
            activeTabIdx = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.TAB_YOUTUBE_TV,
            filterLabels = listOf("Nổi bật", "Thời sự", "Bóng đá"),
            selectedFilterIdx = 0,
            cards = ytCards
        )
        val hitFilter = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(ytSnap, 520f, 250f, emptyList(), emptyList())
        assertEquals("SUB_FILTER", hitFilter.specialZone)
        assertEquals(1, hitFilter.snapshot.cursor.filterIndex)
        val hitCard = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(ytSnap, 600f, 450f, emptyList(), emptyList())
        assertEquals("SUB_CARD", hitCard.specialZone)
        assertEquals(1, hitCard.snapshot.cursor.contentIndex)

        // 11. Linux kernel mouse button mapping (getevent -ql on Z Flip5 reports BTN_MOUSE for left click!)
        assertEquals("LEFT", com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("BTN_MOUSE"))
        assertEquals("LEFT", com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("BTN_LEFT"))
        assertEquals("RIGHT", com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("BTN_RIGHT"))
        assertEquals("RIGHT", com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("BTN_SIDE"))
        assertEquals("RIGHT", com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("BTN_BACK"))
        assertEquals("MIDDLE", com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("BTN_MIDDLE"))
        assertNull(com.duytv.duybox.engine.BluetoothRemoteEngine.mapLinuxMouseButtonToActionPure("KEY_ENTER"))

        // 12. Real Z Flip5 /proc/bus/input/devices parsing for F20-BTmouse-1 Mouse (event11) & Consumer Control (event12)
        val realProcDump = """
            I: Bus=0005 Vendor=32c2 Product=6621 Version=0111
            N: Name="F20-BTmouse-1 Mouse"
            P: Phys=48:bc:e1:d7:0f:87
            S: Sysfs=/devices/virtual/misc/uhid/0005:32C2:6621.0003/input/input18
            U: Uniq=cb:4c:3f:65:1c:66
            H: Handlers=event11 cpufreq sec_key_notifier

            I: Bus=0005 Vendor=32c2 Product=6621 Version=0111
            N: Name="F20-BTmouse-1 Consumer Control"
            P: Phys=48:bc:e1:d7:0f:87
            S: Sysfs=/devices/virtual/misc/uhid/0005:32C2:6621.0003/input/input19
            U: Uniq=cb:4c:3f:65:1c:66
            H: Handlers=event12 cpufreq sec_key_notifier
        """.trimIndent()
        val parsedNodes = com.duytv.duybox.engine.BluetoothRemoteEngine.parseProcBusInputExternalRemotes(realProcDump)
        assertEquals(2, parsedNodes.size)
        assertEquals("F20-BTmouse-1 Mouse", parsedNodes["/dev/input/event11"]?.name)
        assertEquals("F20-BTmouse-1 Consumer Control", parsedNodes["/dev/input/event12"]?.name)
        val node11 = parsedNodes["/dev/input/event11"]!!
        val vp11 = com.duytv.duybox.engine.BluetoothRemoteEngine.buildVendorProductKey(node11.vendorId, node11.productId, node11.name)
        assertEquals(
            "192.168.1.218",
            com.duytv.duybox.engine.BluetoothRemoteEngine.resolveLockedTvIpPure(
                rooms = listOf(f20Room),
                descriptor = "bede33df329d30a0a9b63b9d7d284046f601688d",
                vpKey = vp11,
                fallbackPrimaryTvIp = "192.168.1.169"
            )
        )

        // 13. 4:3 YouTube hqdefault.jpg (480x360) strips 45px baked letterbox bars top & bottom for BOTH 16:9 and 4x2 grid cards
        val crop16x9 = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeCenterCropSrcRectPure(480, 360, 160f, 90f)
        assertEquals(0, crop16x9[0])
        assertEquals(45, crop16x9[1])
        assertEquals(480, crop16x9[2])
        assertEquals(315, crop16x9[3])
        val cropGridCard = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.computeCenterCropSrcRectPure(480, 360, 429.5f, 353f)
        assertEquals(45, cropGridCard[1])
        assertEquals(315, cropGridCard[3])
        assertTrue(cropGridCard[0] > 0 && cropGridCard[2] < 480)
        val hitPlayCta = com.duytv.duybox.engine.DuyBoxTvPresentationEngine.hitTestProjectedTvMouseDetailed(ytSnap, 180f, 250f, emptyList(), emptyList())
        assertEquals("SUB_CTA_PLAY", hitPlayCta.specialZone)

        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.resetForUnitTest(budgetBytes = 96L * mb)
    }
}
