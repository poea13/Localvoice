package com.localvoice.ime.security

import com.localvoice.ime.data.PrivacyMode
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class EndpointScope(val label: String) {
    LOCAL_DEVICE("本机离线"),
    LAN("局域网/内网"),
    EXTERNAL("外部接口"),
    INVALID("无效地址")
}

data class PolicyCheckResult(
    val allowed: Boolean,
    val scope: EndpointScope,
    val reason: String
)

object NetworkPolicyGuard {

    fun createApiOkHttpClient(
        connectTimeoutSec: Long = 15,
        readTimeoutSec: Long = 60,
        writeTimeoutSec: Long = 60
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun createSafeDownloadOkHttpClient(
        connectTimeoutSec: Long = 20,
        readTimeoutSec: Long = 180
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun executeDownloadWithSafeRedirects(
        client: OkHttpClient,
        initialUrl: String,
        maxRedirects: Int = 5
    ): Response {
        var currentUrl = initialUrl
        for (hop in 0..maxRedirects) {
            val policy = enforceHttpsForDownload(currentUrl)
            if (!policy.allowed) {
                throw SecurityException(policy.reason)
            }
            val req = Request.Builder().url(currentUrl).build()
            val resp = client.newCall(req).execute()
            val code = resp.code
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = resp.header("Location")
                val resolved = if (!location.isNullOrBlank()) {
                    resp.request.url.resolve(location)
                } else {
                    null
                }
                resp.close()
                if (resolved == null) {
                    throw SecurityException("下载重定向目标无效，已阻断")
                }
                currentUrl = resolved.toString()
                continue
            }
            return resp
        }
        throw SecurityException("下载重定向次数超过安全上限 ($maxRedirects)")
    }

    fun classifyEndpoint(rawUrl: String): EndpointScope {
        val httpUrl = parseSafeHttpUrl(rawUrl) ?: return EndpointScope.INVALID
        val host = httpUrl.host.lowercase(Locale.US).trim('[', ']')
        if (host.isEmpty()) return EndpointScope.INVALID

        return if (isLocalOrLanHost(host)) {
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1") {
                EndpointScope.LOCAL_DEVICE
            } else {
                EndpointScope.LAN
            }
        } else {
            EndpointScope.EXTERNAL
        }
    }

    fun validateUrl(rawUrl: String, privacyMode: PrivacyMode): PolicyCheckResult {
        val httpUrl = parseSafeHttpUrl(rawUrl)
            ?: return PolicyCheckResult(
                allowed = false,
                scope = EndpointScope.INVALID,
                reason = "接口地址无效或包含不安全凭据片段，请填写标准 http:// 或 https:// 地址。"
            )
        val scope = classifyParsed(httpUrl)

        return when (privacyMode) {
            PrivacyMode.STRICT_LOCAL -> PolicyCheckResult(
                allowed = false,
                scope = scope,
                reason = "当前处于「纯本地离线」模式，已拦截发往 $rawUrl 的网络请求。如需联网请切换隐私模式。"
            )

            PrivacyMode.LAN_ONLY -> {
                if (scope == EndpointScope.LOCAL_DEVICE || scope == EndpointScope.LAN) {
                    PolicyCheckResult(
                        allowed = true,
                        scope = scope,
                        reason = "局域网地址校验通过"
                    )
                } else {
                    PolicyCheckResult(
                        allowed = false,
                        scope = scope,
                        reason = "当前处于「仅允许局域网」模式，已拦截外网地址：$rawUrl"
                    )
                }
            }

            PrivacyMode.CUSTOM_API -> {
                if (scope == EndpointScope.EXTERNAL && !httpUrl.isHttps) {
                    PolicyCheckResult(
                        allowed = false,
                        scope = scope,
                        reason = "外部公网接口必须使用 https:// 加密传输，防止 API Key 与语音明文泄露。"
                    )
                } else {
                    PolicyCheckResult(
                        allowed = true,
                        scope = scope,
                        reason = "自定义 API 模式放行"
                    )
                }
            }
        }
    }

    fun enforceHttpsForDownload(rawUrl: String): PolicyCheckResult {
        val httpUrl = parseSafeHttpUrl(rawUrl)
            ?: return PolicyCheckResult(
                allowed = false,
                scope = EndpointScope.INVALID,
                reason = "模型下载地址无效，请填写完整的 https:// 地址。"
            )
        val scope = classifyParsed(httpUrl)
        if (scope == EndpointScope.EXTERNAL && !httpUrl.isHttps) {
            return PolicyCheckResult(
                allowed = false,
                scope = scope,
                reason = "公网模型下载必须使用 https:// 加密源，防止模型权重被中间人篡改。"
            )
        }
        return PolicyCheckResult(
            allowed = true,
            scope = scope,
            reason = "下载源校验通过"
        )
    }

    fun sanitizeError(rawMessage: String?, secret: String): String {
        val msg = rawMessage?.takeIf { it.isNotBlank() } ?: "未知网络错误"
        if (secret.isBlank()) return msg
        return msg.replace(secret, "***")
    }

    private fun parseSafeHttpUrl(rawUrl: String): HttpUrl? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return null
        }
        return parsed
    }

    private fun classifyParsed(httpUrl: HttpUrl): EndpointScope {
        val host = httpUrl.host.lowercase(Locale.US).trim('[', ']')
        if (host.isEmpty()) return EndpointScope.INVALID
        return if (isLocalOrLanHost(host)) {
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1") {
                EndpointScope.LOCAL_DEVICE
            } else {
                EndpointScope.LAN
            }
        } else {
            EndpointScope.EXTERNAL
        }
    }

    fun isLocalOrLanHost(hostRaw: String): Boolean {
        val host = hostRaw.lowercase(Locale.US).trim('[', ']')
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1" || host.endsWith(".local")) {
            return true
        }
        val ipv4 = parseIpv4(host) ?: return isPrivateIpv6(host)
        val b0 = (ipv4 ushr 24) and 0xFF
        val b1 = (ipv4 ushr 16) and 0xFF

        if (b0 == 127) return true
        if (b0 == 10) return true
        if (b0 == 172 && b1 in 16..31) return true
        if (b0 == 192 && b1 == 168) return true
        if (b0 == 169 && b1 == 254) return true

        return false
    }

    private fun isPrivateIpv6(host: String): Boolean {
        if (!host.contains(":")) return false
        return host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")
    }

    private fun parseIpv4(host: String): Int? {
        val parts = host.split(".")
        if (parts.size != 4) return null
        var acc = 0
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return null
            val n = part.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            acc = (acc shl 8) or n
        }
        return acc
    }
}
