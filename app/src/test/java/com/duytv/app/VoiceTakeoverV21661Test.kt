package com.duytv.app

import android.view.KeyEvent
import com.duytv.app.data.MovieRepository
import com.duytv.app.util.PartialDispatchMode
import com.duytv.app.util.VoiceAssistantManager
import com.duytv.app.util.VoiceCommand
import com.duytv.app.util.VoiceCommandParser
import com.duytv.app.util.VoiceTakeoverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTakeoverV21661Test {

    @Test
    fun mergeEnabledAccessibilityServices_emptyOrNull_returnsTargetOnly() {
        val target = VoiceTakeoverManager.ACCESSIBILITY_SERVICE_COMPONENT
        assertEquals(target, VoiceTakeoverManager.mergeEnabledAccessibilityServices(null, target))
        assertEquals(target, VoiceTakeoverManager.mergeEnabledAccessibilityServices("", target))
        assertEquals(target, VoiceTakeoverManager.mergeEnabledAccessibilityServices("   ::  ", target))
    }

    @Test
    fun mergeEnabledAccessibilityServices_preservesExistingAndDeduplicatesShortForm() {
        val talkBack = "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService"
        val shortDuy = "com.duytv.app/.service.DuyVoiceAccessibilityService"
        val fullDuy = VoiceTakeoverManager.ACCESSIBILITY_SERVICE_COMPONENT

        // Preserves TalkBack without leading/trailing ':'
        assertEquals(
            "$talkBack:$fullDuy",
            VoiceTakeoverManager.mergeEnabledAccessibilityServices(talkBack, fullDuy)
        )
        // Recognizes short-form component as duplicate and does not append full-form copy
        assertEquals(
            "$talkBack:$shortDuy",
            VoiceTakeoverManager.mergeEnabledAccessibilityServices("$talkBack:$shortDuy", fullDuy)
        )
        // Already full-form stays idempotent
        assertEquals(
            "$talkBack:$fullDuy",
            VoiceTakeoverManager.mergeEnabledAccessibilityServices("$talkBack:$fullDuy", fullDuy)
        )
    }

    @Test
    fun isStubSettingsComponent_rejectsAndroidTvStubsAndAcceptsRealSettings() {
        assertTrue(VoiceTakeoverManager.isStubSettingsComponent(null, null))
        assertTrue(VoiceTakeoverManager.isStubSettingsComponent("", "com.android.tv.settings.MainSettings"))
        assertTrue(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.google.android.tv.frameworkpackagestubs",
                "com.google.android.tv.frameworkpackagestubs.Stubs\$SettingsStub"
            )
        )
        assertTrue(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.android.tv.settings",
                "com.android.tv.settings.EmptyStubActivity"
            )
        )
        assertTrue(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.android.tv.settings",
                "com.android.tv.settings.system.FallbackHome"
            )
        )
        assertTrue(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.oem.stub.settings",
                "com.oem.stub.settings.MainActivity"
            )
        )
        assertTrue(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.fpt.settings",
                "com.fpt.settings.DummyAccessibilityActivity"
            )
        )
        assertTrue(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.hisense.settings",
                "com.hisense.settings.NoOpSettingsActivity"
            )
        )
        assertFalse(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.android.tv.settings",
                "com.android.tv.settings.MainSettings"
            )
        )
        assertFalse(
            VoiceTakeoverManager.isStubSettingsComponent(
                "com.android.tv.settings",
                "com.android.tv.settings.accessibility.AccessibilityActivity"
            )
        )
    }

    @Test
    fun shouldInterceptExternalVoiceOverlay_blocksGoogleAndFptVoiceWithoutBreakingVideoOrSettings() {
        // Google TV Katniss & Google Assistant overlays MUST be intercepted
        assertTrue(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.google.android.katniss", "com.google.android.apps.tvsearch.voice.VoiceActivity"))
        assertTrue(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.google.android.googlequicksearchbox", "com.google.android.apps.gsa.staticplugins.opa.NgaActivity"))
        assertTrue(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.google.android.googlequicksearchbox", "com.google.android.voicesearch.VoiceSearchActivity"))

        // Non-voice Google quick search UI MUST NOT be intercepted
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.google.android.googlequicksearchbox", "com.google.android.googlequicksearchbox.SearchActivity"))

        // Settings / setup / permission dialogs MUST NOT be intercepted
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.google.android.katniss", "com.google.android.katniss.SettingsActivity"))
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.google.android.katniss", "com.google.android.katniss.SetupActivity"))
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.fpt.voice", "com.fpt.voice.PermissionActivity"))

        // FPT voice overlay intercepted; FPT Play video/home untouched
        assertTrue(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.fpt.voice", "com.fpt.voice.OverlayActivity"))
        assertTrue(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.fptplay.box", "com.fptplay.box.VoiceAssistantActivity"))
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.fptplay.activity", "com.fptplay.activity.PlayerActivity"))
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.fptplay.activity", "com.fptplay.activity.MainActivity"))
        assertFalse(VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay("com.fptplay.box", "com.fptplay.box.VoiceVideoPlayerActivity"))
    }

    @Test
    fun shouldStopOnKeyUp_protectsOverlayAndNormalTapBeforeSpeaking() {
        // Missed ACTION_DOWN (downAtMs == 0L, common when Accessibility launches VoiceOverlayActivity)
        assertFalse(VoiceAssistantManager.shouldStopOnKeyUp(downAtMs = 0L, upAtMs = 5_000L, isCurrentlyListening = true, hasCapturedSpeech = false))
        assertFalse(VoiceAssistantManager.shouldStopOnKeyUp(downAtMs = 0L, upAtMs = 5_000L, isCurrentlyListening = true, hasCapturedSpeech = true))
        // Normal 0.6s press-and-release before speaking
        assertFalse(VoiceAssistantManager.shouldStopOnKeyUp(downAtMs = 1_000L, upAtMs = 1_600L, isCurrentlyListening = true, hasCapturedSpeech = false))
        // Long hold while waiting for overlay/beep with no speech detected yet
        assertFalse(VoiceAssistantManager.shouldStopOnKeyUp(downAtMs = 1_000L, upAtMs = 3_000L, isCurrentlyListening = true, hasCapturedSpeech = false))
        // True Push-To-Talk hold while speaking (>= 1.6s and speech detected)
        assertTrue(VoiceAssistantManager.shouldStopOnKeyUp(downAtMs = 1_000L, upAtMs = 3_200L, isCurrentlyListening = true, hasCapturedSpeech = true))
        // Not listening -> false
        assertFalse(VoiceAssistantManager.shouldStopOnKeyUp(downAtMs = 1_000L, upAtMs = 3_200L, isCurrentlyListening = false, hasCapturedSpeech = true))
    }

    @Test
    fun mergePartialTranscript_combinesUnstableTextAndDeduplicatesOverlaps() {
        val (c1, l1) = VoiceAssistantManager.mergePartialTranscript(listOf("mở"), "đài vĩnh long 1")
        assertEquals("mở đài vĩnh long 1", c1)
        assertEquals(listOf("mở đài vĩnh long 1", "mở"), l1)

        // When unstable already contains full prefix
        val (c2, _) = VoiceAssistantManager.mergePartialTranscript(listOf("mở"), "mở vtv3")
        assertEquals("mở vtv3", c2)

        // When stable already ends with unstable
        val (c3, _) = VoiceAssistantManager.mergePartialTranscript(listOf("mở htv7"), "htv7")
        assertEquals("mở htv7", c3)

        // Empty unstable leaves stable untouched
        val (c4, l4) = VoiceAssistantManager.mergePartialTranscript(listOf("tăng âm lượng", "tăng âm"), "")
        assertEquals("tăng âm lượng", c4)
        assertEquals(listOf("tăng âm lượng", "tăng âm"), l4)

        // Empty stable uses unstable
        val (c5, _) = VoiceAssistantManager.mergePartialTranscript(emptyList(), "vtv1")
        assertEquals("vtv1", c5)
    }

    @Test
    fun clippedVtvChannelAndMovieGuardrail_workAccurately() {
        val channels = MovieRepository.getVerifiedOfficialChannels()

        val vtv3 = VoiceCommandParser.parse("mở tivi 3", channels)
        assertTrue("Expected SwitchChannel VTV3, got $vtv3", vtv3 is VoiceCommand.SwitchChannel && vtv3.channel.name.startsWith("VTV3", ignoreCase = true))

        val vtv1 = VoiceCommandParser.parse("bật tv 1", channels)
        assertTrue("Expected SwitchChannel VTV1, got $vtv1", vtv1 is VoiceCommand.SwitchChannel && vtv1.channel.name.startsWith("VTV1", ignoreCase = true))

        val vtv7 = VoiceCommandParser.parse("tivi 7", channels)
        assertTrue("Expected SwitchChannel VTV7, got $vtv7", vtv7 is VoiceCommand.SwitchChannel && vtv7.channel.name.startsWith("VTV7", ignoreCase = true))

        // Generic TV commands and TV360 must stay intact
        assertTrue(VoiceCommandParser.parse("mở tivi", channels) is VoiceCommand.SwitchChannel)
        assertTrue(VoiceCommandParser.parse("bật tivi", channels) is VoiceCommand.SwitchChannel)
        assertEquals(VoiceCommand.OpenApp("tv360"), VoiceCommandParser.parse("mở tv360", channels))

        // Movie phrases containing "an ninh" must not hijack to ANTV during partial streaming
        assertEquals(
            PartialDispatchMode.WAIT_MORE,
            VoiceCommandParser.evaluatePartialDispatch("xem bộ phim an ninh").mode
        )
        // Standalone ANTV remains instant
        assertEquals(
            PartialDispatchMode.INSTANT,
            VoiceCommandParser.evaluatePartialDispatch("mở an ninh tivi").mode
        )
    }

    @Test
    fun isVoiceRemoteKey_matchesStandardAndUnmappedOemScancodesOnly() {
        assertTrue(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_VOICE_ASSIST, 0))
        assertTrue(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_ASSIST, 0))
        assertTrue(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_SEARCH, 0))
        assertTrue(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_UNKNOWN, 582))
        assertTrue(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_UNKNOWN, 583))
        assertTrue(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_UNKNOWN, 217))

        assertFalse(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_DPAD_CENTER, 582))
        assertFalse(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_DPAD_UP, 0))
        assertFalse(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_BACK, 0))
        assertFalse(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_HOME, 0))
        assertFalse(VoiceTakeoverManager.isVoiceRemoteKey(KeyEvent.KEYCODE_VOLUME_UP, 0))
    }
}
