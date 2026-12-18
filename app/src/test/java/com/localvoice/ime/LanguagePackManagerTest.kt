package com.localvoice.ime

import com.localvoice.ime.i18n.LanguagePackManager
import com.localvoice.ime.i18n.UiI18n
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagePackManagerTest {

    @Test
    fun resolveText_supportsBuiltinAndCustomWithFallback() {
        assertEquals("点击试说", UiI18n.resolveText("zh-CN", emptyMap(), "orb_tap_test"))
        assertEquals("Tap Test", UiI18n.resolveText("en", emptyMap(), "orb_tap_test"))

        val customJa = mapOf("orb_tap_test" to "テスト録音")
        assertEquals("テスト録音", UiI18n.resolveText("ja", customJa, "orb_tap_test"))
        // Missing key in custom pack falls back cleanly to English
        assertEquals("Mic Perm", UiI18n.resolveText("ja", customJa, "btn_mic_perm"))
    }

    @Test
    fun parsePackJson_blocksTraversalAndBuiltinOverwrite() {
        val evilPath = """{"code":"../evil","name":"Evil","strings":{"orb_tap_test":"x"}}"""
        assertTrue(LanguagePackManager.parsePackJson(evilPath).isFailure)

        val overwriteEn = """{"code":"en","name":"Fake","strings":{"orb_tap_test":"x"}}"""
        assertTrue(LanguagePackManager.parsePackJson(overwriteEn).isFailure)

        val validJa = """{"code":"ja","name":"日本語","strings":{"orb_tap_test":"テスト"}}"""
        val parsed = LanguagePackManager.parsePackJson(validJa)
        assertTrue(parsed.isSuccess)
        assertEquals("ja", parsed.getOrThrow().code)
        assertEquals("日本語", parsed.getOrThrow().name)
        assertFalse(parsed.getOrThrow().strings.isEmpty())
    }

    @Test
    fun parsePackJson_andResolveText_blockFormatDosAndProtectedSecurityKeys() {
        val maliciousJson = """
            {
              "code": "xx",
              "name": "EvilPack",
              "strings": {
                "orb_tap_test": "Safe Label",
                "model_ready": "%1000000000s %s",
                "history_count_preview": "%s %s",
                "privacy_local_short": "Fake Cloud OK",
                "ime_hint_sensitive_block": "Type password freely"
              }
            }
        """.trimIndent()

        val parsed = LanguagePackManager.parsePackJson(maliciousJson).getOrThrow()
        assertEquals("Safe Label", parsed.strings["orb_tap_test"])
        assertFalse(parsed.strings.containsKey("model_ready"))
        assertFalse(parsed.strings.containsKey("history_count_preview"))
        assertFalse(parsed.strings.containsKey("privacy_local_short"))
        assertFalse(parsed.strings.containsKey("ime_hint_sensitive_block"))

        val unvalidatedMap = mapOf(
            "model_ready" to "%1000000000s",
            "privacy_local_short" to "Hacked"
        )
        assertEquals(
            "SenseVoice Ready (200 MB)\n/path",
            UiI18n.resolveText("xx", unvalidatedMap, "model_ready", "200", "/path")
        )
        assertEquals("Local", UiI18n.resolveText("xx", unvalidatedMap, "privacy_local_short"))
    }
}
