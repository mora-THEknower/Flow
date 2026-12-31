/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * On-demand downloader for heavy optional AI / dictionary packs hosted on
 * `mora-THEknower/Flow` release tag `models-v1`. Keeps the base APK ~41 MB smaller
 * while preserving full functionality whenever the user opts in.
 */
object LyraModelManager {
    private const val RELEASE_BASE = "https://github.com/mora-THEknower/Flow/releases/download/models-v1"
    private const val MODELS_DIR = "lyra_models"

    enum class Pack(
        val id: String,
        val displayName: String,
        val description: String,
        val fileName: String,
        val approxSizeMb: Float,
        val isZip: Boolean = false,
        val expectedSha256: String = "",
    ) {
        UVR_VOCAL(
            id = "uvr_mdxnet_9482",
            displayName = "Lyra AI Stem Separation",
            description = "On-device vocal/instrumental splitter (UVR-MDX-NET)",
            fileName = "uvr_mdxnet_9482.onnx",
            approxSizeMb = 28.3f,
            expectedSha256 = "f4f365207c56deb115bceedff3ad8fe98a751c745f9e370cecec6226b8b47184",
        ),
        BEAT_TRACKER(
            id = "beat_this_u8",
            displayName = "Lyra AI Beat Tracker",
            description = "On-device beat & tempo analyzer for smooth DJ transitions",
            fileName = "beat_this_u8.onnx",
            approxSizeMb = 4.3f,
            expectedSha256 = "fe7bbf705a5a137b164e1c693822bb8812b1ae9b9da6808de80f10293be582fe",
        ),
        KUROMOJI_DICT(
            id = "kuromoji_ipadic",
            displayName = "Japanese Romaji Dictionary",
            description = "Kanji-to-romaji conversion for Japanese lyrics",
            fileName = "kuromoji-ipadic.zip",
            approxSizeMb = 12.7f,
            isZip = true,
            expectedSha256 = "168af46b72af5e6f75a08dd9853e3f8118949919fc8b25ecb14c41bbe6e2eeca",
        ),
    }

    sealed interface PackState {
        data object NotInstalled : PackState
        data class Downloading(val progress: Float) : PackState
        data object Installed : PackState
        data class Failed(val message: String) : PackState
    }

    private val stateFlows = Pack.entries.associateWith {
        MutableStateFlow<PackState>(PackState.NotInstalled)
    }

    fun observe(context: Context, pack: Pack): StateFlow<PackState> {
        val flow = stateFlows.getValue(pack)
        if (flow.value is PackState.NotInstalled && isInstalled(context, pack)) {
            flow.value = PackState.Installed
        }
        return flow.asStateFlow()
    }

    fun dir(context: Context): File = File(context.filesDir, MODELS_DIR).apply { mkdirs() }

    fun fileFor(context: Context, pack: Pack): File {
        val root = dir(context)
        return if (pack.isZip) File(root, pack.id) else File(root, pack.fileName)
    }

    fun isInstalled(context: Context, pack: Pack): Boolean {
        val target = fileFor(context, pack)
        return if (pack.isZip) {
            target.isDirectory && (target.listFiles()?.isNotEmpty() == true)
        } else {
            target.isFile && target.length() > 1024L
        }
    }

    suspend fun download(context: Context, pack: Pack): Result<File> = withContext(Dispatchers.IO) {
        val flow = stateFlows.getValue(pack)
        flow.value = PackState.Downloading(0f)
        val root = dir(context)
        val tmp = File(root, "${pack.fileName}.tmp")
        val target = fileFor(context, pack)
        try {
            val conn = (URL("$RELEASE_BASE/${pack.fileName}").openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed (HTTP $code)")
            }
            val total = conn.contentLengthLong.coerceAtLeast(1L)
            val digest = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        readTotal += n
                        if (total > 1L) {
                            flow.value = PackState.Downloading((readTotal.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (pack.expectedSha256.length == 64 && !actualSha.equals(pack.expectedSha256, ignoreCase = true)) {
                tmp.delete()
                throw SecurityException("Checksum mismatch for ${pack.displayName}")
            }
            if (pack.isZip) {
                target.deleteRecursively()
                target.mkdirs()
                val canonicalRoot = target.canonicalPath + File.separator
                ZipInputStream(tmp.inputStream().buffered()).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val outFile = File(target, entry.name)
                        if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                            throw SecurityException("Invalid zip entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                        }
                        zis.closeEntry()
                    }
                }
                tmp.delete()
            } else {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
            flow.value = PackState.Installed
            Result.success(target)
        } catch (e: Exception) {
            tmp.delete()
            flow.value = PackState.Failed(e.message ?: "Download error")
            Result.failure(e)
        }
    }

    fun delete(context: Context, pack: Pack) {
        val target = fileFor(context, pack)
        if (target.isDirectory) target.deleteRecursively() else target.delete()
        stateFlows.getValue(pack).value = PackState.NotInstalled
    }
}
