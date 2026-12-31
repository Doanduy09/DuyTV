package com.duytv.app

import com.duytv.app.util.VoiceAssistantManager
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
}
