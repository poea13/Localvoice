package com.localvoice.ime

import com.localvoice.ime.asr.LocalModelManager
import com.localvoice.ime.asr.LocalSherpaAsrEngine
import com.localvoice.ime.data.AppConfig
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.LocalModelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelConfigTest {

    @Test
    fun paraformerProfileAndHashes_areValid() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        val paraformer = AppConfig.defaultParaformerAsrProfile()
        assertEquals("local_paraformer", paraformer.id)
        assertEquals(AsrProviderType.LOCAL_SHERPA, paraformer.type)
        assertEquals(LocalModelType.PARAFORMER, paraformer.useLocalModelType)

        assertTrue(hex64.matches(LocalModelManager.PARAFORMER_GITHUB_ARCHIVE_SHA256))
        assertTrue(hex64.matches(LocalModelManager.PARAFORMER_MODELSCOPE_MODEL_SHA256))
        assertTrue(hex64.matches(LocalModelManager.PARAFORMER_MODELSCOPE_TOKENS_SHA256))
        assertTrue(hex64.matches(LocalModelManager.FIRERED_GITHUB_ARCHIVE_SHA256))
        assertTrue(hex64.matches(LocalModelManager.QWEN3_GITHUB_ARCHIVE_SHA256))
        assertTrue(AppConfig.DEFAULT_PARAFORMER_URL.startsWith("https://"))
        assertTrue(AppConfig.MODELSCOPE_PARAFORMER_BASE_URL.startsWith("https://"))

        val fireRed = AppConfig.defaultFireRedAsrProfile()
        assertEquals("local_firered", fireRed.id)
        assertEquals(LocalModelType.FIRE_RED_ASR, fireRed.useLocalModelType)
        assertTrue(AppConfig.DEFAULT_FIRERED_URL.startsWith("https://"))
        assertTrue(AppConfig.MODELSCOPE_FIRERED_URL.startsWith("https://modelscope.cn/"))
        assertTrue(AppConfig.MODELSCOPE_FIRERED_URL.endsWith(".tar.bz2"))

        val qwen3 = AppConfig.defaultQwen3AsrProfile()
        assertEquals("local_qwen3", qwen3.id)
        assertEquals(LocalModelType.QWEN3_ASR, qwen3.useLocalModelType)
        assertTrue(AppConfig.DEFAULT_QWEN3_URL.startsWith("https://"))
        assertTrue(AppConfig.MODELSCOPE_QWEN3_URL.startsWith("https://modelscope.cn/"))
        assertTrue(AppConfig.MODELSCOPE_QWEN3_URL.endsWith(".tar.bz2"))
    }

    @Test
    fun cleanTranscript_removesTagsAndCollapsesExtraSpaces() {
        val raw = "<|zh|><|NEUTRAL|><|Speech|>  今天  用   GitHub   测一下 API  "
        assertEquals("今天 用 GitHub 测一下 API", LocalSherpaAsrEngine.cleanTranscript(raw))
    }
}
