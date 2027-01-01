/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.lyrics

import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Zero-copy Shared Memory (`DirectByteBuffer`) bridge to Flow 7's Rust lyrics engine (`libflow_lyrics.so`).
 *
 * Both Kotlin and Rust read/write the exact same off-heap RAM pointers directly:
 * - Zero `jstring` UTF-16 <-> Modified UTF-8 conversions
 * - Zero `serde_json` / `org.json.JSONObject` allocation or parsing
 * - Zero JVM heap pinning
 * - Automatic fallback to pure Kotlin on host JVM unit tests or if `.so` is absent
 */
object FlowLyricsNative {
    private const val LYRICS_MAGIC = 0x464C4F57 // "FLOW"
    private const val LYRICS_VERSION = 2
    private const val HEADER_BYTES = 16
    private const val FRAME_STATE_BYTES = 64
    private const val DEFAULT_IN_BYTES = 64 * 1024
    private const val DEFAULT_OUT_BYTES = 128 * 1024
    private const val MAX_BUFFER_BYTES = 4 * 1024 * 1024

    @Volatile
    private var loaded: Boolean? = null

    private val bufferLock = Any()
    private var inBuf: ByteBuffer? = null
    private var outBuf: ByteBuffer? = null
    private var scratchBytes: ByteArray = ByteArray(1024)

    private fun ensureLoaded(): Boolean {
        loaded?.let { return it }
        return synchronized(this) {
            loaded?.let { return it }
            runCatching {
                System.loadLibrary("flow_lyrics")
                true
            }.getOrDefault(false).also { loaded = it }
        }
    }

    private fun ensureInBuffer(minCap: Int): ByteBuffer? {
        if (minCap <= 0 || minCap > MAX_BUFFER_BYTES) return null
        val cur = inBuf
        if (cur != null && cur.capacity() >= minCap) return cur
        val nextCap = maxOf(DEFAULT_IN_BYTES, cur?.capacity()?.times(2) ?: 0, minCap)
            .coerceAtMost(MAX_BUFFER_BYTES)
        if (nextCap < minCap) return null
        return ByteBuffer.allocateDirect(nextCap).order(ByteOrder.LITTLE_ENDIAN).also { inBuf = it }
    }

    private fun ensureOutBuffer(minCap: Int): ByteBuffer? {
        if (minCap <= 0 || minCap > MAX_BUFFER_BYTES) return null
        val cur = outBuf
        if (cur != null && cur.capacity() >= minCap) return cur
        val nextCap = maxOf(DEFAULT_OUT_BYTES, cur?.capacity()?.times(2) ?: 0, minCap)
            .coerceAtMost(MAX_BUFFER_BYTES)
        if (nextCap < minCap) return null
        return ByteBuffer.allocateDirect(nextCap).order(ByteOrder.LITTLE_ENDIAN).also { outBuf = it }
    }

    private fun readUtf8(buf: ByteBuffer, len: Int): String {
        if (len <= 0) return ""
        if (scratchBytes.size < len) {
            scratchBytes = ByteArray(maxOf(scratchBytes.size * 2, len))
        }
        buf.get(scratchBytes, 0, len)
        return String(scratchBytes, 0, len, Charsets.UTF_8)
    }

    @JvmStatic
    private external fun nativeParseLrcDirect(
        inBuf: ByteBuffer,
        inLen: Int,
        outBuf: ByteBuffer,
        outCap: Int,
    ): Int

    @JvmStatic
    private external fun nativeParseTtmlDirect(
        inBuf: ByteBuffer,
        rawLen: Int,
        langLen: Int,
        outBuf: ByteBuffer,
        outCap: Int,
    ): Int

    @JvmStatic
    private external fun nativeSynthesizeWordsDirect(
        inBuf: ByteBuffer,
        inLen: Int,
        outBuf: ByteBuffer,
        outCap: Int,
    ): Int

