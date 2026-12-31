package com.convx.music.backup

import android.content.Context
import android.net.Uri
import com.convx.music.db.MusicDatabase
import com.convx.music.db.entities.ArtistEntity
import com.convx.music.db.entities.PlaylistEntity
import com.convx.music.db.entities.PlaylistSongMap
import com.convx.music.db.entities.SongArtistMap
import com.convx.music.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime

/**
 * Safe JSON-only bridge for Flow 7.x -> Flow 8.0 library/playlist backup and restore.
 *
 * Reads either Flow 8.0 `flow-library-backup.json` or Flow 7.x `downloads/index.json`
 * (`owners` / `tracks` / `labels`) without touching or deleting binary audio files.
 * Tracks are inserted into Room playlists so the user can 1-tap re-download natively.
 */
object FlowLibraryBackup {
    const val FORMAT_VERSION = 1
    const val FLOW_7_INDEX_RELATIVE_PATH = "downloads/index.json"

    data class BackupTrack(
        val id: String,
        val title: String,
        val artist: String,
        val album: String? = null,
        val durationMs: Long = 0L,
        val artworkUrl: String? = null,
    )

    data class BackupPlaylist(
        val name: String,
        val kind: String = "playlist",
        val artworkUrl: String? = null,
        val tracks: List<BackupTrack> = emptyList(),
    )

    data class BackupBundle(
        val version: Int = FORMAT_VERSION,
        val exportedAt: Long = System.currentTimeMillis(),
        val source: String = "flow-8.0",
        val playlists: List<BackupPlaylist> = emptyList(),
    )

    data class ImportSummary(
        val playlistCount: Int,
        val trackCount: Int,
        val skippedCount: Int,
    )

    /** Returns Flow 7.x's local `downloads/index.json` if present and non-empty. */
    fun detectFlow7Index(context: Context): File? {
        val file = File(context.applicationContext.filesDir, FLOW_7_INDEX_RELATIVE_PATH)
        return file.takeIf { it.isFile && it.length() > 2L }
    }

    /** Returns total bytes occupied by leftover Flow 7.x binary audio/cache files (excludes `index.json`). */
    fun legacyFlow7AudioSizeBytes(context: Context): Long {
        val root = context.applicationContext.filesDir
        var total = 0L
        val downloadsDir = File(root, "downloads")
        if (downloadsDir.isDirectory) {
            downloadsDir.walkBottomUp().forEach { f ->
                if (f.isFile && f.name != "index.json") total += f.length()
            }
        }
        for (extra in listOf("contexts", "playlist-covers", "listening")) {
            val d = File(root, extra)
            if (d.isDirectory) {
                d.walkBottomUp().forEach { if (it.isFile) total += it.length() }
            }
        }
        return total
    }

    /** Deletes leftover Flow 7.x binary audio/cache files to reclaim app storage while keeping `downloads/index.json`. */
    fun deleteLegacyFlow7Audio(context: Context): Long {
        val root = context.applicationContext.filesDir
        var freed = 0L
        val downloadsDir = File(root, "downloads")
        if (downloadsDir.isDirectory) {
            downloadsDir.walkBottomUp().forEach { f ->
                if (f.isFile && f.name != "index.json") {
                    val len = f.length()
                    if (f.delete()) freed += len
                } else if (f.isDirectory && f != downloadsDir && f.list().isNullOrEmpty()) {
                    f.delete()
                }
            }
        }
        for (extra in listOf("contexts", "playlist-covers", "listening")) {
            val d = File(root, extra)
            if (d.isDirectory) {
                d.walkBottomUp().forEach { f ->
                    if (f.isFile) {
                        val len = f.length()
                        if (f.delete()) freed += len
                    } else if (f.isDirectory) {
                        f.delete()
                    }
                }
            }
        }
        return freed
    }

