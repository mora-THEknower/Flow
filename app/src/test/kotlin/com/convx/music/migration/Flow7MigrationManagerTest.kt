package com.convx.music.migration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Flow7MigrationManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `scanDirectory detects youtube audio, covers, lyrics and spotify metadata`() {
        val ytDir = File(tmp.root, "downloads/youtube").apply { mkdirs() }
        File(ytDir, "abc123.m4a").writeBytes(ByteArray(2048) { 1 })
        File(ytDir, "abc123.jpg").writeBytes(ByteArray(512) { 2 })
        File(ytDir, "abc123.lrc").writeText("[00:01.00]Hello Flow")

        val indexJson = """
            {
              "tracks": {
                "youtube:video:abc123": {"name": "Song A", "artist": "Artist A", "durationMs": 180000},
                "spotify:track:sp999": {"name": "Spot Track", "artist": "Artist B", "durationMs": 200000}
              },
              "owners": {
                "flow:playlist:1": ["youtube:video:abc123", "spotify:track:sp999"]
              },
              "labels": {
                "flow:playlist:1": {"name": "Roadtrip"}
              }
            }
        """.trimIndent()
        File(tmp.root, "downloads/index.json").writeText(indexJson)

        val summary = Flow7MigrationManager.scanDirectory(tmp.root)
        assertNotNull(summary)
        assertEquals(1, summary!!.youtubeFiles)
        assertEquals(1, summary.spotifyOnlyEntries)
        assertEquals(1, summary.coversCount)
        assertEquals(1, summary.lyricsCount)
        assertEquals(2048L, summary.totalBytes)
        assertTrue(summary.hasAnything)
    }

    @Test
    fun `scanDirectory returns null when no legacy folder exists`() {
        assertNull(Flow7MigrationManager.scanDirectory(tmp.root))
    }

    @Test
    fun `parseIndexJson survives corrupt json safely`() {
        val parsed = Flow7MigrationManager.parseIndexJson("{not-valid-json")
        assertTrue(parsed.tracks.isEmpty())
        assertTrue(parsed.owners.isEmpty())
    }
}