    @JvmStatic
    private external fun nativeStepFrameStateDirect(
        stateBuf: ByteBuffer,
        stateCap: Int,
        timelineBuf: ByteBuffer,
        lineCount: Int,
    ): Int

    /** Parses LRC / Enhanced LRC via shared DirectByteBuffer; returns null to trigger Kotlin fallback. */
    fun parseLrc(raw: String): List<LyricsEntry>? {
        if (raw.isBlank() || !ensureLoaded()) return null
        val rawBytes = raw.toByteArray(Charsets.UTF_8)
        if (rawBytes.isEmpty() || rawBytes.size > MAX_BUFFER_BYTES) return null

        return synchronized(bufferLock) {
            val ib = ensureInBuffer(rawBytes.size) ?: return@synchronized null
            ib.clear()
            ib.put(rawBytes)
            ib.flip()

            var ob = ensureOutBuffer(maxOf(DEFAULT_OUT_BYTES, rawBytes.size * 4)) ?: return@synchronized null
            ob.clear()
            var written = runCatching {
                nativeParseLrcDirect(ib, rawBytes.size, ob, ob.capacity())
            }.getOrDefault(0)
            if (written < 0) {
                val needed = -written
                ob = ensureOutBuffer(needed) ?: return@synchronized null
                ob.clear()
                written = runCatching {
                    nativeParseLrcDirect(ib, rawBytes.size, ob, ob.capacity())
                }.getOrDefault(0)
            }
            if (written < HEADER_BYTES || written > ob.capacity()) return@synchronized null
            decodeLyricsBinary(ob, written)
        }
    }

    /** Parses Apple Music / TTML XML via shared DirectByteBuffer; returns null to trigger Kotlin fallback. */
    fun parseTtml(raw: String, preferredLang: String = ""): List<LyricsEntry>? {
        if (raw.isBlank() || !ensureLoaded()) return null
        val rawBytes = raw.toByteArray(Charsets.UTF_8)
        val langBytes = if (preferredLang.isEmpty()) ByteArray(0) else preferredLang.toByteArray(Charsets.UTF_8)
        val total = rawBytes.size + langBytes.size
        if (rawBytes.isEmpty() || total < 0 || total > MAX_BUFFER_BYTES) return null

        return synchronized(bufferLock) {
            val ib = ensureInBuffer(total) ?: return@synchronized null
            ib.clear()
            ib.put(rawBytes)
            if (langBytes.isNotEmpty()) ib.put(langBytes)
            ib.flip()

            var ob = ensureOutBuffer(maxOf(DEFAULT_OUT_BYTES, rawBytes.size * 3)) ?: return@synchronized null
            ob.clear()
            var written = runCatching {
                nativeParseTtmlDirect(ib, rawBytes.size, langBytes.size, ob, ob.capacity())
            }.getOrDefault(0)
            if (written < 0) {
                val needed = -written
                ob = ensureOutBuffer(needed) ?: return@synchronized null
                ob.clear()
                written = runCatching {
                    nativeParseTtmlDirect(ib, rawBytes.size, langBytes.size, ob, ob.capacity())
                }.getOrDefault(0)
            }
            if (written < HEADER_BYTES || written > ob.capacity()) return@synchronized null
            decodeLyricsBinary(ob, written)
        }
    }

    data class SynthRequest(
        val index: Int,
        val startMs: Long,
        val nextStartMs: Long?,
        val text: String,
    )

