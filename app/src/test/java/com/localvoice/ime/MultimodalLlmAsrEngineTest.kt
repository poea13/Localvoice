package com.localvoice.ime

import com.localvoice.ime.asr.MultimodalLlmAsrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultimodalLlmAsrEngineTest {

    @Test
    fun formatAudioData_wrapsDataUriForDashScopeOnly() {
        val sampleB64 = "UklGRiQAAABXQVZF"

        val dashEndpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
        assertTrue(MultimodalLlmAsrEngine.isDashScopeEndpoint(dashEndpoint))
        assertEquals(
            "data:audio/wav;base64,$sampleB64",
            MultimodalLlmAsrEngine.formatAudioData(sampleB64, dashEndpoint)
        )

        val openaiEndpoint = "https://api.openai.com/v1/chat/completions"
        assertFalse(MultimodalLlmAsrEngine.isDashScopeEndpoint(openaiEndpoint))
        assertEquals(sampleB64, MultimodalLlmAsrEngine.formatAudioData(sampleB64, openaiEndpoint))
    }
}
