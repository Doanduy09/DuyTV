package com.duytv.app.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class UniversalDeviceAdaptationTest {

    @Test
    fun `lab test 8 Android device classes auto-adapt UI shell, Surface, gestures, orientation, codec and network`() {
        val fullHwCodecs = HardwareOptimizer.HardwareCodecCapabilities(
            hasHwHevc = true, hasHwAv1 = true, hasHwVp9 = true, hasHw4k = true
        )
        val midTvCodecs = HardwareOptimizer.HardwareCodecCapabilities(
            hasHwHevc = true, hasHwAv1 = false, hasHwVp9 = true, hasHw4k = false
        )
        val legacyBoxCodecs = HardwareOptimizer.HardwareCodecCapabilities(
            hasHwHevc = false, hasHwAv1 = false, hasHwVp9 = false, hasHw4k = false
        )

        // 1. Điện thoại cầm dọc (390dp, 8GB RAM, Wi-Fi)
        val phoneWifi = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = false,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.PHONE_ULTRAWIDE,
            screenWidthDp = 390,
            isInMultiWindow = false,
            totalRamMb = 8192L,
            sdkInt = 34,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.UiShellMode.MOBILE_BOTTOM_BAR, phoneWifi.uiShellMode)
        assertEquals(HardwareOptimizer.InputMode.TOUCH_MOBILE, phoneWifi.inputMode)
        assertEquals(HardwareOptimizer.SurfaceMode.SURFACE_VIEW, phoneWifi.surfaceMode)
        assertTrue(phoneWifi.shouldAutoLandscapePlayer)
        assertTrue(phoneWifi.allowPlayerTouchGestures)
        assertEquals(Int.MAX_VALUE, phoneWifi.maxVideoWidth)

        // 2. Điện thoại dùng mạng di động 4G/5G (Metered -> tự hạ 720p / 2.5Mbps tiết kiệm data)
        val phone4g = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = false,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.PHONE_STANDARD,
            screenWidthDp = 412,
            isInMultiWindow = false,
            totalRamMb = 8192L,
            sdkInt = 34,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = true
        )
        assertTrue(phone4g.isMeteredNetwork)
        assertEquals(1280, phone4g.maxVideoWidth)
        assertEquals(720, phone4g.maxVideoHeight)
        assertEquals(2_500_000, phone4g.maxVideoBitrate)

        // 3. Điện thoại gập Z Fold — Màn hình phụ (340dp -> BottomBar + TextureView chống chớp khi mở)
        val foldCover = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = false,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.FOLDABLE_COVER,
            screenWidthDp = 340,
            isInMultiWindow = false,
            totalRamMb = 12288L,
            sdkInt = 34,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.UiShellMode.MOBILE_BOTTOM_BAR, foldCover.uiShellMode)
        assertEquals(HardwareOptimizer.SurfaceMode.TEXTURE_VIEW, foldCover.surfaceMode)
        assertTrue(foldCover.shouldAutoLandscapePlayer)

        // 4. Điện thoại gập Z Fold — Màn hình mở rộng (720dp -> NavigationRail + TextureView)
        val foldOpen = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = false,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.FOLDABLE_UNFOLDED,
            screenWidthDp = 720,
            isInMultiWindow = false,
            totalRamMb = 12288L,
            sdkInt = 34,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.UiShellMode.TABLET_NAV_RAIL, foldOpen.uiShellMode)
        assertEquals(HardwareOptimizer.SurfaceMode.TEXTURE_VIEW, foldOpen.surfaceMode)
        assertFalse(foldOpen.shouldAutoLandscapePlayer)

        // 5. Máy tính bảng (Xiaomi Pad 7 Pro 1163dp, 12GB RAM) — Toàn màn hình vs Chia đôi màn hình (Multi-Window)
        val tabletFull = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = false,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.TABLET_WIDE,
            screenWidthDp = 1163,
            isInMultiWindow = false,
            totalRamMb = 12288L,
            sdkInt = 34,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.UiShellMode.TABLET_NAV_RAIL, tabletFull.uiShellMode)
        assertEquals(HardwareOptimizer.SurfaceMode.SURFACE_VIEW, tabletFull.surfaceMode)
        assertTrue(tabletFull.allowPlayerTouchGestures)

        val tabletSplit = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = false,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.TABLET_WIDE,
            screenWidthDp = 560,
            isInMultiWindow = true,
            totalRamMb = 12288L,
            sdkInt = 34,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.SurfaceMode.TEXTURE_VIEW, tabletSplit.surfaceMode)

        // 6. Smart TV RAM yếu (Casper ATV R1 — 1.5GB RAM, Android 9 -> TV TopBar, SurfaceView, tắt touch gesture chống Air Mouse, 1080p/6Mbps)
        val casperTv = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = true,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.TV_CINEMA,
            screenWidthDp = 960,
            isInMultiWindow = false,
            totalRamMb = 1536L,
            sdkInt = 28,
            codecCaps = midTvCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.UiShellMode.TV_TOP_BAR, casperTv.uiShellMode)
        assertEquals(HardwareOptimizer.InputMode.TV_REMOTE, casperTv.inputMode)
        assertEquals(HardwareOptimizer.SurfaceMode.SURFACE_VIEW, casperTv.surfaceMode)
        assertFalse(casperTv.shouldAutoLandscapePlayer)
        assertFalse(casperTv.allowPlayerTouchGestures)
        assertEquals(1920, casperTv.maxVideoWidth)
        assertEquals(6_000_000, casperTv.maxVideoBitrate)

        // 7. TV Box Android 7.1 đời cũ 1GB RAM không có HW HEVC -> tự ép 720p / 5Mbps & chỉ ưu tiên H.264 AVC
        val legacyBox = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = true,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.TV_CINEMA,
            screenWidthDp = 960,
            isInMultiWindow = false,
            totalRamMb = 1024L,
            sdkInt = 25,
            codecCaps = legacyBoxCodecs,
            isMeteredNetwork = false
        )
        assertEquals(1280, legacyBox.maxVideoWidth)
        assertEquals(720, legacyBox.maxVideoHeight)
        assertEquals(5_000_000, legacyBox.maxVideoBitrate)
        assertEquals(listOf("video/avc"), legacyBox.preferredVideoMimeTypes)
        assertTrue(legacyBox.autoTuneSummary.contains("720p"))

        // 8. NVIDIA Shield TV Pro (3GB RAM, Android 11, HW HEVC + 4K) -> bung tối đa 4K + ưu tiên HW codec
        val shieldTv = HardwareOptimizer.computeAdaptiveDeviceConfig(
            isTv = true,
            screenFormFactor = HardwareOptimizer.ScreenFormFactor.TV_CINEMA,
            screenWidthDp = 960,
            isInMultiWindow = false,
            totalRamMb = 3072L,
            sdkInt = 30,
            codecCaps = fullHwCodecs,
            isMeteredNetwork = false
        )
        assertEquals(HardwareOptimizer.UiShellMode.TV_TOP_BAR, shieldTv.uiShellMode)
        assertEquals(Int.MAX_VALUE, shieldTv.maxVideoWidth)
        assertEquals(Int.MAX_VALUE, shieldTv.maxVideoBitrate)
        assertTrue(shieldTv.preferredVideoMimeTypes.contains("video/av01"))
        assertTrue(shieldTv.preferredVideoMimeTypes.contains("video/hevc"))
    }

    @Test
    fun `lab test MediaCodecList software-only decoders are never misclassified as hardware 4K`() {
        val swOnly = HardwareOptimizer.computeCodecCapabilities(
            listOf(
                HardwareOptimizer.CodecInfoSummary("OMX.google.hevc.decoder", "video/hevc", isHardware = false, maxWidth = 3840, maxHeight = 2160),
                HardwareOptimizer.CodecInfoSummary("c2.android.av1.decoder", "video/av01", isHardware = false, maxWidth = 3840, maxHeight = 2160),
                HardwareOptimizer.CodecInfoSummary("OMX.realtek.video.decoder.avc", "video/avc", isHardware = true, maxWidth = 1920, maxHeight = 1080)
            )
        )
        assertFalse(swOnly.hasHwHevc)
        assertFalse(swOnly.hasHwAv1)
        assertFalse(swOnly.hasHw4k)

        val hwModern = HardwareOptimizer.computeCodecCapabilities(
            listOf(
                HardwareOptimizer.CodecInfoSummary("c2.qti.hevc.decoder", "video/hevc", isHardware = true, maxWidth = 3840, maxHeight = 2160),
                HardwareOptimizer.CodecInfoSummary("c2.qti.av1.decoder", "video/av01", isHardware = true, maxWidth = 3840, maxHeight = 2160)
            )
        )
        assertTrue(hwModern.hasHwHevc)
        assertTrue(hwModern.hasHwAv1)
        assertTrue(hwModern.hasHw4k)
    }

    @Test
    fun `lab test real loopback UDP 8991 discovery and TCP 8990 multi-TV Companion control round-trip`() = runBlocking {
        val running = AtomicBoolean(true)
        val receivedCommands = CopyOnWriteArrayList<String>()
        var currentName = "TV Casper R1"

        val udpServer = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 250 }
        val tcpServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 250 }
        val udpPort = udpServer.localPort
        val tcpPort = tcpServer.localPort

        fun mockInfoJson(): String =
            """{"status":"ok","app":"DuyTV","version":"2.9.0","id":"casper123","name":"$currentName","brand":"CASPER","model":"ATV R1","device_type":"SMART_TV","soc":"Realtek Media SoC","ram_mb":1536,"ip":"127.0.0.1","port":$tcpPort,"volume_percent":55}"""

        val udpThread = Thread {
            val buf = ByteArray(1024)
            while (running.get()) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    udpServer.receive(p)
                    val msg = String(p.data, 0, p.length, Charsets.UTF_8)
                    if (msg.contains("DUYTV_DISCOVER")) {
                        val reply = mockInfoJson().toByteArray(Charsets.UTF_8)
                        udpServer.send(DatagramPacket(reply, reply.size, p.address, p.port))
                    }
                } catch (_: Exception) {}
            }
        }.apply { start() }

        val tcpThread = Thread {
            while (running.get()) {
                try {
                    tcpServer.accept().use { client ->
                        client.soTimeout = 1000
                        val line = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8)).readLine().orEmpty()
                        receivedCommands.add(line)
                        val out = OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8)
                        when {
                            line.contains("\"action\":\"info\"") -> out.write(mockInfoJson() + "\n")
                            line.contains("\"action\":\"rename\"") -> {
                                val m = Regex("\"name\":\"([^\"]+)\"").find(line)
                                if (m != null) currentName = m.groupValues[1]
                                out.write(mockInfoJson() + "\n")
                            }
                            else -> out.write("""{"status":"ok","command":"received"}""" + "\n")
                        }
                        out.flush()
                    }
                } catch (_: Exception) {}
            }
        }.apply { start() }

        try {
            // 1. Tự phát hiện TV qua UDP loopback (mô phỏng Phone quét LAN thấy TV)
            val viaUdp = TvCompanionClient.discoverLanTvs(
                knownIps = emptyList(),
                broadcastAddress = "127.0.0.1",
                udpPort = udpPort,
                tcpPort = tcpPort,
                timeoutMs = 500
            )
            assertEquals(1, viaUdp.size)
            assertEquals("TV Casper R1", viaUdp.first().name)
            assertEquals("SMART_TV", viaUdp.first().deviceType)
            assertEquals(1536L, viaUdp.first().ramMb)

            // 2. Gửi lệnh giọng nói tự nhiên từ Phone -> TV qua TCP
            val sent = TvCompanionClient.sendVoiceCommand("127.0.0.1", "mở sctv 9", tcpPort)
            assertTrue(sent)
            assertTrue(receivedCommands.any { it.contains("mở sctv 9") })

            // 3. Đổi tên phòng qua TCP -> kiểm chứng lại qua TCP fallback (khi UDP bị router chặn!)
            val renameResp = TvCompanionClient.sendAction("127.0.0.1", "rename", mapOf("name" to "Phòng Khách"), tcpPort)
            assertNotNull(renameResp)
            assertTrue(renameResp!!.contains("Phòng Khách"))

            val viaTcpFallback = TvCompanionClient.discoverLanTvs(
                knownIps = listOf("127.0.0.1"),
                broadcastAddress = "127.0.0.1",
                udpPort = 1, // Cố tình dùng cổng UDP sai để ép fallback TCP
                tcpPort = tcpPort,
                timeoutMs = 350
            )
            assertEquals(1, viaTcpFallback.size)
            assertEquals("Phòng Khách", viaTcpFallback.first().name)
        } finally {
            running.set(false)
            try { udpServer.close() } catch (_: Exception) {}
            try { tcpServer.close() } catch (_: Exception) {}
            udpThread.join(1000)
            tcpThread.join(1000)
        }
    }
}
