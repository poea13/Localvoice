package com.localvoice.ime.asr

import android.content.Context
import android.net.Uri
import com.localvoice.ime.data.AppConfig
import com.localvoice.ime.data.LocalModelType
import com.localvoice.ime.security.NetworkPolicyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

data class ResolvedLocalModel(
    val type: LocalModelType,
    val modelDir: File,
    val primaryModelPath: String,
    val secondaryModelPath: String = "",
    val tertiaryModelPath: String = "",
    val tokensPath: String,
    val totalBytes: Long,
    val verifiedHash: Boolean = false,
    val modelSha256: String? = null
)

class LocalModelManager(private val context: Context) {

    private val client = NetworkPolicyGuard.createSafeDownloadOkHttpClient(20, 300)

    fun primaryModelsRoot(): File = File(context.filesDir, "models").apply { mkdirs() }

    fun senseVoiceDir(): File = File(primaryModelsRoot(), "sensevoice").apply { mkdirs() }

    fun paraformerDir(): File = File(primaryModelsRoot(), "paraformer").apply { mkdirs() }

    private fun subDirName(type: LocalModelType): String = when (type) {
        LocalModelType.SENSE_VOICE -> "sensevoice"
        LocalModelType.PARAFORMER -> "paraformer"
        LocalModelType.FIRE_RED_ASR -> "firered"
        LocalModelType.QWEN3_ASR -> "qwen3"
        LocalModelType.WHISPER -> "whisper"
    }

    fun modelDir(type: LocalModelType): File = File(primaryModelsRoot(), subDirName(type)).apply { mkdirs() }

