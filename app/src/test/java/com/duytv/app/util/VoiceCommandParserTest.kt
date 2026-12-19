package com.duytv.app.util

import com.duytv.app.data.MovieRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandParserTest {

    private val channels = MovieRepository.getVerifiedOfficialChannels()

    @Test
    fun `test verified channel list is non-empty`() {
        assertTrue(channels.isNotEmpty())
    }

    @Test
    fun `test real Shield TV STT phonetic errors resolve to HTV7`() {
        val inputs = listOf(
            "em mở bài hát cover 7 cho anh",
            "em mở bài hát sever 7",
            "em mở bài hát sevo 7",
            "em ở đài HTV7",
            "mở bài htv7",
            "hát tôi vô bạn",
            "mở đài hát tê vê bảy"
        )
        for (raw in inputs) {
            val cmd = VoiceCommandParser.parse(raw, channels)
            assertTrue("Expected SwitchChannel for '$raw' but got $cmd", cmd is VoiceCommand.SwitchChannel)
            val ch = (cmd as VoiceCommand.SwitchChannel).channel
            assertTrue("Expected HTV7 for '$raw' but got ${ch.name}", ch.name.contains("HTV7", ignoreCase = true))
        }
    }

    @Test
    fun `test regional and flagship channels without numbers`() {
        val vtvCmd = VoiceCommandParser.parse("mở vtv", channels) as VoiceCommand.SwitchChannel
        assertTrue(vtvCmd.channel.name.startsWith("VTV1", ignoreCase = true))

        val htvCmd = VoiceCommandParser.parse("bật htv", channels) as VoiceCommand.SwitchChannel
        assertTrue(htvCmd.channel.name.startsWith("HTV7", ignoreCase = true))

        val thvlCmd = VoiceCommandParser.parse("mở đài vĩnh long cho anh", channels) as VoiceCommand.SwitchChannel
        assertTrue(thvlCmd.channel.name.contains("THVL1", ignoreCase = true))

        val lamThvlCmd1 = VoiceCommandParser.parse("lâm ơi mở đài vĩnh long", channels) as VoiceCommand.SwitchChannel
        assertTrue(lamThvlCmd1.channel.name.contains("THVL1", ignoreCase = true))

        val lamThvlCmd2 = VoiceCommandParser.parse("lâm em mở đài vĩnh long cho anh", channels) as VoiceCommand.SwitchChannel
        assertTrue(lamThvlCmd2.channel.name.contains("THVL1", ignoreCase = true))

        val dtCmd = VoiceCommandParser.parse("mở đài đồng tháp", channels) as VoiceCommand.SwitchChannel
        assertTrue(dtCmd.channel.name.contains("Đồng Tháp", ignoreCase = true) || dtCmd.channel.name.contains("THĐT", ignoreCase = true))

        val thdtCmd = VoiceCommandParser.parse("xem thdt", channels) as VoiceCommand.SwitchChannel
        assertTrue(thdtCmd.channel.name.contains("Đồng Tháp", ignoreCase = true) || thdtCmd.channel.name.contains("THĐT", ignoreCase = true))
    }

    @Test
    fun `test general TV command never falls back to Unknown or YouTube`() {
        val genericCommands = listOf("mở đài", "em ở đài", "xem đài", "bật tivi", "mở truyền hình")
        for (raw in genericCommands) {
            val cmd = VoiceCommandParser.parse(raw, channels)
            assertTrue("Expected SwitchChannel for '$raw' but got $cmd", cmd is VoiceCommand.SwitchChannel)
        }
    }

    @Test
    fun `test lattice candidate scoring prefers TV channel over music hallucination`() {
        val candidates = listOf(
            "em mở bài hát Bolero 7 cho anh",
            "em mở bài hát cover 7 cho anh"
        )
        val best = VoiceCommandParser.selectBestCandidate(candidates, channels)
        val cmd = VoiceCommandParser.parse(best, channels)
        assertTrue(cmd is VoiceCommand.SwitchChannel)
        assertTrue((cmd as VoiceCommand.SwitchChannel).channel.name.contains("HTV7", ignoreCase = true))

        val candidates2 = listOf("Em ở khách", "em ở đài", "em mở đài")
        val best2 = VoiceCommandParser.selectBestCandidate(candidates2, channels)
        val cmd2 = VoiceCommandParser.parse(best2, channels)
        assertTrue(cmd2 is VoiceCommand.SwitchChannel)
    }

    @Test
    fun `test playback volume seek speed episode and app commands`() {
        assertEquals(VoiceCommand.AdjustVolume(true), VoiceCommandParser.parse("tăng âm lượng lên", channels))
        assertEquals(VoiceCommand.AdjustVolume(false), VoiceCommandParser.parse("giảm âm lượng", channels))
        assertEquals(VoiceCommand.ToggleMute, VoiceCommandParser.parse("tắt tiếng", channels))
        assertEquals(VoiceCommand.SkipIntro, VoiceCommandParser.parse("bỏ qua mở đầu", channels))
        assertEquals(VoiceCommand.ToggleClearDialog, VoiceCommandParser.parse("rõ lời thoại", channels))

        val ep = VoiceCommandParser.parse("mở tập 12", channels)
        assertEquals(VoiceCommand.SwitchEpisode(12), ep)

        val seek = VoiceCommandParser.parse("tua tới 5 phút", channels)
        assertTrue(seek is VoiceCommand.SeekDelta && seek.deltaSeconds == 300)

        val yt = VoiceCommandParser.parse("mở nhạc Lệ Quyên trên YouTube", channels)
        assertTrue(yt is VoiceCommand.YouTubeSearch)
        assertFalse((yt as VoiceCommand.YouTubeSearch).query.contains("youtube", ignoreCase = true))

        val movie = VoiceCommandParser.parse("mở phim Châu Tinh Trì", channels)
        assertTrue(movie is VoiceCommand.OpenMovie)
        assertNotNull(movie)
    }

    @Test
    fun testSmartUtilitiesVoiceCommands() {
        val sleepCmd = VoiceCommandParser.parse("hẹn giờ tắt 30 phút", channels)
        assertTrue(sleepCmd is VoiceCommand.SetSleepTimer)
        assertEquals(30, (sleepCmd as VoiceCommand.SetSleepTimer).minutes)

        val cancelSleepCmd = VoiceCommandParser.parse("tắt hẹn giờ", channels)
        assertTrue(cancelSleepCmd is VoiceCommand.SetSleepTimer)
        assertEquals(0, (cancelSleepCmd as VoiceCommand.SetSleepTimer).minutes)

        val nightCmd = VoiceCommandParser.parse("bật chế độ dịu mắt ban đêm", channels)
        assertTrue(nightCmd is VoiceCommand.ToggleNightMode)

        val screenOffCmd = VoiceCommandParser.parse("tắt màn hình chỉ nghe tiếng", channels)
        assertTrue(screenOffCmd is VoiceCommand.ActivateScreenOffAudio)

        val lockCmd = VoiceCommandParser.parse("khóa trẻ em", channels)
        assertTrue(lockCmd is VoiceCommand.ToggleTouchLock)

        val pipCmd = VoiceCommandParser.parse("thu nhỏ màn hình", channels)
        assertTrue(pipCmd is VoiceCommand.EnterPip)

        val filterCmd = VoiceCommandParser.parse("đổi bộ lọc điện ảnh", channels)
        assertTrue(filterCmd is VoiceCommand.CycleCinematicFilter)

        val diagCmd = VoiceCommandParser.parse("kiểm tra thông số luồng", channels)
        assertTrue(diagCmd is VoiceCommand.ShowDiagnostics)

        val favCatCmd = VoiceCommandParser.parse("mở phim yêu thích", channels)
        assertTrue(favCatCmd is VoiceCommand.BrowseCategory)
        assertEquals("fav-movies", (favCatCmd as VoiceCommand.BrowseCategory).categoryId)
    }

    @Test
    fun `test universal TV control and accessibility commands`() {
        val volPct = VoiceCommandParser.parse("đặt âm lượng 40%", channels)
        assertTrue(volPct is VoiceCommand.SetVolumePercent)
        assertEquals(40, (volPct as VoiceCommand.SetVolumePercent).percent)

        val followUpVol = VoiceCommandParser.parse("em tăng lên 80% cho anh", channels)
        assertTrue(followUpVol is VoiceCommand.SetVolumePercent)
        assertEquals(80, (followUpVol as VoiceCommand.SetVolumePercent).percent)

        val hdmi = VoiceCommandParser.parse("chuyển sang hdmi 1", channels)
        assertTrue(hdmi is VoiceCommand.SwitchHdmiInput)
        assertEquals("hdmi 1", (hdmi as VoiceCommand.SwitchHdmiInput).inputQuery)

        val nextMedia = VoiceCommandParser.parse("qua bài", channels)
        assertTrue(nextMedia is VoiceCommand.GlobalMediaControl)
        assertEquals(VoiceCommand.MediaKeyAction.NEXT, (nextMedia as VoiceCommand.GlobalMediaControl).action)

        val clickUi = VoiceCommandParser.parse("bấm vào bỏ qua quảng cáo", channels)
        assertTrue(clickUi is VoiceCommand.UiClickText)
        assertEquals("bỏ qua quảng cáo", (clickUi as VoiceCommand.UiClickText).targetText)

        val scrollDown = VoiceCommandParser.parse("cuộn xuống", channels)
        assertTrue(scrollDown is VoiceCommand.UiScroll)
        assertTrue((scrollDown as VoiceCommand.UiScroll).forward)

        val recents = VoiceCommandParser.parse("mở đa nhiệm", channels)
        assertTrue(recents is VoiceCommand.SystemAction)
        assertEquals(VoiceCommand.SystemActionType.RECENTS, (recents as VoiceCommand.SystemAction).type)

        val screenshot = VoiceCommandParser.parse("chụp màn hình", channels)
        assertTrue(screenshot is VoiceCommand.SystemAction)
        assertEquals(VoiceCommand.SystemActionType.SCREENSHOT, (screenshot as VoiceCommand.SystemAction).type)
    }

    @Test
    fun `test GeminiVoiceClient multi-action JSON parsing`() {
        val json = """
            ```json
            {
              "action": "system_action",
              "tts_reply": "Dạ, em giảm âm lượng 30% rồi mở VTV1 cho anh",
              "actions": [
                {"action": "set_volume_percent", "target": "30"},
                {"action": "play_tv", "query": "VTV1"}
              ]
            }
            ```
        """.trimIndent()
        val parsed = GeminiVoiceClient.parseResponseJson(json)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.actions.size)
        assertEquals("set_volume_percent", parsed.actions[0].action)
        assertEquals("30", parsed.actions[0].target)
        assertEquals("play_tv", parsed.actions[1].action)
        assertEquals("VTV1", parsed.actions[1].query)
    }

    @Test
    fun `test movie category commands do not hijack into TV channels`() {
        val channelsWithMovieChannel = channels + com.duytv.app.data.TvChannel(
            id = "test_phim",
            name = "Phim Hay TV",
            streamUrl = "https://example.com/live.m3u8"
        )
        val phimLe = VoiceCommandParser.parse("mở phim lẻ", channelsWithMovieChannel)
        assertTrue("Expected BrowseCategory for 'mở phim lẻ' but got $phimLe", phimLe is VoiceCommand.BrowseCategory)
        assertEquals("phim-le", (phimLe as VoiceCommand.BrowseCategory).categoryId)

        val phimBo = VoiceCommandParser.parse("mở phim bộ", channelsWithMovieChannel)
        assertTrue("Expected BrowseCategory for 'mở phim bộ' but got $phimBo", phimBo is VoiceCommand.BrowseCategory)
        assertEquals("phim-bo", (phimBo as VoiceCommand.BrowseCategory).categoryId)

        val phimTm = VoiceCommandParser.parse("mở phim bộ thuyết minh", channelsWithMovieChannel)
        assertTrue("Expected BrowseCategory for 'mở phim bộ thuyết minh' but got $phimTm", phimTm is VoiceCommand.BrowseCategory)
        assertEquals("phim-thuyet-minh", (phimTm as VoiceCommand.BrowseCategory).categoryId)

        val footballAsk = VoiceCommandParser.parse("hãy xem cho anh có bóng đá không", channelsWithMovieChannel)
        assertTrue("Expected AskFootballAdvisor but got $footballAsk", footballAsk is VoiceCommand.AskFootballAdvisor)
    }

    @Test
    fun `test natural colloquial Vietnamese voice commands`() {
        // 1. Âm lượng tự nhiên
        assertEquals(VoiceCommand.AdjustVolume(false), VoiceCommandParser.parse("hơi ồn quá", channels))
        assertEquals(VoiceCommand.AdjustVolume(false), VoiceCommandParser.parse("bớt ồn đi em", channels))
        assertEquals(VoiceCommand.AdjustVolume(true), VoiceCommandParser.parse("cho to lên nghe coi", channels))
        assertEquals(VoiceCommand.ToggleMute, VoiceCommandParser.parse("im lặng", channels))

        // 2. Chuyển kênh thời sự / miền tây
        val thoiSu = VoiceCommandParser.parse("bật thời sự", channels)
        assertTrue(thoiSu is VoiceCommand.SwitchChannel)
        assertTrue((thoiSu as VoiceCommand.SwitchChannel).channel.name.startsWith("VTV1", ignoreCase = true))

        val mienTay = VoiceCommandParser.parse("bật phim miền tây", channels)
        assertTrue(mienTay is VoiceCommand.SwitchChannel)
        assertTrue((mienTay as VoiceCommand.SwitchChannel).channel.name.startsWith("THVL1", ignoreCase = true))

        // 3. Tua và tập phim tự nhiên
        assertEquals(VoiceCommand.NextEpisode, VoiceCommandParser.parse("tập này coi rồi", channels))
        assertEquals(VoiceCommand.NextEpisode, VoiceCommandParser.parse("chán tập này quá qua tập sau", channels))
        assertEquals(VoiceCommand.PreviousEpisode, VoiceCommandParser.parse("lùi lại tập trước", channels))

        val tuaToi = VoiceCommandParser.parse("tua qua đoạn này", channels)
        assertTrue(tuaToi is VoiceCommand.SeekDelta && tuaToi.deltaSeconds == 30)

        val tuaLui = VoiceCommandParser.parse("tua lại chút", channels)
        assertTrue(tuaLui is VoiceCommand.SeekDelta && tuaLui.deltaSeconds == -15)

        // 4. Thoát đổi phim / tắt đi ngủ
        val doiPhim = VoiceCommandParser.parse("phim dở quá đổi phim khác", channels)
        assertTrue(doiPhim is VoiceCommand.SystemAction && (doiPhim as VoiceCommand.SystemAction).type == VoiceCommand.SystemActionType.BACK)

        val diNgu = VoiceCommandParser.parse("tắt tivi tao đi ngủ", channels)
        assertTrue(diNgu is VoiceCommand.SystemAction && (diNgu as VoiceCommand.SystemAction).type == VoiceCommand.SystemActionType.POWER)

        // 5. Chế độ đi ngủ thông minh v2.6.3
        val sleepMode = VoiceCommandParser.parse("bật chế độ đi ngủ", channels)
        assertTrue(sleepMode is VoiceCommand.SetSleepTimer && (sleepMode as VoiceCommand.SetSleepTimer).minutes == 30)

        val chuanBiNgu = VoiceCommandParser.parse("chuẩn bị ngủ thôi", channels)
        assertTrue(chuanBiNgu is VoiceCommand.SetSleepTimer && (chuanBiNgu as VoiceCommand.SetSleepTimer).minutes == 30)

        // 6. Nhận diện giọng vùng miền và sai chính tả STT
        val accentChauTinhTri = VoiceCommandParser.parse("mở phim trâu tinh trì", channels)
        assertTrue(accentChauTinhTri is VoiceCommand.OpenMovie && (accentChauTinhTri as VoiceCommand.OpenMovie).query.contains("châu tinh trì"))

        val accentVinhLong = VoiceCommandParser.parse("mở đài vỉnh long", channels)
        assertTrue(accentVinhLong is VoiceCommand.SwitchChannel && (accentVinhLong as VoiceCommand.SwitchChannel).channel.name.contains("THVL1"))
    }

    @Test
    fun `test isQuickTriggerCommand prevents premature cut-off on partial inputs`() {
        // Các từ lửng lơ KHÔNG ĐƯỢC ngắt sớm để đợi người dùng nói số kênh
        val incompletePrefixes = listOf(
            "mở kênh", "mở đài", "xem đài", "bật kênh",
            "kênh", "đài", "vtv", "htv", "vtc", "thvl",
            "vĩnh long", "vinh long"
        )
        for (prefix in incompletePrefixes) {
            assertFalse(
                "Prefix '$prefix' should NOT quick-trigger prematurely on partial speech",
                VoiceCommandParser.isQuickTriggerCommand(prefix)
            )
        }

        // Các câu lệnh hoàn chỉnh ĐƯỢC kích hoạt tức thì 0ms
        val completeCommands = listOf(
            "vtv1", "vtv 1", "vtv2", "vtv 2", "vtv3", "vtv 3",
            "vĩnh long 1", "vĩnh long 2", "thvl 1", "thvl2",
            "htv7", "htv 7", "htv9", "htv 9",
            "kênh 5", "số 10", "đài 3",
            "mở đài đồng tháp", "đồng tháp", "thdt", "antv", "qpvn",
            "dừng", "tạm dừng", "tiếp tục", "phát", "tắt tiếng", "tăng âm", "giảm âm"
        )
        for (cmd in completeCommands) {
            assertTrue(
                "Command '$cmd' should quick-trigger immediately",
                VoiceCommandParser.isQuickTriggerCommand(cmd)
            )
        }
    }

    @Test
    fun `test official stream urls are healthy and dead domains are purged`() {
        for (ch in channels) {
            assertFalse("Channel ${ch.name} streamUrl contains dead vnns.net", ch.streamUrl.contains("vnns.net"))
            assertFalse("Channel ${ch.name} streamUrl contains dead freem3u.xyz/live/", ch.streamUrl.contains("freem3u.xyz/live/"))
            assertFalse("Channel ${ch.name} streamUrl contains dead dethich.pw", ch.streamUrl.contains("dethich.pw"))
            assertFalse("Channel ${ch.name} streamUrl contains dead fptplay", ch.streamUrl.contains("fptplay"))
            assertFalse("Channel ${ch.name} streamUrl contains fake coin domain", ch.streamUrl.contains(".coin"))
            for (backup in ch.backupUrls) {
                assertFalse("Channel ${ch.name} backup contains dead vnns.net", backup.contains("vnns.net"))
                assertFalse("Channel ${ch.name} backup contains dead freem3u.xyz/live/", backup.contains("freem3u.xyz/live/"))
                assertFalse("Channel ${ch.name} backup contains dead dethich.pw", backup.contains("dethich.pw"))
                assertFalse("Channel ${ch.name} backup contains dead fptplay", backup.contains("fptplay"))
                assertFalse("Channel ${ch.name} backup contains fake coin domain", backup.contains(".coin"))
            }
        }
    }

    @Test
    fun `test v280 continue watching and dubbing switch voice commands`() {
        val cont = VoiceCommandParser.parse("mở tiếp phim đang xem", channels)
        assertEquals(VoiceCommand.ContinueWatching, cont)

        val dub = VoiceCommandParser.parse("đổi sang thuyết minh", channels)
        assertEquals(VoiceCommand.SwitchDubbingMode(preferDub = true), dub)

        val sub = VoiceCommandParser.parse("đổi sang vietsub", channels)
        assertEquals(VoiceCommand.SwitchDubbingMode(preferDub = false), sub)

        val typoDub = VoiceCommandParser.parse("đổi sang tuyết minh", channels)
        assertEquals(VoiceCommand.SwitchDubbingMode(preferDub = true), typoDub)

        val typoSub = VoiceCommandParser.parse("đổi sang việt sấp", channels)
        assertEquals(VoiceCommand.SwitchDubbingMode(preferDub = false), typoSub)

        assertTrue(VoiceCommandParser.isQuickTriggerCommand("mở tiếp phim đang xem"))
        assertTrue(VoiceCommandParser.isQuickTriggerCommand("đổi sang thuyết minh"))
        assertTrue(VoiceCommandParser.isQuickTriggerCommand("đổi sang vietsub"))
        assertTrue(VoiceCommandParser.isQuickTriggerCommand("về trang chủ"))
    }

    @Test
    fun `test v282 compound Vietnamese numbers, THVL2-4, regional channels and STT accuracy`() {
        // 1. Số ghép tiếng Việt (11..100) không còn bị tách sai thành "10 lăm" hay "2 10 3"
        assertEquals(VoiceCommand.SwitchEpisode(15), VoiceCommandParser.parse("mở tập mười lăm", channels))
        assertEquals(VoiceCommand.SwitchEpisode(23), VoiceCommandParser.parse("xem tập hai mươi ba", channels))
        assertEquals(VoiceCommand.SetVolumePercent(50), VoiceCommandParser.parse("đặt âm lượng năm mươi phần trăm", channels))
        assertEquals(VoiceCommand.SetSleepTimer(45, "45 phút"), VoiceCommandParser.parse("hẹn giờ bốn mươi lăm phút", channels))

        // 2. Từ "không" trong câu phủ định không còn bị biến thành số "0"
        assertEquals(VoiceCommand.AdjustVolume(true), VoiceCommandParser.parse("nghe không rõ", channels))
        assertEquals(VoiceCommand.SeekDelta(-15, "-15s"), VoiceCommandParser.parse("nghe không kịp", channels))
        assertEquals(VoiceCommand.SystemAction(VoiceCommand.SystemActionType.BACK), VoiceCommandParser.parse("không xem nữa", channels))

        // 3. THVL2, THVL3, THVL4 không còn bị cướp về THVL1
        val thvl2 = VoiceCommandParser.parse("mở đài vĩnh long 2", channels) as VoiceCommand.SwitchChannel
        assertTrue("Expected THVL2, got ${thvl2.channel.name}", thvl2.channel.name.startsWith("THVL2", ignoreCase = true))
        val thvl3 = VoiceCommandParser.parse("bật thvl3", channels) as VoiceCommand.SwitchChannel
        assertTrue("Expected THVL3, got ${thvl3.channel.name}", thvl3.channel.name.startsWith("THVL3", ignoreCase = true))
        val thvl4 = VoiceCommandParser.parse("xem vĩnh long bốn", channels) as VoiceCommand.SwitchChannel
        assertTrue("Expected THVL4, got ${thvl4.channel.name}", thvl4.channel.name.startsWith("THVL4", ignoreCase = true))

        // 4. Đài quốc gia & tỉnh thành + lỗi phát âm STT thực tế
        val antv = VoiceCommandParser.parse("mở an ninh tivi", channels) as VoiceCommand.SwitchChannel
        assertTrue(antv.channel.name.contains("ANTV", ignoreCase = true))
        val qpvn = VoiceCommandParser.parse("bật quốc phòng việt nam", channels) as VoiceCommand.SwitchChannel
        assertTrue(qpvn.channel.name.contains("QPVN", ignoreCase = true))
        val hn1 = VoiceCommandParser.parse("mở đài hà nội", channels) as VoiceCommand.SwitchChannel
        assertTrue(hn1.channel.name.contains("Hà Nội 1", ignoreCase = true))
        val dn1 = VoiceCommandParser.parse("xem đài đà nẵng", channels) as VoiceCommand.SwitchChannel
        assertTrue(dn1.channel.name.contains("Đà Nẵng", ignoreCase = true))
        val ct = VoiceCommandParser.parse("mở đài cần thơ", channels) as VoiceCommand.SwitchChannel
        assertTrue(ct.channel.name.contains("Cần Thơ", ignoreCase = true))

        // 5. Lỗi phát âm YouTube trên remote TV & chống ngắt sớm câu tìm phim
        val ytTypo = VoiceCommandParser.parse("mở iu túp nhạc bolero", channels)
        assertTrue("Expected YouTubeSearch, got $ytTypo", ytTypo is VoiceCommand.YouTubeSearch)
        assertFalse(VoiceCommandParser.isQuickTriggerCommand("mở phim bóng đá"))
        assertFalse(VoiceCommandParser.isQuickTriggerCommand("tìm phim đồng tháp"))

        // 6. Lattice rescoring ưu tiên ứng viên cấu trúc chuẩn
        val bestLattice = VoiceCommandParser.selectBestCandidate(
            listOf("em ở đâu thế", "mở tập hai mươi ba"),
            channels
        )
        assertEquals(VoiceCommand.SwitchEpisode(23), VoiceCommandParser.parse(bestLattice, channels))

        // 7. Benchmark chống treo Main Thread trên playlist 1000 kênh (sửa lỗi Davey 11.6s khi nói "YouTube")
        val hugePlaylist = channels + (1..1000).map { i ->
            com.duytv.app.data.TvChannel(
                id = "ext_$i",
                name = "Kênh Quốc Tế HD $i - Broadcast Live",
                streamUrl = "https://example.com/$i.m3u8"
            )
        }
        val t0 = System.nanoTime()
        val ytBest = VoiceCommandParser.selectBestCandidate(
            listOf("YouTube", "YouTube YouTube", "du tu be", "mở youtube", "iu túp"),
            hugePlaylist
        )
        val ytCmd = VoiceCommandParser.parse(ytBest, hugePlaylist)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals(VoiceCommand.OpenApp("youtube"), ytCmd)
        assertTrue("Expected < 200ms on 1000 channels, took ${elapsedMs}ms", elapsedMs < 200L)
        assertTrue(VoiceCommandParser.isQuickTriggerCommand("YouTube"))
    }

    @Test
    fun `test v285 SCTV channels voice matching and natural language volume NLU`() {
        // 1. Khớp chính xác 15 kênh SCTV (tránh đụng độ SCTV2 vs SCTV20)
        val sctv2 = VoiceCommandParser.parse("mở sctv 2", channels) as VoiceCommand.SwitchChannel
        assertEquals("sctv2", MovieRepository.normalizeChannelKey(sctv2.channel.name))
        val sctv20 = VoiceCommandParser.parse("bật sctv hai mươi", channels) as VoiceCommand.SwitchChannel
        assertEquals("sctv20", MovieRepository.normalizeChannelKey(sctv20.channel.name))
        val sctv9 = VoiceCommandParser.parse("mở đài sctv chín cho anh", channels) as VoiceCommand.SwitchChannel
        assertEquals("sctv9", MovieRepository.normalizeChannelKey(sctv9.channel.name))
        val sctv14 = VoiceCommandParser.parse("xem sctv mười bốn", channels) as VoiceCommand.SwitchChannel
        assertEquals("sctv14", MovieRepository.normalizeChannelKey(sctv14.channel.name))
        val sctvpth = VoiceCommandParser.parse("mở sctv phim tổng hợp", channels) as VoiceCommand.SwitchChannel
        assertEquals("sctvpth", MovieRepository.normalizeChannelKey(sctvpth.channel.name))

        // 2. Âm lượng tự nhiên tuyệt đối (khẩu ngữ số "hai chục", "bảy lăm", "tầm", "cỡ", "khoảng", "còn", "mức")
        assertEquals(VoiceCommand.SetVolumePercent(75, 0), VoiceCommandParser.parse("tăng âm lượng lên tầm bảy lăm đi em", channels))
        assertEquals(VoiceCommand.SetVolumePercent(20, -1), VoiceCommandParser.parse("cho nhỏ xuống hai chục thôi em", channels))
        assertEquals(VoiceCommand.SetVolumePercent(35, 0), VoiceCommandParser.parse("vặn âm thanh khoảng 35 là vừa", channels))
        assertEquals(VoiceCommand.SetVolumePercent(15, 0), VoiceCommandParser.parse("nhỏ xuống còn 15 giúp anh", channels))
        assertEquals(VoiceCommand.SetVolumePercent(30, 0), VoiceCommandParser.parse("giảm nhỏ xuống mức 30", channels))
        assertEquals(VoiceCommand.SetVolumePercent(0, 0), VoiceCommandParser.parse("cho âm lượng về mo", channels))

        // 3. Âm lượng tương đối linh hoạt (thêm/bớt/đi/nấc/tỉ lệ/sắc thái tự nhiên)
        assertEquals(VoiceCommand.AdjustVolume(true, 20), VoiceCommandParser.parse("tăng thêm 20 phần trăm", channels))
        assertEquals(VoiceCommand.AdjustVolume(false, 15), VoiceCommandParser.parse("giảm bớt 15 đi em", channels))
        assertEquals(VoiceCommand.AdjustVolume(false, 10), VoiceCommandParser.parse("nhỏ đi 10 nữa", channels))
        assertEquals(VoiceCommand.AdjustVolume(true, 25), VoiceCommandParser.parse("tăng 5 nấc", channels))
        assertEquals(VoiceCommand.AdjustVolume(true, 8), VoiceCommandParser.parse("tăng một chút thôi", channels))
        assertEquals(VoiceCommand.AdjustVolume(false, 8), VoiceCommandParser.parse("giảm chút xíu cho anh", channels))
        assertEquals(VoiceCommand.AdjustVolume(true, 25), VoiceCommandParser.parse("tăng nhiều lên em", channels))
        assertEquals(VoiceCommand.AdjustVolume(false, 25), VoiceCommandParser.parse("giảm mạnh xuống", channels))
        assertEquals(VoiceCommand.AdjustVolume(false, 50, 0.5f), VoiceCommandParser.parse("giảm một nửa đi em", channels))
        assertEquals(VoiceCommand.SetVolumePercent(50, 0), VoiceCommandParser.parse("để âm lượng một nửa", channels))
        assertEquals(VoiceCommand.AdjustVolume(true, 100, 2.0f), VoiceCommandParser.parse("tăng gấp đôi lên", channels))

        // 4. Mức tự nhiên không cần đọc số & Đảo cực phàn nàn tự nhiên
        assertEquals(VoiceCommand.SetVolumePercent(100, 1), VoiceCommandParser.parse("mở hết cỡ loa", channels))
        assertEquals(VoiceCommand.SetVolumePercent(45, 0), VoiceCommandParser.parse("cho vừa đủ nghe thôi", channels))
        assertEquals(VoiceCommand.SetVolumePercent(12, -1), VoiceCommandParser.parse("đêm rồi mở nhỏ xíu thôi", channels))
        val quietComplaint = VoiceCommandParser.parse("nhỏ quá nghe không rõ gì hết", channels) as VoiceCommand.AdjustVolume
        assertTrue("Too-quiet complaint must INCREASE volume", quietComplaint.isIncrease)
        val loudComplaint = VoiceCommandParser.parse("ồn quá điếc hết tai", channels) as VoiceCommand.AdjustVolume
        assertFalse("Too-loud complaint must DECREASE volume", loudComplaint.isIncrease)
        assertEquals(25, loudComplaint.deltaPercent)

        // 5. Suy luận thông minh khi tăng/giảm ngược chiều với mức hiện tại
        assertEquals(55, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 40, requestedPercent = 15, directionHint = 1))
        assertEquals(65, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 40, requestedPercent = 65, directionHint = 1))
        assertEquals(20, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 40, requestedPercent = 20, directionHint = -1))
        assertEquals(40, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 40, requestedPercent = 40, directionHint = -1))
        assertEquals(40, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 40, requestedPercent = 40, directionHint = 1))
        assertEquals(0, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 15, requestedPercent = 20, directionHint = -1))
        assertEquals(15, VoiceIntentHelper.resolveEffectiveVolumeTarget(currentPercent = 40, requestedPercent = 15, directionHint = 0))

        // 6. Chống bắt nhầm (False Positive Guardrails)
        assertFalse(VoiceCommandParser.parse("mở phim người lớn", channels) is VoiceCommand.AdjustVolume)
        assertFalse(VoiceCommandParser.parse("bật phụ đề tiếng việt", channels) is VoiceCommand.AdjustVolume)
        assertEquals(VoiceCommand.SetSleepTimer(120, "120 phút"), VoiceCommandParser.parse("hẹn giờ tắt 2 tiếng", channels))
        assertEquals(VoiceCommand.UiScroll(forward = true), VoiceCommandParser.parse("cuộn xuống", channels))
        assertEquals(VoiceCommand.UiScroll(forward = false), VoiceCommandParser.parse("lên trên", channels))
        assertEquals(VoiceCommand.EnterPip, VoiceCommandParser.parse("thu nhỏ màn hình", channels))
        assertEquals(VoiceCommand.ToggleStretch, VoiceCommandParser.parse("phóng to màn hình", channels))

        // 7. Đổi tên TV / TV Box bằng giọng nói tự nhiên
        assertEquals(
            VoiceCommand.RenameDevice("Phòng Khách"),
            VoiceCommandParser.parse("đổi tên tivi này thành phòng khách đi em", channels)
        )
        assertEquals(
            VoiceCommand.RenameDevice("Phòng Ngủ"),
            VoiceCommandParser.parse("đặt tên thiết bị là phòng ngủ cho anh", channels)
        )
    }

    @Test
    fun `test VoiceAssistantManager Katniss TV mic timings never cut off prematurely`() {
        assertTrue(
            "MINIMUM_SPEECH_MS must be >= 3000L so Katniss TV mic does not slam shut during open chime",
            VoiceAssistantManager.MINIMUM_SPEECH_MS >= 3000L
        )
        assertTrue(
            "COMPLETE_SILENCE_MS must be >= 1800L to prevent mid-phrase cutoff",
            VoiceAssistantManager.COMPLETE_SILENCE_MS >= 1800L
        )
        assertTrue(
            "POSSIBLY_COMPLETE_SILENCE_MS must be >= 1200L",
            VoiceAssistantManager.POSSIBLY_COMPLETE_SILENCE_MS >= 1200L
        )
        assertTrue(
            "NO_SPEECH_WATCHDOG_MS must exceed MINIMUM_SPEECH_MS",
            VoiceAssistantManager.NO_SPEECH_WATCHDOG_MS > VoiceAssistantManager.MINIMUM_SPEECH_MS
        )
        assertTrue(
            "HARD_SESSION_CAP_MS must bound hung recognizers cleanly",
            VoiceAssistantManager.HARD_SESSION_CAP_MS in 10000L..20000L
        )
        assertTrue(
            "TRIGGER_DEBOUNCE_MS must guard double mic presses",
            VoiceAssistantManager.TRIGGER_DEBOUNCE_MS in 250L..600L
        )
    }

    @Test
    fun `test SCTV phonetic ctv9 alias dispatches instantly at 0ms`() {
        val cmd = VoiceCommandParser.parse("ctv9", channels)
        assertTrue("Expected SwitchChannel for 'ctv9' but got $cmd", cmd is VoiceCommand.SwitchChannel)
        assertTrue(
            "Expected SCTV9 for 'ctv9' but got ${(cmd as VoiceCommand.SwitchChannel).channel.name}",
            cmd.channel.name.startsWith("SCTV9", ignoreCase = true)
        )

        val plan = VoiceCommandParser.evaluatePartialDispatch("ctv9")
        assertEquals(PartialDispatchMode.INSTANT, plan.mode)
        assertEquals(0L, plan.delayMs)

        val extendable = VoiceCommandParser.evaluatePartialDispatch("ctv1")
        assertEquals(PartialDispatchMode.SHORT_CONFIRM, extendable.mode)
    }

    @Test
    fun `test youtube main home command opens youtube instead of system home`() {
        val openYtHome = VoiceCommandParser.parse("mở màn hình chính YouTube", channels)
        assertEquals(VoiceCommand.OpenApp("youtube"), openYtHome)

        val openYtPage = VoiceCommandParser.parse("vào trang chủ YouTube cho anh", channels)
        assertEquals(VoiceCommand.OpenApp("youtube"), openYtPage)

        val exitYtToHome = VoiceCommandParser.parse("thoát YouTube về màn hình chính", channels)
        assertEquals(VoiceCommand.SystemAction(VoiceCommand.SystemActionType.HOME), exitYtToHome)
    }
}
