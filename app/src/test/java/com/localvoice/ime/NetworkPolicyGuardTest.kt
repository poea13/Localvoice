package com.localvoice.ime

import com.localvoice.ime.data.AppConfig
import com.localvoice.ime.data.AsrProfile
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.PrivacyMode
import com.localvoice.ime.security.EndpointScope
import com.localvoice.ime.security.NetworkPolicyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPolicyGuardTest {

    @Test
    fun strictLocal_blocksAllHttpRequests() {
        assertFalse(NetworkPolicyGuard.validateUrl("http://127.0.0.1:8000/v1", PrivacyMode.STRICT_LOCAL).allowed)
        assertFalse(NetworkPolicyGuard.validateUrl("http://192.168.1.50:11434/v1", PrivacyMode.STRICT_LOCAL).allowed)
        assertFalse(NetworkPolicyGuard.validateUrl("https://api.openai.com/v1", PrivacyMode.STRICT_LOCAL).allowed)
    }

    @Test
    fun lanOnly_allowsPrivateAndLoopback_blocksExternal() {
        val localRes = NetworkPolicyGuard.validateUrl("http://127.0.0.1:8000/v1", PrivacyMode.LAN_ONLY)
        assertTrue(localRes.allowed)
        assertEquals(EndpointScope.LOCAL_DEVICE, localRes.scope)

        val lanRes = NetworkPolicyGuard.validateUrl("http://192.168.1.100:11434/v1", PrivacyMode.LAN_ONLY)
        assertTrue(lanRes.allowed)
        assertEquals(EndpointScope.LAN, lanRes.scope)

        val cgnatRes = NetworkPolicyGuard.validateUrl("http://100.80.12.34:8000/v1", PrivacyMode.LAN_ONLY)
        assertFalse(cgnatRes.allowed)
        assertEquals(EndpointScope.EXTERNAL, cgnatRes.scope)

        val tenNetRes = NetworkPolicyGuard.validateUrl("http://10.0.0.5:8080/v1", PrivacyMode.LAN_ONLY)
        assertTrue(tenNetRes.allowed)

        val extRes = NetworkPolicyGuard.validateUrl("https://api.openai.com/v1", PrivacyMode.LAN_ONLY)
        assertFalse(extRes.allowed)
        assertEquals(EndpointScope.EXTERNAL, extRes.scope)
    }

    @Test
    fun customApi_allowsExternalHttps_blocksPlaintextExternalHttpAndUserinfoConfusion() {
        assertTrue(NetworkPolicyGuard.validateUrl("https://api.openai.com/v1", PrivacyMode.CUSTOM_API).allowed)
        assertTrue(NetworkPolicyGuard.validateUrl("https://generativelanguage.googleapis.com/v1beta", PrivacyMode.CUSTOM_API).allowed)
        assertTrue(NetworkPolicyGuard.validateUrl("http://192.168.1.100:11434/v1", PrivacyMode.CUSTOM_API).allowed)

        // 公网明文 HTTP 必须被拒绝
        assertFalse(NetworkPolicyGuard.validateUrl("http://api.openai.com/v1", PrivacyMode.CUSTOM_API).allowed)
        // 带 @ userinfo 欺骗 URL 必须被拒绝
        assertFalse(NetworkPolicyGuard.validateUrl("http://192.168.1.1@evil.com/v1", PrivacyMode.LAN_ONLY).allowed)
        assertFalse(NetworkPolicyGuard.validateUrl("https://192.168.1.1@evil.com/v1", PrivacyMode.CUSTOM_API).allowed)
        assertFalse(NetworkPolicyGuard.validateUrl("ftp://example.com", PrivacyMode.CUSTOM_API).allowed)
        assertFalse(NetworkPolicyGuard.validateUrl("not a url", PrivacyMode.CUSTOM_API).allowed)
    }

    @Test
    fun downloadPolicy_andErrorSanitization_workProperly() {
        assertTrue(NetworkPolicyGuard.enforceHttpsForDownload("https://modelscope.cn/models/a/b").allowed)
        assertTrue(NetworkPolicyGuard.enforceHttpsForDownload("http://192.168.1.50:8080/model.tar.bz2").allowed)
        assertFalse(NetworkPolicyGuard.enforceHttpsForDownload("http://example.com/model.tar.bz2").allowed)

        val secret = "sk-secret-token-12345"
        val rawErr = "Auth failed for key $secret at endpoint"
        val sanitized = NetworkPolicyGuard.sanitizeError(rawErr, secret)
        assertFalse(sanitized.contains(secret))
        assertTrue(sanitized.contains("***"))
    }

    @Test
    fun withPrivacyMode_strictLocal_autoSelectsLocalSenseVoice() {
        val cloudProfile = AsrProfile(
            id = "cloud_gemini",
            name = "Gemini Cloud",
            type = AsrProviderType.GEMINI_AUDIO_LLM,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            model = "gemini-2.5-flash"
        )
        val cloudActive = AppConfig(
            privacyMode = PrivacyMode.CUSTOM_API,
            activeAsrProfileId = cloudProfile.id,
            asrProfiles = AppConfig.defaultAsrProfiles() + cloudProfile
        )

        val switchedLocal = cloudActive.withPrivacyMode(PrivacyMode.STRICT_LOCAL)
        assertEquals(PrivacyMode.STRICT_LOCAL, switchedLocal.privacyMode)
        assertEquals("local_sensevoice", switchedLocal.activeAsrProfileId)
        assertEquals(AsrProviderType.LOCAL_SHERPA, switchedLocal.activeAsrProfile().type)

        // When local profile was deleted from list, switching to STRICT_LOCAL restores it automatically
        val noLocalList = AppConfig(
            privacyMode = PrivacyMode.CUSTOM_API,
            activeAsrProfileId = cloudProfile.id,
            asrProfiles = listOf(cloudProfile)
        ).withPrivacyMode(PrivacyMode.STRICT_LOCAL)
        assertEquals(AsrProviderType.LOCAL_SHERPA, noLocalList.activeAsrProfile().type)

        // When already using local Paraformer, switching to STRICT_LOCAL keeps Paraformer active
        val paraformer = AppConfig.defaultParaformerAsrProfile()
        val paraformerStay = AppConfig(
            privacyMode = PrivacyMode.CUSTOM_API,
            activeAsrProfileId = paraformer.id,
            asrProfiles = AppConfig.defaultAsrProfiles() + paraformer + cloudProfile
        ).withPrivacyMode(PrivacyMode.STRICT_LOCAL)
        assertEquals(paraformer.id, paraformerStay.activeAsrProfileId)
        assertEquals(com.localvoice.ime.data.LocalModelType.PARAFORMER, paraformerStay.activeAsrProfile().useLocalModelType)
    }
}