    /** Synthesizes syllable-weighted word timings via shared DirectByteBuffer (zero JSON). */
    fun synthesizeWords(requests: List<SynthRequest>): Map<Int, List<WordTimestamp>>? {
        if (requests.isEmpty() || !ensureLoaded()) return null
        val encoded = requests.map { it to it.text.toByteArray(Charsets.UTF_8) }
        val inSize = 4 + encoded.sumOf { 24 + it.second.size }
        if (inSize <= 4 || inSize > MAX_BUFFER_BYTES) return null

        return synchronized(bufferLock) {
            val ib = ensureInBuffer(inSize) ?: return@synchronized null
            ib.clear()
            ib.putInt(encoded.size)
            for ((req, tb) in encoded) {
                ib.putInt(req.index)
                ib.putLong(req.startMs)
                ib.putLong(req.nextStartMs ?: -1L)
                ib.putInt(tb.size)
                ib.put(tb)
            }
            ib.flip()

            var ob = ensureOutBuffer(maxOf(DEFAULT_OUT_BYTES, inSize * 3)) ?: return@synchronized null
            ob.clear()
            var written = runCatching {
                nativeSynthesizeWordsDirect(ib, inSize, ob, ob.capacity())
            }.getOrDefault(0)
            if (written < 0) {
                ob = ensureOutBuffer(-written) ?: return@synchronized null
                ob.clear()
                written = runCatching {
                    nativeSynthesizeWordsDirect(ib, inSize, ob, ob.capacity())
                }.getOrDefault(0)
            }
            if (written < 4 || written > ob.capacity()) return@synchronized null
            decodeSynthBinary(ob, written)
        }
    }

