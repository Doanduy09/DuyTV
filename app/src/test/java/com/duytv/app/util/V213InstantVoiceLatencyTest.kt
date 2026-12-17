package com.duytv.app.util

import com.duytv.app.data.EpgManager
import com.duytv.app.data.MovieRepository
import com.duytv.app.data.TvChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V213InstantVoiceLatencyTest {

    private val channels = MovieRepository.getVerifiedOfficialChannels()

    @Test
    fun `instant 0ms partial dispatch triggers on unambiguous complete commands including salutations`() {
        val instantCases = listOf(
            "mở VTV3",
            "vtv2",
            "bật HTV7",
            "xem THVL1",
            "mở THVL4",
            "mở SCTV9",
            "xem SCTV 14",
            "bật SCTV20",
            "mở VTC3",
            "mở đài Đồng Tháp",
            "antv",
            "qpvn",
            "tăng âm lượng lên 60%",
            "giảm âm lượng xuống 25",
            "âm lượng 50",
            "nhỏ xuống 30",
            "tăng thêm 20 phần trăm",
            "tăng 3 nấc",
            "giảm một nửa",
            "tăng gấp đôi",
            "mở hết cỡ loa",
            "vừa đủ nghe",
            "cho âm lượng về mo",
            "lâm ơi tạm dừng",
            "em ơi mở VTV3",
            "lâm ơi tăng âm lượng 50%",
            "em hãy chuyển kênh tiếp",
            "trợ lý ơi về trang chủ",
            "tạm dừng",
            "dừng",
            "kênh tiếp",
            "kênh trước",
            "tập tiếp theo",
            "tập trước",
            "bỏ qua mở đầu",
            "rõ lời thoại",
            "bật phụ đề",
            "tràn viền",
            "đổi server",
            "hẹn giờ tắt 30 phút",
            "tắt hẹn giờ",
            "chế độ ban đêm",
            "khóa trẻ em",
            "hình trong hình",
            "tắt màn hình chỉ nghe tiếng",
            "tua tới 30 giây",
            "tua qua đoạn này",
            "mở tập 12",
            "chuyển sang HDMI 1",
            "mở phim lẻ",
            "mở phim bộ thuyết minh",
            "về trang chủ"
        )
        for (phrase in instantCases) {
            val plan = VoiceCommandParser.evaluatePartialDispatch(phrase)
            assertEquals(
                "Expected INSTANT (0ms) for '$phrase' but got $plan",
                PartialDispatchMode.INSTANT,
                plan.mode
            )
            assertEquals("Expected delayMs=0 for '$phrase'", 0L, plan.delayMs)
        }
    }

    @Test
    fun `short confirm tier protects extendable Vietnamese phrases from mid-sentence hijack`() {
        val shortConfirmCases = listOf(
            "mở VTV1",
            "mở SCTV1",
            "mở SCTV2",
            "mở VTC1",
            "kênh 5",
            "tăng âm lượng",
            "giảm âm lượng",
            "to lên",
            "nhỏ lại",
            "âm lượng 5",
            "tắt tivi",
            "tắt màn hình",
            "quay lại",
            "tiếp tục",
            "tắt tiếng",
            "mở YouTube",
            "mở Netflix",
            "mở phim bộ",
            "tua tới 5 phút",
            "hẹn giờ tắt 1 tiếng",
            "mở tập 1"
        )
        for (phrase in shortConfirmCases) {
            val plan = VoiceCommandParser.evaluatePartialDispatch(phrase)
            assertEquals(
                "Expected SHORT_CONFIRM for '$phrase' but got $plan",
                PartialDispatchMode.SHORT_CONFIRM,
                plan.mode
            )
            assertTrue(
                "Expected tight confirm delay 350..550ms for '$phrase' but got ${plan.delayMs}ms",
                plan.delayMs in 350L..550L
            )
        }
    }

    @Test
    fun `word by word partial speech stream simulation executes at exact optimal token`() {
        // 1. "mở" -> "mở VTV" -> "mở VTV3" (0ms instant)
        assertEquals(PartialDispatchMode.WAIT_MORE, VoiceCommandParser.evaluatePartialDispatch("mở").mode)
        assertEquals(PartialDispatchMode.WAIT_MORE, VoiceCommandParser.evaluatePartialDispatch("mở VTV").mode)
        assertEquals(PartialDispatchMode.INSTANT, VoiceCommandParser.evaluatePartialDispatch("mở VTV3").mode)
        val vtv3 = VoiceCommandParser.parse("mở VTV3", channels) as VoiceCommand.SwitchChannel
        assertTrue(vtv3.channel.name.startsWith("VTV3", ignoreCase = true))

        // 2. "tăng âm lượng" (short confirm 500ms) -> "tăng âm lượng lên 60%" (0ms instant!)
        assertEquals(PartialDispatchMode.SHORT_CONFIRM, VoiceCommandParser.evaluatePartialDispatch("tăng âm lượng").mode)
        assertEquals(PartialDispatchMode.INSTANT, VoiceCommandParser.evaluatePartialDispatch("tăng âm lượng lên 60%").mode)
        assertEquals(VoiceCommand.SetVolumePercent(60, 1), VoiceCommandParser.parse("tăng âm lượng lên 60%", channels))

        // 3. "mở SCTV" (wait) -> "mở SCTV 1" (short confirm 450ms) -> "mở SCTV 14" (0ms instant!)
        assertEquals(PartialDispatchMode.WAIT_MORE, VoiceCommandParser.evaluatePartialDispatch("mở SCTV").mode)
        assertEquals(PartialDispatchMode.SHORT_CONFIRM, VoiceCommandParser.evaluatePartialDispatch("mở SCTV 1").mode)
        assertEquals(PartialDispatchMode.INSTANT, VoiceCommandParser.evaluatePartialDispatch("mở SCTV 14").mode)
        val sctv14 = VoiceCommandParser.parse("mở SCTV 14", channels) as VoiceCommand.SwitchChannel
        assertEquals("sctv14", MovieRepository.normalizeChannelKey(sctv14.channel.name))

        // 4. "tắt tivi" (short confirm 520ms) -> "tắt tivi sau" (wait) -> "tắt tivi sau 30 phút" (0ms instant SleepTimer, NOT Power!)
        assertEquals(PartialDispatchMode.SHORT_CONFIRM, VoiceCommandParser.evaluatePartialDispatch("tắt tivi").mode)
        assertEquals(PartialDispatchMode.WAIT_MORE, VoiceCommandParser.evaluatePartialDispatch("tắt tivi sau").mode)
        assertEquals(PartialDispatchMode.INSTANT, VoiceCommandParser.evaluatePartialDispatch("tắt tivi sau 30 phút").mode)
        assertEquals(VoiceCommand.SetSleepTimer(30, "30 phút"), VoiceCommandParser.parse("tắt tivi sau 30 phút", channels))

        // 5. Free movie & YouTube search NEVER cut off prematurely
        for (partial in listOf("mở phim", "mở phim Avengers", "mở phim Avengers Endgame", "tìm bài em ơi", "xem lại VTV3")) {
            assertEquals(
                "Expected WAIT_MORE for '$partial'",
                PartialDispatchMode.WAIT_MORE,
                VoiceCommandParser.evaluatePartialDispatch(partial).mode
            )
        }
    }

    @Test
    fun `real-time latency benchmark across 1000 channels meets strict sub-millisecond budget`() {
        val hugePlaylist = channels + (1..1000).map { i ->
            TvChannel(
                id = "bench_$i",
                name = "Kênh Truyền Hình HD $i",
                streamUrl = "https://example.com/live/$i.m3u8"
            )
        }

        // Warm up JIT & ChannelLookupIndex
        VoiceCommandParser.resolveBestCommand(listOf("mở VTV3", "mở vê tê vê 3"), hugePlaylist)
        VoiceCommandParser.evaluatePartialDispatch("lâm ơi tăng âm lượng lên 60%")

        val partialSamples = listOf(
            "mở VTV3", "tăng âm lượng lên 60%", "mở SCTV 14", "tắt tivi sau 30 phút",
            "mở phim Avengers Endgame", "lâm ơi tạm dừng", "nhỏ xuống 25", "mở đài Vĩnh Long 2"
        )
        val tPartial0 = System.nanoTime()
        val partialLoops = 500
        repeat(partialLoops) { i ->
            VoiceCommandParser.evaluatePartialDispatch(partialSamples[i % partialSamples.size])
        }
        val avgPartialUs = (System.nanoTime() - tPartial0) / 1000.0 / partialLoops

        val candidateBatches = listOf(
            listOf("mở VTV3", "mở vê tê vê ba", "ở VTV3", "vtv 3", "bật VTV3"),
            listOf("em mở bài hát cover 7", "em mở bài hát sever 7", "mở HTV7", "hát tê vê 7", "htv7"),
            listOf("tăng âm lượng lên 60%", "tăng âm lượng 60", "tăng lên 60%", "âm lượng 60", "to lên 60"),
            listOf("mở sctv 14", "mở sctv mười bốn", "xctv 14", "sctv14", "mở đài sctv 14")
        )
        val tParse0 = System.nanoTime()
        val resolveLoops = 200
        repeat(resolveLoops) { i ->
            val (_, cmd) = VoiceCommandParser.resolveBestCommand(candidateBatches[i % candidateBatches.size], hugePlaylist)
            assertNotEquals(VoiceCommand.Unknown::class, cmd::class)
        }
        val avgResolveMs = (System.nanoTime() - tParse0) / 1_000_000.0 / resolveLoops

        println("VOICE_BENCHMARK_RESULT: avgPartialEval=${"%.3f".format(avgPartialUs)}us (${"%.4f".format(avgPartialUs / 1000.0)}ms), avgResolveBest1000Ch=${"%.3f".format(avgResolveMs)}ms")
        assertTrue("Partial evaluation must stay < 1.0ms (actual ${avgPartialUs / 1000.0}ms)", avgPartialUs < 1000.0)
        assertTrue("Single-pass 5-candidate resolve over 1000 channels must stay < 10.0ms (actual ${avgResolveMs}ms)", avgResolveMs < 10.0)
    }

    @Test
    fun `channel lookup index invalidates immediately when channel list updates`() {
        val listA = listOf(
            TvChannel(id = "a1", name = "VTV1 HD", streamUrl = "https://example.com/vtv1.m3u8")
        )
        val listB = listOf(
            TvChannel(id = "b1", name = "VTV1 HD", streamUrl = "https://example.com/vtv1.m3u8"),
            TvChannel(id = "b2", name = "SCTV14 HD", streamUrl = "https://example.com/sctv14.m3u8")
        )
        val firstMatch = VoiceCommandParser.parse("mở sctv 14", listA)
        assertTrue(firstMatch !is VoiceCommand.SwitchChannel)

        val secondMatch = VoiceCommandParser.parse("mở sctv 14", listB)
        assertTrue("Expected newly added SCTV14 to resolve immediately", secondMatch is VoiceCommand.SwitchChannel)
        assertEquals("SCTV14 HD", (secondMatch as VoiceCommand.SwitchChannel).channel.name)
    }

    @Test
    fun `epg manager increments reactive revision flow when realtime epg json loads`() {
        val beforeRev = EpgManager.epgRevision.value
        val nowSec = System.currentTimeMillis() / 1000L
        val sampleJson = """
            {
              "channels": {
                "vtv1": [
                  [${nowSec - 600}, ${nowSec + 1800}, "Thời sự 19h Trực Tiếp"]
                ]
              }
            }
        """.trimIndent()
        val loadedCount = EpgManager.loadRealtimeEpgJson(sampleJson)
        assertEquals(1, loadedCount)
        assertEquals(beforeRev + 1, EpgManager.epgRevision.value)
        val current = EpgManager.getCurrentProgramInfo("VTV1 HD", nowSec * 1000L)
            ?: throw AssertionError("Expected non-null LiveProgramInfo")
        assertTrue("Expected realtime EPG info", current.isRealtime)
        assertTrue("Expected live EPG title, got ${current.title}", current.title.contains("Thời sự 19h"))
        assertTrue("Expected positive EPG progress fraction", current.progressFraction(nowSec * 1000L) > 0f)
    }
}
