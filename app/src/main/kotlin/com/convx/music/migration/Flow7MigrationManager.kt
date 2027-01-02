/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.migration

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.convx.music.db.MusicDatabase
import com.convx.music.db.entities.FormatEntity
import com.convx.music.db.entities.LyricsEntity
import com.convx.music.db.entities.PlaylistEntity
import com.convx.music.db.entities.PlaylistSongMap
import com.convx.music.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.time.LocalDateTime

/**
 * Non-destructive, zero-loss migrator for legacy Flow 7 downloads (`filesDir/downloads/`).
 *
 * Flow 7 and Flow 8 share `applicationId = "neo.omar.flow"`, so upgrading in-place preserves
 * all legacy files on disk:
 * - `filesDir/downloads/index.json` (metadata, playlists/owners, tracks)
 * - `filesDir/downloads/youtube/<videoId>.<m4a|webm|opus|mp3|...>` (plain audio)
 * - `filesDir/downloads/youtube/<videoId>.jpg` (sidecar cover art)
 * - `filesDir/downloads/youtube/<videoId>.lrc` or `.txt` (sidecar lyrics)
 *
 * Originals are NEVER deleted automatically. Cleanup runs only after explicit user confirmation.
 */
object Flow7MigrationManager {
    private const val LEGACY_ROOT_DIR = "downloads"
    private const val LEGACY_YT_DIR = "youtube"
    private const val LEGACY_INDEX = "index.json"
    private const val LEGACY_COVERS_OUT = "flow7_covers"
    private val AUDIO_EXTS = setOf("m4a", "webm", "opus", "mp3", "mp4", "ogg", "flac", "wav", "aac", "3gp")

    data class LegacySummary(
        val youtubeFiles: Int,
        val spotifyOnlyEntries: Int,
        val coversCount: Int,
        val lyricsCount: Int,
        val totalBytes: Long,
    ) {
        val hasAnything: Boolean get() = youtubeFiles > 0 || spotifyOnlyEntries > 0
    }

    sealed class MigrationState {
        data object Idle : MigrationState()
        data class Available(val summary: LegacySummary) : MigrationState()
        data class Running(val done: Int, val total: Int, val currentTitle: String) : MigrationState()
        data class Complete(
            val migratedSongs: Int,
            val migratedCovers: Int,
            val migratedLyrics: Int,
            val spotifyMetadataOnly: Int,
            val failed: Int,
        ) : MigrationState()
        data class Error(val message: String) : MigrationState()
    }

    private val _state = MutableStateFlow<MigrationState>(MigrationState.Idle)
    val state: StateFlow<MigrationState> = _state.asStateFlow()

    /** Parses legacy `index.json` into lightweight track & playlist metadata maps (testable on JVM). */
    internal data class LegacyTrackMeta(
        val videoId: String,
        val title: String,
        val artist: String,
        val album: String?,
        val durationSec: Int,
        val coverUrl: String?,
        val isSpotify: Boolean,
    )

    internal data class LegacyIndexData(
        val tracks: Map<String, LegacyTrackMeta>,
        val owners: Map<String, Pair<String, List<String>>>, // ownerId -> (name, trackIds)
    )