    private fun decodeLyricsBinary(buf: ByteBuffer, written: Int): List<LyricsEntry>? {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.position(0)
        buf.limit(written)
        if (buf.remaining() < HEADER_BYTES) return null
        val magic = buf.int
        val version = buf.int
        /* val flags = */ buf.int
        val lineCount = buf.int
        if (magic != LYRICS_MAGIC || version != LYRICS_VERSION || lineCount <= 0) return null

        val out = ArrayList<LyricsEntry>(lineCount.coerceAtMost(8192))
        for (i in 0 until lineCount) {
            if (buf.remaining() < 20) return null
            val rawTime = buf.long
            val textLen = buf.int
            val trLen = buf.int
            val wordCount = buf.short.toInt() and 0xFFFF
            val agentLen = buf.get().toInt() and 0xFF
            val lineFlags = buf.get().toInt() and 0xFF
            val isBg = (lineFlags and 1) != 0
            if (textLen < 0 || trLen < 0 || buf.remaining().toLong() < textLen.toLong() + trLen.toLong() + agentLen.toLong()) return null

            val text = readUtf8(buf, textLen)
            val tr = if (trLen > 0) readUtf8(buf, trLen).takeIf { it.isNotBlank() } else null
            val agent = if (agentLen > 0) readUtf8(buf, agentLen).takeIf { it.isNotBlank() } else null
            val words = if (wordCount > 0) {
                ArrayList<WordTimestamp>(wordCount).apply {
                    for (w in 0 until wordCount) {
                        if (buf.remaining() < 20) return null
                        val b = buf.long
                        val e = buf.long
                        val wLen = buf.int
                        if (wLen < 0 || buf.remaining() < wLen) return null
                        val wt = readUtf8(buf, wLen).trim()
                        if (b >= 0L && e >= b && wt.isNotEmpty()) {
                            add(WordTimestamp(text = wt, startTime = b / 1000.0, endTime = e / 1000.0))
                        }
                    }
                }.takeIf { it.isNotEmpty() }
            } else null

            out += LyricsEntry(
                time = if (rawTime >= 0L) rawTime else 0L,
                text = text,
                words = words,
                agent = agent,
                isBackground = isBg,
                translatedTextFlow = MutableStateFlow(tr),
            )
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun decodeSynthBinary(buf: ByteBuffer, written: Int): Map<Int, List<WordTimestamp>>? {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.position(0)
        buf.limit(written)
        if (buf.remaining() < 4) return null
        val count = buf.int
        if (count <= 0) return null

        val out = HashMap<Int, List<WordTimestamp>>(count)
        for (i in 0 until count) {
            if (buf.remaining() < 8) return null
            val idx = buf.int
            val wc = buf.short.toInt() and 0xFFFF
            buf.short // reserved
            val words = ArrayList<WordTimestamp>(wc)
            for (w in 0 until wc) {
                if (buf.remaining() < 20) return null
                val b = buf.long
                val e = buf.long
                val wLen = buf.int
                if (wLen < 0 || buf.remaining() < wLen) return null
                val wt = readUtf8(buf, wLen).trim()
                if (b >= 0L && e >= b && wt.isNotEmpty()) {
                    words.add(WordTimestamp(text = wt, startTime = b / 1000.0, endTime = e / 1000.0))
                }
            }
            if (words.isNotEmpty()) {
                out[idx] = words
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /**
     * Zero-copy 60/120 Hz shared RAM slot for a single song's lyrics render loop.
     * Holds a packed `[i64; lineCount]` direct timeline buffer (written once per song)
     * plus a 64-byte direct state buffer read/written by both Kotlin and Rust without copying.
     */
    class LyricsFrameClock(private val lines: List<LyricsEntry>) {
        private val lineCount = lines.size
        private val useNative = ensureLoaded() && lineCount > 0
        private val stateBuf: ByteBuffer =
            ByteBuffer.allocateDirect(FRAME_STATE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        private val timelineBuf: ByteBuffer =
            ByteBuffer.allocateDirect((lineCount.coerceAtLeast(1)) * 8).order(ByteOrder.LITTLE_ENDIAN).apply {
                for (line in lines) {
                    putLong(line.time)
                }
                flip()
            }

        var activeLineIndex: Int = -1
            private set
        var wordProgress: Float = 0f
            private set
        var wordScale: Float = 1f
            private set
        var wordAlpha: Float = 0.36f
            private set
        var wordOffsetY: Float = 0f
            private set
        var isSinging: Boolean = false
            private set

        /** Finds active line index via zero-copy Rust binary search over shared RAM. */
        fun stepLine(playheadMs: Long): Int {
            if (lineCount == 0) {
                activeLineIndex = -1
                return -1
            }
            if (useNative) {
                stateBuf.putLong(0, playheadMs)
                stateBuf.putLong(8, 0L)
                stateBuf.putLong(16, 1000L)
                stateBuf.putInt(24, 0)
                activeLineIndex = nativeStepFrameStateDirect(stateBuf, FRAME_STATE_BYTES, timelineBuf, lineCount)
                return activeLineIndex
            }
            activeLineIndex = primaryLyricLineIndex(lines, playheadMs)
            return activeLineIndex
        }

        /** Computes active word progress/scale/alpha/lift directly inside the shared 64-byte RAM block. */
        fun stepWord(
            playheadMs: Long,
            wordStartMs: Long,
            wordEndMs: Long,
            modeId: Int,
        ) {
            if (useNative) {
                stateBuf.putLong(0, playheadMs)
                stateBuf.putLong(8, wordStartMs)
                stateBuf.putLong(16, wordEndMs)
                stateBuf.putInt(24, modeId)
                activeLineIndex = nativeStepFrameStateDirect(stateBuf, FRAME_STATE_BYTES, timelineBuf, lineCount)
                wordProgress = stateBuf.getFloat(32)
                wordScale = stateBuf.getFloat(36)
                wordAlpha = stateBuf.getFloat(40)
                wordOffsetY = stateBuf.getFloat(44)
                isSinging = stateBuf.getInt(48) != 0
                return
            }
            val span = (wordEndMs - wordStartMs).coerceAtLeast(50L).toFloat()
            val p = ((playheadMs - wordStartMs).toFloat() / span).coerceIn(0f, 1f)
            val singing = playheadMs in wordStartMs..wordEndMs
            wordProgress = p
            isSinging = singing
            wordAlpha = when {
                p >= 0.99f -> 1f
                p <= 0.01f -> 0.36f
                else -> 0.36f + 0.64f * p
            }
            if (modeId == 1 && singing) {
                val s = 1f + 0.045f * sin(p * PI.toFloat())
                wordScale = s
                wordOffsetY = -(s - 1f) * 32f
            } else {
                wordScale = 1f
                wordOffsetY = 0f
            }
        }
    }
}
