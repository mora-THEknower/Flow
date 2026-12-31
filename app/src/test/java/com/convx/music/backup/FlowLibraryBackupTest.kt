package com.convx.music.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowLibraryBackupTest {

    @Test
    fun parsesFlow7IndexAndNormalizesUris() {
        val raw = """
            {
              "version": 1,
              "owners": {
                "playlist:abc": ["yt:video:dQw4w9WgXcQ", "yt:video:dQw4w9WgXcQ", "track2"]
              },
              "tracks": {
                "yt:video:dQw4w9WgXcQ": {
                  "uri": "yt:video:dQw4w9WgXcQ",
                  "name": "Song One",
                  "artist": "Artist A",
                  "durationMs": 212000
                },
                "track2": {
                  "uri": "https://www.youtube.com/watch?v=abc123XYZ00&feature=share",
                  "name": "Song Two",
                  "artist": "Artist B",
                  "durationMs": 180000
                }
              },
              "labels": {
                "playlist:abc": { "name": "My Favorites", "kind": "playlist" }
              }
            }
        """.trimIndent()

        val bundle = FlowLibraryBackup.parseJson(raw)
        assertNotNull(bundle)
        assertEquals("flow-7.x", bundle!!.source)
        assertEquals(1, bundle.playlists.size)
        assertEquals("My Favorites", bundle.playlists[0].name)
        assertEquals(2, bundle.playlists[0].tracks.size)
        assertEquals("dQw4w9WgXcQ", bundle.playlists[0].tracks[0].id)
        assertEquals("abc123XYZ00", bundle.playlists[0].tracks[1].id)
    }

    @Test
    fun roundTripsFlow8BackupJson() {
        val original = FlowLibraryBackup.BackupBundle(
            exportedAt = 123456L,
            source = "flow-8.0",
            playlists = listOf(
                FlowLibraryBackup.BackupPlaylist(
                    name = "Chill",
                    kind = "playlist",
                    tracks = listOf(
                        FlowLibraryBackup.BackupTrack(
                            id = "id123",
                            title = "Midnight",
                            artist = "Flow Artist",
                            album = "Album",
                            durationMs = 195000L,
                            artworkUrl = "https://example.com/art.jpg",
                        ),
                    ),
                ),
            ),
        )
        val json = FlowLibraryBackup.toJson(original)
        val parsed = FlowLibraryBackup.parseJson(json)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.playlists.size)
        assertEquals("Chill", parsed.playlists[0].name)
        assertEquals("id123", parsed.playlists[0].tracks[0].id)
        assertTrue(parsed.playlists[0].tracks[0].durationMs == 195000L)
    }

    @Test
    fun malformedJsonReturnsNull() {
        assertNull(FlowLibraryBackup.parseJson("{broken"))
        assertNull(FlowLibraryBackup.parseJson("{}"))
    }
}