    internal fun parseIndexJson(raw: String): LegacyIndexData {
        val root = runCatching { JSONObject(raw) }.getOrNull()
            ?: return LegacyIndexData(emptyMap(), emptyMap())

        val tracksOut = LinkedHashMap<String, LegacyTrackMeta>()
        val tracksObj = root.optJSONObject("tracks")
        if (tracksObj != null) {
            val keys = tracksObj.keys()
            while (keys.hasNext()) {
                val uri = keys.next()
                val obj = tracksObj.optJSONObject(uri) ?: continue
                val isSpotify = uri.startsWith("spotify:")
                val id = when {
                    uri.contains(":video:") -> uri.substringAfterLast(":video:")
                    uri.contains(":") -> uri.substringAfterLast(":")
                    else -> uri
                }.trim()
                if (id.isEmpty()) continue
                val title = obj.optString("name").ifBlank { obj.optString("title", id) }
                val artist = obj.optString("artist").ifBlank {
                    obj.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty()
                }
                val album = obj.optString("album").takeIf { it.isNotBlank() }
                val durMs = obj.optLong("durationMs", 0L)
                val durSec = if (durMs > 0L) (durMs / 1000L).toInt() else obj.optInt("duration", -1)
                val coverUrl = obj.optString("artworkUrl")
                    .ifBlank { obj.optString("imageUrl") }
                    .ifBlank { obj.optString("coverUrl") }
                    .takeIf { it.isNotBlank() }
                tracksOut[id] = LegacyTrackMeta(id, title, artist, album, durSec, coverUrl, isSpotify)
            }
        }

        val ownersOut = LinkedHashMap<String, Pair<String, List<String>>>()
        val ownersObj = root.optJSONObject("owners")
        val labelsObj = root.optJSONObject("labels")
        if (ownersObj != null) {
            val oKeys = ownersObj.keys()
            while (oKeys.hasNext()) {
                val ownerId = oKeys.next()
                val arr = ownersObj.optJSONArray(ownerId) ?: continue
                val ids = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val uri = arr.optString(i)
                    if (uri.isBlank() || uri.startsWith("spotify:")) continue
                    ids += if (uri.contains(":")) uri.substringAfterLast(":") else uri
                }
                val name = labelsObj?.optJSONObject(ownerId)?.optString("name")
                    ?.takeIf { it.isNotBlank() }
                    ?: if (ownerId == "downloads:tracks") "Flow 7 Downloads" else ownerId.substringAfterLast(":")
                if (ids.isNotEmpty()) ownersOut[ownerId] = name to ids
            }
        }
        return LegacyIndexData(tracksOut, ownersOut)
    }

    /** Lightweight IO scan of `filesDir/downloads/` — safe to run after first draw. */
    fun scanDirectory(filesDir: File): LegacySummary? {
        val root = File(filesDir, LEGACY_ROOT_DIR)
        if (!root.isDirectory) return null
        val ytDir = File(root, LEGACY_YT_DIR)
        val ytFiles = if (ytDir.isDirectory) {
            ytDir.listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in AUDIO_EXTS && it.length() > 0L }
        } else emptyList()

        val indexFile = File(root, LEGACY_INDEX)
        val indexData = if (indexFile.isFile) parseIndexJson(runCatching { indexFile.readText() }.getOrDefault("")) else LegacyIndexData(emptyMap(), emptyMap())
        val spotifyCount = indexData.tracks.values.count { it.isSpotify }

        val covers = if (ytDir.isDirectory) {
            ytDir.listFiles().orEmpty().count { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") && it.length() > 0L }
        } else 0
        val lyrics = if (ytDir.isDirectory) {
            ytDir.listFiles().orEmpty().count { it.isFile && it.extension.lowercase() in setOf("lrc", "txt") && it.length() > 0L }
        } else 0
        val totalBytes = ytFiles.sumOf { it.length() }

        val summary = LegacySummary(ytFiles.size, spotifyCount, covers, lyrics, totalBytes)
        return summary.takeIf { it.hasAnything }
    }

    suspend fun detectLegacyDownloads(context: Context): LegacySummary? = withContext(Dispatchers.IO) {
        val summary = scanDirectory(context.filesDir)
        if (summary != null && _state.value is MigrationState.Idle) {
            _state.value = MigrationState.Available(summary)
        }
        summary
    }

    /**
     * Imports legacy Flow 7 YouTube audio, covers, lyrics, and playlists into Flow 8's
     * private `SimpleCache` and Room database without deleting any legacy files.
     */
    suspend fun migrateAll(
        context: Context,
        database: MusicDatabase,
        downloadCache: Cache,
    ): MigrationState = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, LEGACY_ROOT_DIR)
        val ytDir = File(root, LEGACY_YT_DIR)
        val indexFile = File(root, LEGACY_INDEX)
        val indexData = if (indexFile.isFile) parseIndexJson(runCatching { indexFile.readText() }.getOrDefault("")) else LegacyIndexData(emptyMap(), emptyMap())
        val spotifyCount = indexData.tracks.values.count { it.isSpotify }

        val audioFiles = if (ytDir.isDirectory) {
            ytDir.listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in AUDIO_EXTS && it.length() > 0L }
        } else emptyList()

        if (audioFiles.isEmpty() && spotifyCount == 0) {
            val done = MigrationState.Complete(0, 0, 0, 0, 0)
            _state.value = done
            return@withContext done
        }

        val coversOutDir = File(context.filesDir, LEGACY_COVERS_OUT).apply { mkdirs() }
        var migratedSongs = 0
        var migratedCovers = 0
        var migratedLyrics = 0
        var failed = 0
        val migratedIds = HashSet<String>()
        val now = LocalDateTime.now()

        try {
            audioFiles.forEachIndexed { idx, file ->
                val videoId = file.nameWithoutExtension
                val meta = indexData.tracks[videoId]
                val title = meta?.title ?: videoId
                _state.value = MigrationState.Running(idx + 1, audioFiles.size, title)

                val ok = runCatching {
                    // 1. Copy audio into Flow 8's private SimpleCache using CacheWriter (idempotent).
                    val cachedBytes = downloadCache.getCachedBytes(videoId, 0L, file.length())
                    if (cachedBytes < file.length()) {
                        val dataSource = CacheDataSource.Factory()
                            .setCache(downloadCache)
                            .setUpstreamDataSourceFactory(FileDataSource.Factory())
                            .createDataSource()
                        val spec = DataSpec.Builder()
                            .setUri(Uri.fromFile(file))
                            .setKey(videoId)
                            .setLength(file.length())
                            .build()
                        CacheWriter(dataSource, spec, null, null).cache()
                    }

                    // 2. Preserve offline cover art inside Flow 8's private filesDir.
                    val sidecarCover = listOf("jpg", "jpeg", "png", "webp")
                        .map { File(ytDir, "$videoId.$it") }
                        .firstOrNull { it.isFile && it.length() > 0L }
                    val localCoverUri = if (sidecarCover != null) {
                        val dst = File(coversOutDir, "$videoId.${sidecarCover.extension}")
                        if (!dst.exists() || dst.length() != sidecarCover.length()) {
                            sidecarCover.copyTo(dst, overwrite = true)
                        }
                        migratedCovers++
                        Uri.fromFile(dst).toString()
                    } else {
                        meta?.coverUrl
                    }

                    // 3. Upsert SongEntity & FormatEntity inside Room DB.
                    val ext = file.extension.lowercase()
                    val mime = when (ext) {
                        "webm", "opus" -> "audio/webm"
                        "mp3" -> "audio/mpeg"
                        "ogg" -> "audio/ogg"
                        "flac" -> "audio/flac"
                        else -> "audio/mp4"
                    }
                    database.query {
                        val existing = getSongByIdBlocking(videoId)?.song
                        if (existing == null) {
                            insert(
                                SongEntity(
                                    id = videoId,
                                    title = title,
                                    duration = meta?.durationSec ?: -1,
                                    thumbnailUrl = localCoverUri,
                                    albumName = meta?.album,
                                    inLibrary = now,
                                    dateDownload = now,
                                    isDownloaded = true,
                                ),
                            )
                        } else if (!existing.isDownloaded || existing.dateDownload == null) {
                            update(
                                existing.copy(
                                    thumbnailUrl = existing.thumbnailUrl ?: localCoverUri,
                                    dateDownload = existing.dateDownload ?: now,
                                    isDownloaded = true,
                                ),
                            )
                        }
                        upsert(
                            FormatEntity(
                                id = videoId,
                                itag = if (mime == "audio/webm") 251 else 140,
                                mimeType = mime,
                                codecs = if (mime == "audio/webm") "opus" else "mp4a.40.2",
                                bitrate = 128000,
                                sampleRate = 48000,
                                contentLength = file.length(),
                                loudnessDb = null,
                                perceptualLoudnessDb = null,
                                playbackUrl = null,
                            ),
                        )
                    }

                    // 4. Import sidecar lyrics (.lrc preferred, then .txt).
                    val lyricsFile = listOf("lrc", "txt")
                        .map { File(ytDir, "$videoId.$it") }
                        .firstOrNull { it.isFile && it.length() > 0L }
                    if (lyricsFile != null) {
                        val lyricsText = runCatching { lyricsFile.readText() }.getOrNull()
                        if (!lyricsText.isNullOrBlank()) {
                            database.query {
                                upsert(
                                    LyricsEntity(
                                        id = videoId,
                                        lyrics = lyricsText,
                                        provider = "Flow 7 Backup",
                                    ),
                                )
                            }
                            migratedLyrics++
                        }
                    }

                    migratedIds += videoId
                    migratedSongs++
                    true
                }.getOrElse { e ->
                    Timber.e(e, "Flow 7 migration failed for %s", videoId)
                    failed++
                    false
                }
                if (!ok) return@forEachIndexed
            }

            // 5. Recreate legacy downloaded playlists referencing migrated YouTube tracks.
            indexData.owners.forEach { (ownerId, pair) ->
                val (playlistName, trackIds) = pair
                if (ownerId == "downloads:tracks") return@forEach
                val validIds = trackIds.filter { it in migratedIds }
                if (validIds.isEmpty()) return@forEach
                runCatching {
                    val playlistId = "flow7_${ownerId.hashCode().toUInt()}"
                    database.query {
                        insert(PlaylistEntity(id = playlistId, name = playlistName))
                        validIds.forEachIndexed { pos, songId ->
                            insert(
                                PlaylistSongMap(
                                    playlistId = playlistId,
                                    songId = songId,
                                    position = pos,
                                ),
                            )
                        }
                    }
                }.onFailure { Timber.w(it, "Skipped Flow 7 playlist %s", playlistName) }
            }

            val result = MigrationState.Complete(
                migratedSongs = migratedSongs,
                migratedCovers = migratedCovers,
                migratedLyrics = migratedLyrics,
                spotifyMetadataOnly = spotifyCount,
                failed = failed,
            )
            _state.value = result
            result
        } catch (t: Throwable) {
            Timber.e(t, "Flow 7 migration aborted")
            val err = MigrationState.Error(t.message ?: "Migration failed")
            _state.value = err
            err
        }
    }

    /** Removes the old Flow 7 backup directory ONLY after explicit user confirmation. */
    suspend fun deleteLegacyBackup(context: Context): Boolean = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, LEGACY_ROOT_DIR)
        val ok = !root.exists() || root.deleteRecursively()
        if (ok) _state.value = MigrationState.Idle
        ok
    }
}