    fun findModel(type: LocalModelType): ResolvedLocalModel? {
        migrateVerifiedExternalModelIfPresent(type)
        val targetDir = modelDir(type)
        if (!targetDir.exists()) return null
        detectInDir(targetDir, type)?.let { return it }

        targetDir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                detectInDir(child, type)?.let { return it }
            }
        }
        return null
    }

    private fun migrateVerifiedExternalModelIfPresent(type: LocalModelType) {
        if (type != LocalModelType.SENSE_VOICE) return
        val destDir = senseVoiceDir()
        if (detectInDir(destDir, type) != null) return

        val extRoot = context.getExternalFilesDir("models") ?: return
        if (!extRoot.exists()) return
        val candidateDirs = buildList {
            add(File(extRoot, "sensevoice"))
            extRoot.listFiles()?.filter { it.isDirectory }?.forEach { add(it) }
        }
        for (srcDir in candidateDirs) {
            val found = detectInDir(srcDir, type) ?: continue
            val srcModel = File(found.primaryModelPath)
            val srcTokens = File(found.tokensPath)
            val modelSha = computeSha256(srcModel)
            val tokensSha = computeSha256(srcTokens)
            if (modelSha in KNOWN_MODEL_SHA256S && tokensSha in KNOWN_TOKENS_SHA256S) {
                val tmpTokens = File(destDir, "tokens.txt.tmp")
                val tmpModel = File(destDir, "${srcModel.name}.tmp")
                val dstTokens = File(destDir, "tokens.txt")
                val dstModel = File(destDir, srcModel.name)
                try {
                    srcTokens.inputStream().use { inp ->
                        FileOutputStream(tmpTokens).use { out ->
                            copyWithLimit(inp, out, MAX_TOKENS_BYTES, "tokens.txt")
                        }
                    }
                    srcModel.inputStream().use { inp ->
                        FileOutputStream(tmpModel).use { out ->
                            copyWithLimit(inp, out, MAX_MODEL_BYTES, srcModel.name)
                        }
                    }
                    if (computeSha256(tmpTokens) in KNOWN_TOKENS_SHA256S &&
                        computeSha256(tmpModel) in KNOWN_MODEL_SHA256S
                    ) {
                        if (dstTokens.exists()) dstTokens.delete()
                        if (dstModel.exists()) dstModel.delete()
                        if (!tmpTokens.renameTo(dstTokens)) tmpTokens.copyTo(dstTokens, overwrite = true)
                        if (!tmpModel.renameTo(dstModel)) tmpModel.copyTo(dstModel, overwrite = true)
                        srcModel.delete()
                        srcTokens.delete()
                        return
                    }
                } finally {
                    tmpTokens.delete()
                    tmpModel.delete()
                }
            }
        }
    }

    private fun detectInDir(dir: File, type: LocalModelType): ResolvedLocalModel? {
        if (!dir.exists() || !dir.isDirectory) return null
        val files = dir.listFiles()?.filter { it.isFile } ?: return null

        if (type == LocalModelType.QWEN3_ASR) {
            val conv = files.firstOrNull { it.name == "conv_frontend.onnx" }
                ?: files.firstOrNull { it.name == "conv_frontend.int8.onnx" }
                ?: return null
            val encoder = files.firstOrNull { it.name == "encoder.int8.onnx" }
                ?: files.firstOrNull { it.name == "encoder.onnx" }
                ?: return null
            val decoder = files.firstOrNull { it.name == "decoder.int8.onnx" }
                ?: files.firstOrNull { it.name == "decoder.onnx" }
                ?: return null
            val tokDir = File(dir, "tokenizer")
            if (!tokDir.exists() || !tokDir.isDirectory || !File(tokDir, "vocab.json").isFile) {
                return null
            }
            val tokBytes = tokDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
            return ResolvedLocalModel(
                type = type,
                modelDir = dir,
                primaryModelPath = conv.absolutePath,
                secondaryModelPath = encoder.absolutePath,
                tertiaryModelPath = decoder.absolutePath,
                tokensPath = tokDir.absolutePath,
                totalBytes = conv.length() + encoder.length() + decoder.length() + tokBytes
            )
        }

        val tokens = files.firstOrNull { it.name == "tokens.txt" } ?: return null

        return when (type) {
            LocalModelType.SENSE_VOICE,
            LocalModelType.PARAFORMER,
            LocalModelType.FIRE_RED_ASR -> {
                val model = files.firstOrNull { it.name == "model.int8.onnx" }
                    ?: files.firstOrNull { it.name == "model.onnx" }
                    ?: return null
                ResolvedLocalModel(
                    type = type,
                    modelDir = dir,
                    primaryModelPath = model.absolutePath,
                    tokensPath = tokens.absolutePath,
                    totalBytes = model.length() + tokens.length()
                )
            }

            LocalModelType.WHISPER -> {
                val encoder = files.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                    ?: return null
                val decoder = files.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                    ?: return null
                ResolvedLocalModel(
                    type = type,
                    modelDir = dir,
                    primaryModelPath = encoder.absolutePath,
                    secondaryModelPath = decoder.absolutePath,
                    tokensPath = tokens.absolutePath,
                    totalBytes = encoder.length() + decoder.length() + tokens.length()
                )
            }

            LocalModelType.QWEN3_ASR -> null
        }
    }

    suspend fun downloadOfficialSenseVoice(
        downloadUrl: String,
        onProgress: (percent: Int, message: String) -> Unit
    ): Result<ResolvedLocalModel> =
        downloadLocalModel(LocalModelType.SENSE_VOICE, downloadUrl, onProgress)

    suspend fun downloadLocalModel(
        type: LocalModelType,
        downloadUrl: String,
        onProgress: (percent: Int, message: String) -> Unit
    ): Result<ResolvedLocalModel> = withContext(Dispatchers.IO) {
        val cleanedUrl = downloadUrl.trim()
        val policy = NetworkPolicyGuard.enforceHttpsForDownload(cleanedUrl)
        if (!policy.allowed) {
            return@withContext Result.failure(SecurityException(policy.reason))
        }
        val pathOnly = cleanedUrl.substringBefore('?').lowercase()
        return@withContext if (pathOnly.endsWith(".tar.bz2") || pathOnly.endsWith(".tbz2")) {
            downloadAndExtractArchive(type, cleanedUrl, onProgress)
        } else {
            downloadDirectFilesFromBaseUrl(type, cleanedUrl, onProgress)
        }
    }

    private fun modelLabel(type: LocalModelType): String = when (type) {
        LocalModelType.SENSE_VOICE -> "SenseVoice"
        LocalModelType.PARAFORMER -> "Paraformer"
        LocalModelType.FIRE_RED_ASR -> "FireRedASR2"
        LocalModelType.QWEN3_ASR -> "Qwen3-ASR 0.6B"
        LocalModelType.WHISPER -> "Whisper"
    }

    private fun expectedArchiveSha256(type: LocalModelType, url: String): String? {
        val cleaned = url.trim()
        return when (type) {
            LocalModelType.SENSE_VOICE -> if (cleaned == AppConfig.DEFAULT_SENSEVOICE_URL) GITHUB_ARCHIVE_SHA256 else null
            LocalModelType.PARAFORMER -> if (cleaned == AppConfig.DEFAULT_PARAFORMER_URL) PARAFORMER_GITHUB_ARCHIVE_SHA256 else null
            LocalModelType.FIRE_RED_ASR ->
                if (cleaned == AppConfig.DEFAULT_FIRERED_URL || cleaned == AppConfig.MODELSCOPE_FIRERED_URL) FIRERED_GITHUB_ARCHIVE_SHA256 else null
            LocalModelType.QWEN3_ASR ->
                if (cleaned == AppConfig.DEFAULT_QWEN3_URL || cleaned == AppConfig.MODELSCOPE_QWEN3_URL) QWEN3_GITHUB_ARCHIVE_SHA256 else null
            LocalModelType.WHISPER -> null
        }
    }

    private fun isPinnedModelScopeUrl(type: LocalModelType, normalizedBase: String): Boolean {
        return when (type) {
            LocalModelType.SENSE_VOICE ->
                normalizedBase == AppConfig.MODELSCOPE_SENSEVOICE_BASE_URL.trimEnd('/')
            LocalModelType.PARAFORMER ->
                normalizedBase == AppConfig.MODELSCOPE_PARAFORMER_BASE_URL.trimEnd('/')
            LocalModelType.FIRE_RED_ASR,
            LocalModelType.QWEN3_ASR,
            LocalModelType.WHISPER -> false
        }
    }

    private fun knownModelHashesFor(type: LocalModelType): Set<String> = when (type) {
        LocalModelType.SENSE_VOICE -> KNOWN_MODEL_SHA256S
        LocalModelType.PARAFORMER -> KNOWN_PARAFORMER_MODEL_SHA256S
        LocalModelType.FIRE_RED_ASR,
        LocalModelType.QWEN3_ASR,
        LocalModelType.WHISPER -> emptySet()
    }

    private fun knownTokensHashesFor(type: LocalModelType): Set<String> = when (type) {
        LocalModelType.SENSE_VOICE -> KNOWN_TOKENS_SHA256S
        LocalModelType.PARAFORMER -> KNOWN_PARAFORMER_TOKENS_SHA256S
        LocalModelType.FIRE_RED_ASR,
        LocalModelType.QWEN3_ASR,
        LocalModelType.WHISPER -> emptySet()
    }

    private suspend fun downloadAndExtractArchive(
        type: LocalModelType,
        downloadUrl: String,
        onProgress: (percent: Int, message: String) -> Unit
    ): Result<ResolvedLocalModel> {
        val targetDir = modelDir(type)
        val label = modelLabel(type)
        val archiveFile = File(context.cacheDir, "${type.name.lowercase()}_download.tar.bz2")
        return try {
            withContext(Dispatchers.Main) { onProgress(0, "正在连接 $label 模型下载源...") }
            NetworkPolicyGuard.executeDownloadWithSafeRedirects(client, downloadUrl).use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(
                        IllegalStateException("下载失败 HTTP ${response.code}: ${response.message}")
                    )
                }
                val body = response.body
                    ?: return Result.failure(IllegalStateException("响应体为空"))
                val contentLen = body.contentLength()

                body.byteStream().use { input ->
                    FileOutputStream(archiveFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var downloaded = 0L
                        var lastReport = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            downloaded += read
                            if (downloaded > MAX_ARCHIVE_BYTES) {
                                throw SecurityException("压缩包体积超过安全上限 (${MAX_ARCHIVE_BYTES / (1024 * 1024)}MB)")
                            }
                            output.write(buf, 0, read)
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 250) {
                                lastReport = now
                                val pct = if (contentLen > 0) {
                                    ((downloaded * 85) / contentLen).toInt().coerceIn(1, 85)
                                } else {
                                    40
                                }
                                val mb = String.format("%.1f", downloaded / (1024.0 * 1024.0))
                                val totalMb = if (contentLen > 0) {
                                    String.format(" / %.1f MB", contentLen / (1024.0 * 1024.0))
                                } else ""
                                withContext(Dispatchers.Main) {
                                    onProgress(pct, "正在下载 $label：$mb MB$totalMb")
                                }
                            }
                        }
                    }
                }
            }

            val expectedArchiveSha = expectedArchiveSha256(type, downloadUrl)
            var archiveVerified = false
            if (expectedArchiveSha != null) {
                withContext(Dispatchers.Main) { onProgress(86, "正在校验官方压缩包 SHA-256...") }
                val archiveSha = computeSha256(archiveFile)
                if (archiveSha != expectedArchiveSha) {
                    archiveFile.delete()
                    return Result.failure(
                        SecurityException("模型压缩包 SHA-256 校验失败，已拒绝解压")
                    )
                }
                archiveVerified = true
            }

            withContext(Dispatchers.Main) { onProgress(88, "正在解压 $label 模型（大文件请稍候）...") }
            FileInputStream(archiveFile).use { fis ->
                extractTarBz2(fis, targetDir, type)
            }
            archiveFile.delete()

            val resolved = findModel(type)
                ?: return Result.failure(
                    IllegalStateException("解压完成，但未在目录中找到完整模型文件")
                )
            val mainModelFile = if (type == LocalModelType.QWEN3_ASR) {
                File(resolved.secondaryModelPath)
            } else {
                File(resolved.primaryModelPath)
            }
            val modelSha = computeSha256(mainModelFile)
            if (type == LocalModelType.SENSE_VOICE && expectedArchiveSha != null) {
                val tokensSha = computeSha256(File(resolved.tokensPath))
                val innerOk = modelSha in KNOWN_MODEL_SHA256S && tokensSha in KNOWN_TOKENS_SHA256S
                if (!innerOk) {
                    deleteLocalModel(type)
                    return Result.failure(SecurityException("解压后的模型文件 SHA-256 校验未通过，已清理"))
                }
            }
            val verified = archiveVerified ||
                (modelSha in knownModelHashesFor(type) &&
                    File(resolved.tokensPath).isFile &&
                    computeSha256(File(resolved.tokensPath)) in knownTokensHashesFor(type))
            withContext(Dispatchers.Main) { onProgress(100, "$label 本地模型已就绪") }
            Result.success(resolved.copy(verifiedHash = verified, modelSha256 = modelSha))
        } catch (e: Exception) {
            archiveFile.delete()
            Result.failure(e)
        }
    }

    private suspend fun downloadDirectFilesFromBaseUrl(
        type: LocalModelType,
        baseUrl: String,
        onProgress: (percent: Int, message: String) -> Unit
    ): Result<ResolvedLocalModel> {
        if (type == LocalModelType.QWEN3_ASR) {
            return Result.failure(IllegalArgumentException("Qwen3-ASR 请使用官方 .tar.bz2 压缩包地址下载或导入"))
        }
        val targetDir = modelDir(type)
        val label = modelLabel(type)
        val normalizedBase = baseUrl.trim().trimEnd('/')
        val isPinnedModelScope = isPinnedModelScopeUrl(type, normalizedBase)
        val tokensTmp = File(targetDir, "tokens.txt.tmp")
        val modelTmp = File(targetDir, "model.int8.onnx.tmp")
        val tokensDest = File(targetDir, "tokens.txt")
        val modelDest = File(targetDir, "model.int8.onnx")

        val expectedTokensHashes = knownTokensHashesFor(type)
        val expectedModelHashes = knownModelHashesFor(type)

        return try {
            withContext(Dispatchers.Main) { onProgress(1, "正在从国内直连源下载 $label 词表 tokens.txt...") }
            downloadSingleFile("$normalizedBase/tokens.txt", tokensTmp, MAX_TOKENS_BYTES) { _, _ -> }
            val tokensSha = computeSha256(tokensTmp)
            if (isPinnedModelScope && tokensSha !in expectedTokensHashes) {
                throw SecurityException("词表 tokens.txt SHA-256 校验失败，已丢弃")
            }

            withContext(Dispatchers.Main) { onProgress(5, "正在下载 $label 量化模型 model.int8.onnx...") }
            downloadSingleFile("$normalizedBase/model.int8.onnx", modelTmp, MAX_MODEL_BYTES) { downloaded, total ->
                val pct = if (total > 0) {
                    (5 + ((downloaded * 93) / total).toInt()).coerceIn(5, 98)
                } else {
                    50
                }
                val mb = String.format("%.1f", downloaded / (1024.0 * 1024.0))
                val totalMb = if (total > 0) {
                    String.format(" / %.1f MB", total / (1024.0 * 1024.0))
                } else ""
                withContext(Dispatchers.Main) {
                    onProgress(pct, "正在下载 $label：$mb MB$totalMb")
                }
            }
            val modelSha = computeSha256(modelTmp)
            if (isPinnedModelScope && modelSha !in expectedModelHashes) {
                throw SecurityException("模型 model.int8.onnx SHA-256 校验失败，已丢弃")
            }

            if (tokensDest.exists()) tokensDest.delete()
            if (!tokensTmp.renameTo(tokensDest)) {
                tokensTmp.copyTo(tokensDest, overwrite = true)
                tokensTmp.delete()
            }
            if (modelDest.exists()) modelDest.delete()
            if (!modelTmp.renameTo(modelDest)) {
                modelTmp.copyTo(modelDest, overwrite = true)
                modelTmp.delete()
            }

            val resolved = findModel(type)
                ?: return Result.failure(
                    IllegalStateException("下载完成，但未检测到 model.int8.onnx 与 tokens.txt")
                )
            val verified = modelSha in expectedModelHashes && tokensSha in expectedTokensHashes
            withContext(Dispatchers.Main) { onProgress(100, "$label 本地模型已就绪") }
            Result.success(resolved.copy(verifiedHash = verified, modelSha256 = modelSha))
        } catch (e: Exception) {
            tokensTmp.delete()
            modelTmp.delete()
            Result.failure(e)
        }
    }

    private suspend fun downloadSingleFile(
        fileUrl: String,
        destFile: File,
        maxBytes: Long,
        onBytes: suspend (downloaded: Long, total: Long) -> Unit
    ) {
        destFile.parentFile?.mkdirs()
        NetworkPolicyGuard.executeDownloadWithSafeRedirects(client, fileUrl).use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("下载失败 HTTP ${response.code}: $fileUrl")
            }
            val body = response.body ?: throw IllegalStateException("响应体为空: $fileUrl")
            val contentLen = body.contentLength()
            if (contentLen > maxBytes) {
                throw SecurityException("文件体积超过安全上限: $fileUrl")
            }
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var downloaded = 0L
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        downloaded += read
                        if (downloaded > maxBytes) {
                            throw SecurityException("下载文件体积超过安全上限: $fileUrl")
                        }
                        output.write(buf, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            onBytes(downloaded, contentLen)
                        }
                    }
                    onBytes(downloaded, contentLen)
                }
            }
        }
    }

    suspend fun importModelFromUri(
        uri: Uri,
        displayName: String,
        onProgress: (String) -> Unit
    ): Result<String> = importModelFromUri(LocalModelType.SENSE_VOICE, uri, displayName, onProgress)

    suspend fun importModelFromUri(
        type: LocalModelType,
        uri: Uri,
        displayName: String,
        onProgress: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val targetDir = modelDir(type)
        val lower = displayName.lowercase()
        val expectedModels = knownModelHashesFor(type)
        val expectedTokens = knownTokensHashesFor(type)
        try {
            val resolver = context.contentResolver
            resolver.openInputStream(uri)?.use { rawIn ->
                when {
                    lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> {
                        withContext(Dispatchers.Main) { onProgress("正在流式解压 .tar.bz2 模型包...") }
                        extractTarBz2(rawIn, targetDir, type)
                        val resolved = findModel(type)
                        val shaTarget = if (type == LocalModelType.QWEN3_ASR) {
                            resolved?.secondaryModelPath
                        } else {
                            resolved?.primaryModelPath
                        }
                        val modelSha = shaTarget?.let { computeSha256(File(it)) }
                        val tag = if (modelSha != null && modelSha in expectedModels) {
                            "SHA-256 已校验 (${modelSha.take(12)}…)"
                        } else if (modelSha != null) {
                            "未验证来源 (SHA-256: ${modelSha.take(12)}…)"
                        } else ""
                        Result.success("已解压模型包至内部私有目录 $tag")
                    }

                    type != LocalModelType.QWEN3_ASR &&
                        (lower.endsWith(".onnx") || lower == "tokens.txt" || lower.endsWith(".txt")) -> {
                        val safeName = File(displayName).name
                        val isTxt = lower.endsWith(".txt")
                        val destName = if (lower.endsWith(".onnx") && safeName != "model.onnx") {
                            "model.int8.onnx"
                        } else if (isTxt) {
                            "tokens.txt"
                        } else {
                            safeName
                        }
                        val outFile = File(targetDir, destName)
                        val limit = if (isTxt) MAX_TOKENS_BYTES else MAX_MODEL_BYTES
                        withContext(Dispatchers.Main) { onProgress("正在导入 $destName ...") }
                        FileOutputStream(outFile).use { out ->
                            copyWithLimit(rawIn, out, limit, destName)
                        }
                        val sha = computeSha256(outFile)
                        val verified = if (isTxt) sha in expectedTokens else sha in expectedModels
                        val tag = if (verified) {
                            "SHA-256 已校验 (${sha.take(12)}…)"
                        } else {
                            "未验证来源 (SHA-256: ${sha.take(12)}…)"
                        }
                        Result.success("已导入 $destName · $tag")
                    }

                    else -> Result.failure(
                        IllegalArgumentException("不支持的文件类型：$displayName（请导入官方 .tar.bz2 模型包）")
                    )
                }
            } ?: Result.failure(IllegalStateException("无法读取所选文件"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deleteSenseVoiceModels(): Boolean = deleteLocalModel(LocalModelType.SENSE_VOICE)

    fun deleteLocalModel(type: LocalModelType): Boolean {
        var deletedAny = false
        val subName = subDirName(type)
        val dir = File(primaryModelsRoot(), subName)
        if (dir.exists()) {
            dir.deleteRecursively()
            deletedAny = true
        }
        context.getExternalFilesDir("models")?.let { extRoot ->
            val extDir = File(extRoot, subName)
            if (extDir.exists()) {
                extDir.deleteRecursively()
                deletedAny = true
            }
        }
        return deletedAny
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractTarBz2(inputStream: InputStream, targetDir: File, type: LocalModelType) {
        targetDir.mkdirs()
        val canonicalRoot = targetDir.canonicalPath
        val tokenizerDir = if (type == LocalModelType.QWEN3_ASR) {
            File(targetDir, "tokenizer").apply { mkdirs() }
        } else null

        BufferedInputStream(inputStream, 32 * 1024).use { bis ->
            BZip2CompressorInputStream(bis).use { bzis ->
                TarArchiveInputStream(bzis).use { tais ->
                    var entry = tais.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val leafName = File(entry.name).name
                            val destFileAndLimit: Pair<File, Long>? = when {
                                type == LocalModelType.QWEN3_ASR && leafName in QWEN3_MODEL_FILES ->
                                    File(targetDir, leafName) to MAX_MODEL_BYTES
                                type == LocalModelType.QWEN3_ASR && leafName in QWEN3_TOKENIZER_FILES && tokenizerDir != null ->
                                    File(tokenizerDir, leafName) to MAX_TOKENS_BYTES
                                type != LocalModelType.QWEN3_ASR &&
                                    (leafName == "model.int8.onnx" || leafName == "model.onnx" || leafName == "tokens.txt") ->
                                    File(targetDir, leafName) to (if (leafName == "tokens.txt") MAX_TOKENS_BYTES else MAX_MODEL_BYTES)
                                else -> null
                            }

                            if (destFileAndLimit != null) {
                                val (outFile, maxFileBytes) = destFileAndLimit
                                val canonicalOut = outFile.canonicalPath
                                if (!canonicalOut.startsWith(canonicalRoot + File.separator)) {
                                    throw SecurityException("检测到非法压缩包路径：${entry.name}")
                                }
                                FileOutputStream(outFile).use { fos ->
                                    copyWithLimit(tais, fos, maxFileBytes, leafName)
                                }
                            }
                        }
                        entry = tais.nextEntry
                    }
                }
            }
        }
    }

    private fun copyWithLimit(
        input: InputStream,
        output: OutputStream,
        maxBytes: Long,
        label: String
    ) {
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw SecurityException("文件 $label 体积超过安全上限 (${maxBytes / (1024 * 1024)}MB)")
            }
            output.write(buf, 0, read)
        }
    }

    companion object {
        private const val MAX_TOKENS_BYTES = 32L * 1024L * 1024L
        private const val MAX_MODEL_BYTES = 2048L * 1024L * 1024L
        private const val MAX_ARCHIVE_BYTES = 2048L * 1024L * 1024L

        private val QWEN3_MODEL_FILES = setOf(
            "conv_frontend.onnx",
            "conv_frontend.int8.onnx",
            "encoder.int8.onnx",
            "encoder.onnx",
            "decoder.int8.onnx",
            "decoder.onnx"
        )
        private val QWEN3_TOKENIZER_FILES = setOf(
            "vocab.json",
            "merges.txt",
            "tokenizer_config.json",
            "tokenizer.json",
            "special_tokens_map.json",
            "added_tokens.json",
            "chat_template.jinja"
        )

        const val GITHUB_ARCHIVE_SHA256 =
            "7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63"
        const val GITHUB_MODEL_SHA256 =
            "12ca1a2ae7ecf3e0019ef2822307ee0b5cadc9196569e379b4c4026f8205276d"
        const val MODELSCOPE_MODEL_SHA256 =
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
        const val KNOWN_TOKENS_SHA256 =
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"

        val KNOWN_MODEL_SHA256S = setOf(GITHUB_MODEL_SHA256, MODELSCOPE_MODEL_SHA256)
        val KNOWN_TOKENS_SHA256S = setOf(KNOWN_TOKENS_SHA256)

        const val PARAFORMER_GITHUB_ARCHIVE_SHA256 =
            "a071ee5419e14adb34d7f970ab98105a45e6608018b168f023ca2e4810744abe"
        const val PARAFORMER_MODELSCOPE_MODEL_SHA256 =
            "90bc03034ae1bef9575f8cc798cd1519c8be8aa9e8b458a033e32017ff4d584c"
        const val PARAFORMER_MODELSCOPE_TOKENS_SHA256 =
            "6c0e3b35cece259829e6cb5b8d90d13db88f61ea3a2953d11898e4b2bfd7a2e2"

        val KNOWN_PARAFORMER_MODEL_SHA256S = setOf(PARAFORMER_MODELSCOPE_MODEL_SHA256)
        val KNOWN_PARAFORMER_TOKENS_SHA256S = setOf(PARAFORMER_MODELSCOPE_TOKENS_SHA256)

        const val FIRERED_GITHUB_ARCHIVE_SHA256 =
            "1da8b737ecc5e29f36759a4460c754863e7c919a4ba325aea187331fbfc83274"
        const val QWEN3_GITHUB_ARCHIVE_SHA256 =
            "393f8a14e2f5fb96746aaab342997a40641001fbd5bf9592a080a8329178ee96"
    }
}