    /** Normalizes Flow 7.x URIs / YouTube links to a clean YouTube video ID when possible. */
    fun normalizeTrackId(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("yt:video:") -> trimmed.removePrefix("yt:video:").trim()
            trimmed.startsWith("youtube:video:") -> trimmed.removePrefix("youtube:video:").trim()
            trimmed.contains("watch?v=") -> trimmed.substringAfter("watch?v=").substringBefore('&').trim()
            trimmed.contains("youtu.be/") -> trimmed.substringAfter("youtu.be/").substringBefore('?').substringBefore('/').trim()
            else -> trimmed
        }
    }

    /** Parses either Flow 8.0 JSON backup or Flow 7.x `downloads/index.json`. Never throws. */
    fun parseJson(raw: String): BackupBundle? = runCatching {
        val root = JSONObject(raw)
        if (root.has("playlists")) {
            parseFlow8Bundle(root)
        } else if (root.has("tracks") && root.has("owners")) {
            parseFlow7Index(root)
        } else {
            null
        }
    }.getOrNull()

    private fun parseFlow8Bundle(root: JSONObject): BackupBundle {
        val arr = root.optJSONArray("playlists") ?: JSONArray()
        val playlists = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim().ifEmpty { continue }
                val tracksArr = obj.optJSONArray("tracks") ?: JSONArray()
                val seen = HashSet<String>()
                val tracks = buildList {
                    for (j in 0 until tracksArr.length()) {
                        val t = tracksArr.optJSONObject(j) ?: continue
                        val id = normalizeTrackId(t.optString("id"))
                        val title = t.optString("title").trim()
                        if (id.isEmpty() || title.isEmpty() || !seen.add(id)) continue
                        add(
                            BackupTrack(
                                id = id,
                                title = title,
                                artist = t.optString("artist").trim().ifEmpty { "Unknown" },
                                album = t.optString("album").trim().ifEmpty { null },
                                durationMs = t.optLong("durationMs", 0L).coerceAtLeast(0L),
                                artworkUrl = t.optString("artworkUrl").trim().ifEmpty { null },
                            ),
                        )
                    }
                }
                if (tracks.isNotEmpty()) {
                    add(
                        BackupPlaylist(
                            name = name,
                            kind = obj.optString("kind").trim().ifEmpty { "playlist" },
                            artworkUrl = obj.optString("artworkUrl").trim().ifEmpty { null },
                            tracks = tracks,
                        ),
                    )
                }
            }
        }
        return BackupBundle(
            version = root.optInt("version", FORMAT_VERSION),
            exportedAt = root.optLong("exportedAt", System.currentTimeMillis()),
            source = root.optString("source").ifEmpty { "flow-8.0" },
            playlists = playlists,
        )
    }

    private fun parseFlow7Index(root: JSONObject): BackupBundle {
        val tracksObj = root.optJSONObject("tracks") ?: JSONObject()
        val ownersObj = root.optJSONObject("owners") ?: JSONObject()
        val labelsObj = root.optJSONObject("labels") ?: JSONObject()

        val trackLookup = HashMap<String, BackupTrack>()
        val trackKeys = tracksObj.keys()
        while (trackKeys.hasNext()) {
            val key = trackKeys.next()
            val t = tracksObj.optJSONObject(key) ?: continue
            val rawUri = t.optString("uri").ifEmpty { key }
            val id = normalizeTrackId(rawUri)
            val title = t.optString("name").ifEmpty { t.optString("title") }.trim()
            if (id.isEmpty() || title.isEmpty()) continue
            trackLookup[key] = BackupTrack(
                id = id,
                title = title,
                artist = t.optString("artist").trim().ifEmpty { "Unknown" },
                album = t.optString("album").trim().ifEmpty { null },
                durationMs = t.optLong("durationMs", 0L).coerceAtLeast(0L),
                artworkUrl = t.optString("artworkUrl").trim().ifEmpty { null },
            )
        }

        val playlists = buildList {
            val ownerKeys = ownersObj.keys()
            while (ownerKeys.hasNext()) {
                val ownerKey = ownerKeys.next()
                val arr = ownersObj.optJSONArray(ownerKey) ?: continue
                val label = labelsObj.optJSONObject(ownerKey)
                val name = label?.optString("name")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: ownerKey.substringAfterLast(':').ifEmpty { "Flow 7.x Import" }
                val kind = label?.optString("kind")?.trim()?.ifEmpty { "playlist" } ?: "playlist"
                val artworkUrl = label?.optString("artworkUrl")?.trim()?.ifEmpty { null }
                val seen = HashSet<String>()
                val tracks = buildList {
                    for (i in 0 until arr.length()) {
                        val ref = arr.optString(i)
                        val track = trackLookup[ref] ?: continue
                        if (!seen.add(track.id)) continue
                        add(track)
                    }
                }
                if (tracks.isNotEmpty()) {
                    add(BackupPlaylist(name = name, kind = kind, artworkUrl = artworkUrl, tracks = tracks))
                }
            }
            if (isEmpty() && trackLookup.isNotEmpty()) {
                add(
                    BackupPlaylist(
                        name = "Flow 7.x Downloads",
                        kind = "downloads",
                        tracks = trackLookup.values.distinctBy { it.id },
                    ),
                )
            }
        }
        return BackupBundle(
            version = FORMAT_VERSION,
            exportedAt = System.currentTimeMillis(),
            source = "flow-7.x",
            playlists = playlists,
        )
    }

    /** Serializes a [BackupBundle] to clean UTF-8 JSON. */
    fun toJson(bundle: BackupBundle): String {
        val playlistsArr = JSONArray()
        for (p in bundle.playlists) {
            val tracksArr = JSONArray()
            for (t in p.tracks) {
                tracksArr.put(
                    JSONObject().apply {
                        put("id", t.id)
                        put("title", t.title)
                        put("artist", t.artist)
                        if (t.album != null) put("album", t.album)
                        put("durationMs", t.durationMs)
                        if (t.artworkUrl != null) put("artworkUrl", t.artworkUrl)
                    },
                )
            }
            playlistsArr.put(
                JSONObject().apply {
                    put("name", p.name)
                    put("kind", p.kind)
                    if (p.artworkUrl != null) put("artworkUrl", p.artworkUrl)
                    put("tracks", tracksArr)
                },
            )
        }
        return JSONObject().apply {
            put("version", bundle.version)
            put("exportedAt", bundle.exportedAt)
            put("source", bundle.source)
            put("playlists", playlistsArr)
        }.toString(2)
    }

    /** Exports current Flow 8.0 playlists (and liked songs if present) to JSON at [uri]. */
    suspend fun exportToUri(context: Context, database: MusicDatabase, uri: Uri): ImportSummary =
        withContext(Dispatchers.IO) {
            val playlists = mutableListOf<BackupPlaylist>()
            var totalTracks = 0

            val liked = database.likedSongsByCreateDateAsc().first()
            if (liked.isNotEmpty()) {
                val tracks = liked.map { s ->
                    BackupTrack(
                        id = s.id,
                        title = s.song.title,
                        artist = s.artists.joinToString(", ") { it.name }.ifEmpty { "Unknown" },
                        album = s.song.albumName,
                        durationMs = if (s.song.duration > 0) s.song.duration * 1000L else 0L,
                        artworkUrl = s.song.thumbnailUrl,
                    )
                }
                playlists += BackupPlaylist(name = "Liked Songs", kind = "liked", tracks = tracks)
                totalTracks += tracks.size
            }

            val allPlaylists = database.playlistsByCreateDateAsc().first()
            for (pl in allPlaylists) {
                val songs = database.playlistSongs(pl.id).first()
                if (songs.isEmpty()) continue
                val tracks = songs.map { ps ->
                    val s = ps.song
                    BackupTrack(
                        id = s.id,
                        title = s.song.title,
                        artist = s.artists.joinToString(", ") { it.name }.ifEmpty { "Unknown" },
                        album = s.song.albumName,
                        durationMs = if (s.song.duration > 0) s.song.duration * 1000L else 0L,
                        artworkUrl = s.song.thumbnailUrl,
                    )
                }
                playlists += BackupPlaylist(
                    name = pl.playlist.name,
                    kind = "playlist",
                    artworkUrl = pl.playlist.thumbnailUrl,
                    tracks = tracks,
                )
                totalTracks += tracks.size
            }

            val json = toJson(BackupBundle(playlists = playlists))
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: error("Could not open output stream")

            ImportSummary(playlistCount = playlists.size, trackCount = totalTracks, skippedCount = 0)
        }

    /** Imports a JSON backup or Flow 7.x `index.json` into Room playlists. */
    suspend fun importFromJson(database: MusicDatabase, rawJson: String): ImportSummary =
        withContext(Dispatchers.IO) {
            val bundle = parseJson(rawJson) ?: return@withContext ImportSummary(0, 0, 1)
            var playlistCount = 0
            var trackCount = 0
            var skippedCount = 0
            val now = LocalDateTime.now()

            database.transaction {
                for (pl in bundle.playlists) {
                    val playlistId = PlaylistEntity.generatePlaylistId()
                    insert(
                        PlaylistEntity(
                            id = playlistId,
                            name = pl.name,
                            createdAt = now,
                            lastUpdateTime = now,
                            thumbnailUrl = pl.artworkUrl,
                            isEditable = true,
                            isLocal = false,
                        ),
                    )
                    playlistCount++
                    pl.tracks.forEachIndexed { index, track ->
                        val id = normalizeTrackId(track.id)
                        if (id.isEmpty()) {
                            skippedCount++
                            return@forEachIndexed
                        }
                        insert(
                            SongEntity(
                                id = id,
                                title = track.title,
                                duration = (track.durationMs / 1000L).toInt().takeIf { it > 0 } ?: -1,
                                thumbnailUrl = track.artworkUrl,
                                albumName = track.album,
                                inLibrary = now,
                            ),
                        )
                        val artistName = track.artist.trim()
                        if (artistName.isNotEmpty()) {
                            val artistId = "FLOW_ARTIST_${artistName.lowercase().hashCode().toUInt()}"
                            insert(ArtistEntity(id = artistId, name = artistName))
                            insert(SongArtistMap(songId = id, artistId = artistId, position = 0))
                        }
                        insert(
                            PlaylistSongMap(
                                playlistId = playlistId,
                                songId = id,
                                position = index,
                            ),
                        )
                        trackCount++
                    }
                }
            }
            ImportSummary(playlistCount = playlistCount, trackCount = trackCount, skippedCount = skippedCount)
        }
}
